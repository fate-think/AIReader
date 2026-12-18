package me.aireader.app.epub

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubSelectionRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun missingAndDuplicateBoundariesNeverExtendThePreviousChapter() = runBlocking {
        for ((body, target, reason) in listOf(
            Triple("<p>Unplaced</p>", "missing", EpubBoundaryKind.MISSING_ANCHOR),
            Triple("<p id='dup'>First alias</p><p id='dup'>Second alias</p>", "dup", EpubBoundaryKind.DUPLICATE_ANCHOR)
        )) {
            for (terminal in listOf(false, true)) {
                val bad = link("../Setup/a.xhtml#$target", "Broken")
                // The initial chapter is an independent witness that keeps the mixed Nav in use.
                val toc = link("../Setup/a.xhtml#first", "First") + link("../Setup/a.xhtml#a", "A") +
                    bad + if (terminal) "" else link("../Setup/a.xhtml#c", "C")
                val file = book(toc, mapOf("a.xhtml" to "<p id='first'>First</p><p id='a'>A</p>$body<p id='c'>C</p>"))
                EpubParser().openFile(file).use { session ->
                    val directory = session.validateDirectory()
                    assertEquals(EpubDirectory.NAV, directory.source)
                    val a = directory.chapters[1]
                    val broken = directory.chapters[2]
                    val actual = session.extractSelection(setOf(a.id))
                    assertNull(actual.text)
                    assertEquals(emptyList<EpubResourceSlice>(), actual.selection.slices)
                    assertEquals(EpubCompleteness.UNRELIABLE_BOUNDARY, actual.selection.completeness)
                    assertEquals(ChapterStatus.UNRELIABLE_BOUNDARY, actual.selection.unavailable[a.id])
                    val chapter = session.resolveChapters(setOf(a.id)).single()
                    assertEquals(EpubBoundary(reason, chapterId = broken.id), chapter.endBoundary)
                    assertTrue(chapter.warnings.any { it.chapterId == a.id && it.relatedChapterId == broken.id })
                    assertFalse(session.scanSupplements().complete)
                    if (!terminal) assertEquals("C", session.extractSelection(setOf(directory.chapters.last().id)).text)
                }
            }
        }
    }

    @Test fun parentStopsBeforeAnUnplacedCrossResourceChapter() = runBlocking {
        val child = link("../Setup/a.xhtml#child", "Child")
        val toc = link("../Setup/a.xhtml", "Parent", child) + link("../Setup/b.xhtml#missing", "Broken") +
            link("../Setup/b.xhtml#later", "Later")
        val file = book(toc, linkedMapOf("a.xhtml" to "<p>Intro</p><p id='child'>Child</p>",
            "b.xhtml" to "<p>Unknown</p><p id='later'>Later</p>"))
        EpubParser().openFile(file).use { session ->
            val (parent, bad, later) = session.validateDirectory().chapters
            val result = session.extractSelection(setOf(parent.id))
            assertEquals("Intro\n\nChild", result.text)
            assertNull(result.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 12)), result.selection.slices)
            val parentRange = session.resolveChapters(setOf(parent.id)).single()
            assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(1, 0))), parentRange.ranges)
            assertEquals(EpubBoundary(EpubBoundaryKind.MISSING_ANCHOR, chapterId = bad.id), parentRange.endBoundary)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(ChapterStatus.PARTIAL, result.selection.unavailable[parent.id])
            assertEquals("Later", session.extractSelection(setOf(later.id)).completeText)
        }
    }

    @Test fun independentParentAndNestedUnitsCanExcludeTheMiddleChild() = runBlocking {
        val children = link("../Setup/a.xhtml#a", "A", link("../Setup/a.xhtml#a", "Alias")) +
            link("../Setup/a.xhtml#b", "B") + group("Group", link("../Setup/a.xhtml#c", "C"))
        val toc = link("../Setup/a.xhtml", "Parent", children)
        val file = book(toc, mapOf("a.xhtml" to "<p>Intro</p><p id='a'>A</p><p id='b'>B</p><p id='c'>C</p>"))
        EpubParser().openFile(file).use { session ->
            val directory = session.validateDirectory()
            val parent = directory.chapters.single()
            val (a, b, group) = parent.children
            val units = session.chapterUnits(parent.id)
            val own = session.chapterUnits(parent.id, includeDescendants = false).single()
            val aUnits = session.chapterUnits(a.id)
            assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(0, 7))), own.ranges)
            assertTrue(aUnits.any { it.sharesStart })
            assertEquals(emptyList<EpubTextUnit>(), session.chapterUnits(group.id, false))
            suspend fun verify(selected: List<EpubTextUnit>, expected: String, slices: List<EpubResourceSlice>) {
                val request = EpubUnitSelection(directory.version, selected.map { it.id }.toSet())
                val result = session.extractSelection(request)
                assertEquals(expected, result.completeText)
                assertEquals(slices, result.selection.slices)
                assertEquals(result.selection, session.countSelection(request))
                assertEquals(expected.length.toLong(), result.selection.displayCharacterCount)
            }
            verify(units, "Intro\n\nA\n\nB\n\nC", listOf(EpubResourceSlice(0, 0, 14)))
            verify(aUnits, "A\n\n", listOf(EpubResourceSlice(0, 7, 10)))
            verify(aUnits + session.chapterUnits(group.id), "A\n\nC",
                listOf(EpubResourceSlice(0, 7, 10), EpubResourceSlice(0, 13, 14)))
            verify(parent.children.flatMap { session.chapterUnits(it.id) }, "A\n\nB\n\nC",
                listOf(EpubResourceSlice(0, 7, 14)))
            val excluded = session.chapterUnits(b.id).map { it.id }.toSet()
            verify(units.filter { it.id !in excluded }, "Intro\n\nA\n\nC",
                listOf(EpubResourceSlice(0, 0, 10), EpubResourceSlice(0, 13, 14)))
            verify(listOf(own), "Intro\n\n", listOf(EpubResourceSlice(0, 0, 7)))
            verify(session.chapterUnits(group.id), "C", listOf(EpubResourceSlice(0, 13, 14)))
        }
    }

    @Test fun unavailableChildCannotTurnUnknownTextIntoParentText() = runBlocking {
        val toc = link("../Setup/a.xhtml", "Parent", link("../Setup/a.xhtml#a", "A") +
            link("../Setup/a.xhtml#missing", "Broken") + link("../Setup/a.xhtml#c", "C"))
        val file = book(toc, mapOf("a.xhtml" to "<p>Intro</p><p id='a'>A</p><p>Unknown</p><p id='c'>C</p>"))
        EpubParser().openFile(file).use { session ->
            val parent = session.validateDirectory().chapters.single()
            val result = session.extractSelection(setOf(parent.id))
            assertEquals("C", result.text)
            assertEquals(listOf(EpubResourceSlice(0, 19, 20)), result.selection.slices)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(ChapterStatus.INVALID_TARGET, result.selection.unavailable[parent.children[1].id])
            assertTrue(session.chapterUnits(parent.id, false).single().ranges.isEmpty())
            assertTrue(session.scanSupplements().entries.isEmpty())
        }
    }

    @Test fun parentIncludesExplicitAuxiliaryChildOnlyWhileItsUnitIsSelected() = runBlocking {
        val contents = mapOf(TOC_PATH to nav(link("../Setup/a.xhtml", "Parent",
            link("../Setup/a.xhtml#child", "Child") + link("../Setup/aux.xhtml", "Auxiliary"))),
            "Book/Setup/a.xhtml" to "<p>Intro</p><p id='child'>Child</p>", "Book/Setup/aux.xhtml" to "<p>Notes</p>")
        val opf = packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            item("a", "a.xhtml") + item("aux", "aux.xhtml"), ref("a") + ref("aux", false))
        EpubParser().openFile(fixture(temp.newFile(), opf, contents)).use { session ->
            val directory = session.validateDirectory()
            val parent = directory.chapters.single()
            val all = session.chapterUnits(parent.id)
            val auxiliary = session.chapterUnits(parent.children.last().id).single()
            assertEquals(listOf(ChapterRange(BookPosition(1, 0), BookPosition(1, 5), linearOnly = false)), auxiliary.ranges)
            val request = EpubUnitSelection(directory.version, all.map { it.id }.toSet())
            val selected = session.extractSelection(request)
            assertEquals("Intro\n\nChild\n\nNotes", selected.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 12), EpubResourceSlice(1, 0, 5)), selected.selection.slices)
            val linear = session.extractSelection(request.copy(unitIds = request.unitIds - auxiliary.id))
            assertEquals("Intro\n\nChild", linear.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 12)), linear.selection.slices)
            assertTrue(session.scanSupplements().complete)
            assertTrue(session.scanSupplements().entries.isEmpty())
        }
    }

    @Test fun twoAliasesOfTheSameLeafCannotRemoveTheOtherAliasesText() = runBlocking {
        val toc = listOf("Alias A", "Alias B").joinToString("") { link("../Setup/a.xhtml#a", it) } +
            link("../Setup/a.xhtml#b", "Boundary")
        val file = book(toc, mapOf("a.xhtml" to "<p id='a'>Shared</p><p id='b'>Other</p>"))
        EpubParser().openFile(file).use { session ->
            val directory = session.validateDirectory()
            val one = session.chapterUnits(directory.chapters[0].id).single()
            val two = session.chapterUnits(directory.chapters[1].id).single()
            assertNotEquals(one.id, two.id)
            assertTrue(one.sharesStart && two.sharesStart)
            assertEquals(one.ranges, two.ranges)
            val selected = EpubUnitSelection(directory.version, setOf(one.id, two.id))
            val both = session.extractSelection(selected)
            assertEquals("Shared\n\n", both.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 8)), both.selection.slices)
            val remaining = session.extractSelection(selected.copy(unitIds = selected.unitIds - one.id))
            assertEquals(both.completeText, remaining.completeText)
            assertEquals(both.selection.slices, remaining.selection.slices)
        }
    }

    @Test fun supplementsMixWithChaptersAndRejectOtherSessionsAndClosedSessions() = runBlocking {
        val toc = link("../Setup/chap.xhtml#start", "Chapter")
        val file = book(toc, linkedMapOf("pre.xhtml" to "<p>Preface</p>",
            "chap.xhtml" to "<p>Note</p><p id='start'>Chapter</p>"))
        val parser = EpubParser()
        val session = parser.openFile(file)
        session.use {
            val directory = session.validateDirectory()
            val scan = session.scanSupplements()
            assertTrue(scan.complete)
            assertEquals(listOf(EpubResourceSlice(0, 0, 7), EpubResourceSlice(1, 0, 6)), scan.entries.map { it.slice })
            val chapter = session.chapterUnits(directory.chapters.single().id).single()
            val selected = linkedSetOf(chapter.id, scan.entries[1].unit.id, scan.entries[0].unit.id)
            selected.add(chapter.id)
            val request = EpubUnitSelection(scan.version, selected)
            val actual = session.extractSelection(request)
            assertEquals("Preface\n\nNote\n\nChapter", actual.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 7), EpubResourceSlice(1, 0, 13)), actual.selection.slices)
            assertTrue(actual.selection.coversAllLinearPositions)
            assertEquals(actual.selection, session.countSelection(request))
            parser.openFile(file).use { other ->
                assertEquals(scan.entries.map { it.slice }, other.scanSupplements().entries.map { it.slice })
                assertEpubError(EpubError.STALE_SELECTION) { other.extractSupplement(scan.entries.first()) }
            }
            session.close()
            assertEpubError(EpubError.CLOSED) { session.extractSelection(request) }
        }
        EpubParser(EpubLimits(selectionChars = 6)).openFile(file).use { limited ->
            val result = limited.extractSupplement(limited.scanSupplements().entries.first())
            assertEquals(EpubCapacity.EXCEEDS_TOTAL, result.selection.capacity)
            assertNull(result.text)
        }
    }

    @Test fun incompleteAndOverCapacityAreReportedTogether() = runBlocking {
        val toc = link("../Setup/a.xhtml", "A through C")
        val items = item("missing", "missing.xhtml", extra = "") + item("c", "c.xhtml")
        val navItem = item("nav", "../Navigation/contents.html", extra = "properties='nav'")
        val file = fixture(temp.newFile(), packageXml(navItem + item("a", "a.xhtml") + items,
            ref("a") + ref("missing") + ref("c")),
            mapOf(TOC_PATH to nav(toc), "Book/Setup/a.xhtml" to "<p>甲😀</p>", "Book/Setup/c.xhtml" to "<p>C</p>"))
        EpubParser(EpubLimits(selectionChars = 5)).openFile(file).use { session ->
            val id = session.validateDirectory().chapters.single().id
            val result = session.extractSelection(setOf(id))
            assertNull(result.text)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(EpubCapacity.EXCEEDS_TOTAL, result.selection.capacity)
            assertEquals(6L, result.selection.utf16Length)
            assertEquals(result.selection.utf16Length, result.selection.displayCharacterCount)
            assertEquals(1, result.selection.failedResources.single().spineIndex)
            assertEquals(EpubError.MISSING_RESOURCE, result.selection.failedResources.single().error)
            assertEquals(result.selection, session.countSelection(setOf(id)))
            val count = session.countChapter(id)
            assertEquals(ChapterStatus.PARTIAL, count.status)
            assertEquals(ChapterLength.Partial(EpubTextLength(6, 6)), count.length)
            assertEquals(EpubCapacity.EXCEEDS_TOTAL, count.capacity)
            val scan = session.scanSupplements()
            assertTrue(scan.entries.isEmpty())
            assertFalse(scan.complete)
            assertEquals(result.selection.failedResources, scan.failedResources)
        }
    }

    @Test fun unicodeQuoteAndInlineAnchorsUseFinalOutputOffsets() = runBlocking {
        val content = "<p id='a'>中文 e\u0301 🇨🇳 👩‍💻</p><blockquote id='q'><p>乙<span id='inline'>😀</span>丙</p></blockquote>"
        val toc = listOf("a", "q", "inline").joinToString("") { link("../Setup/a.xhtml#$it", it) }
        val file = book(toc, mapOf("a.xhtml" to content))
        EpubParser().openFile(file).use { session ->
            val (a, quote, inline) = session.validateDirectory().chapters
            val prefix = "中文 e\u0301 🇨🇳 👩‍💻\n\n"
            val expected = prefix + "> 乙😀丙"
            val first = session.extractSelection(setOf(a.id))
            assertEquals(prefix, first.completeText)
            assertEquals("> 乙", session.extractSelection(setOf(quote.id)).completeText)
            assertEquals("😀丙", session.extractSelection(setOf(inline.id)).completeText)
            val all = session.extractSelection(setOf(a.id, quote.id, inline.id))
            assertEquals(expected, all.completeText)
            assertEquals(expected.length.toLong(), all.selection.displayCharacterCount)
            assertEquals(expected.length.toLong(), all.selection.utf16Length)
            assertEquals(listOf(EpubResourceSlice(0, 0, expected.length)), all.selection.slices)
            val resolved = session.resolveChapters(setOf(quote.id, inline.id))
            assertEquals(listOf(prefix.length, prefix.length + 3), resolved.map { it.startBoundary?.position?.textOffset })
        }
    }

    private fun book(toc: String, resources: Map<String, String>): java.io.File {
        val items = resources.keys.mapIndexed { i, path -> item("body$i", path) }.joinToString("")
        val spine = resources.keys.indices.joinToString("") { ref("body$it") }
        return fixture(temp.newFile(), packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
            items, spine), resources.mapKeys { "Book/Setup/${it.key}" } + (TOC_PATH to nav(toc)))
    }
}

internal suspend fun assertEpubError(code: EpubError, work: suspend () -> Unit) {
    val failure = runCatching { work() }.exceptionOrNull() as? EpubException
    assertEquals(code, failure?.code)
}
