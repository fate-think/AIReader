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
                    val actual = session.extractChapters(setOf(a.id))
                    assertNull(actual.text)
                    assertEquals(emptyList<EpubResourceSlice>(), actual.selection.slices)
                    assertEquals(EpubCompleteness.UNRELIABLE_BOUNDARY, actual.selection.completeness)
                    assertEquals(ChapterStatus.UNRELIABLE_BOUNDARY, actual.selection.unavailable[a.id])
                    val chapter = session.resolveChapters(setOf(a.id)).single()
                    assertEquals(EpubBoundary(reason, chapterId = broken.id), chapter.endBoundary)
                    assertTrue(chapter.warnings.any { it.chapterId == a.id && it.relatedChapterId == broken.id })
                    assertFalse(session.scanSupplements().complete)
                    if (!terminal) assertEquals("C", session.extractChapters(setOf(directory.chapters.last().id)).text)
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
            val result = session.extractChapters(setOf(parent.id))
            assertEquals("Intro\n\nChild", result.text)
            assertNull(result.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 12)), result.selection.slices)
            val parentRange = session.resolveChapters(setOf(parent.id)).single()
            assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(1, 0))), parentRange.ranges)
            assertEquals(EpubBoundary(EpubBoundaryKind.MISSING_ANCHOR, chapterId = bad.id), parentRange.endBoundary)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(ChapterStatus.PARTIAL, result.selection.unavailable[parent.id])
            assertEquals("Later", session.extractChapters(setOf(later.id)).completeText)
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
            val result = session.extractChapters(setOf(parent.id))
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
            val result = session.extractChapters(setOf(id))
            assertNull(result.text)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(EpubCapacity.EXCEEDS_TOTAL, result.selection.capacity)
            assertEquals(6L, result.selection.utf16Length)
            assertEquals(result.selection.utf16Length, result.selection.displayCharacterCount)
            assertEquals(1, result.selection.failedResources.single().spineIndex)
            assertEquals(EpubError.MISSING_RESOURCE, result.selection.failedResources.single().error)
            assertEquals(result.selection, session.countSelectedChapters(setOf(id)))
            val count = session.countChapter(id)
            assertEquals(ChapterStatus.PARTIAL, count.status)
            assertEquals(ChapterLength.Partial(EpubTextLength(6, 6)), count.length)
            assertEquals(EpubCapacity.EXCEEDS_TOTAL, count.capacity)
            val scan = session.scanSupplements()
            assertTrue(scan.entries.isEmpty())
            assertFalse(scan.complete)
            assertEquals(result.selection.failedResources, scan.failedResources)
            assertThrows(UnsupportedOperationException::class.java) {
                (scan.failedResources as MutableList<EpubResourceFailure>).clear()
            }
            assertEquals(result.selection.failedResources, session.scanSupplements().failedResources)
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
            val first = session.extractChapters(setOf(a.id))
            assertEquals(prefix, first.completeText)
            assertEquals("> 乙", session.extractChapters(setOf(quote.id)).completeText)
            assertEquals("😀丙", session.extractChapters(setOf(inline.id)).completeText)
            val all = session.extractChapters(setOf(a.id, quote.id, inline.id))
            assertEquals(expected, all.completeText)
            assertEquals(expected.length.toLong(), all.selection.displayCharacterCount)
            assertEquals(expected.length.toLong(), all.selection.utf16Length)
            assertEquals(listOf(EpubResourceSlice(0, 0, expected.length)), all.selection.slices)
            val resolved = session.resolveChapters(setOf(quote.id, inline.id))
            assertEquals(listOf(prefix.length, prefix.length + 3), resolved.map { it.startBoundary?.position?.textOffset })
        }
    }

    @Test fun sharedStartsCannotSkipBrokenBoundariesInAGroupOrAtBookEnd() = runBlocking {
        for ((target, kind) in listOf("../Setup/a.xhtml#missing" to EpubBoundaryKind.MISSING_ANCHOR,
            "../Setup/absent.xhtml" to EpubBoundaryKind.MISSING_RESOURCE,
            "https://example.invalid/unknown" to EpubBoundaryKind.UNKNOWN)) {
            for (terminal in listOf(false, true)) {
                val first = link("../Setup/a.xhtml#first", "First")
                val alias = link("../Setup/a.xhtml#a", "Alias")
                val toc = first + group("Group", alias + link(target, "Broken") + alias + alias) +
                    if (terminal) "" else link("../Setup/a.xhtml#c", "C")
                val body = "<p id='first'>First</p><p id='a'>A</p><p>Unknown</p><p id='c'>C</p>"
                EpubParser().openFile(book(toc, mapOf("a.xhtml" to body))).use { session ->
                    val directory = session.validateDirectory()
                    assertEquals(EpubDirectory.NAV, directory.source)
                    val group = directory.chapters[1]
                    val broken = group.children[1]
                    val aliases = group.children.filter { it != broken }
                    val firstChapter = session.countChapter(directory.chapters.first().id)
                    assertEquals("First boundary for $target with terminal=$terminal",
                        EpubBoundary(EpubBoundaryKind.EXACT, BookPosition(0, 7), aliases.first().id),
                        firstChapter.endBoundary)
                    assertEquals(ChapterStatus.AVAILABLE, firstChapter.status)
                    assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(0, 7))), firstChapter.ranges)
                    val units = aliases.flatMap { session.chapterUnits(it.id) }
                    assertEquals(3, units.map { it.id }.toSet().size)
                    assertTrue(units.all { it.sharesStart && it.ranges.isEmpty() })
                    for (aliasNode in aliases) {
                        val counted = session.countChapter(aliasNode.id)
                        assertEquals(BookPosition(0, 7), counted.startBoundary?.position)
                        assertEquals(EpubBoundary(kind, chapterId = broken.id), counted.endBoundary)
                        assertEquals(ChapterStatus.UNRELIABLE_BOUNDARY, counted.status)
                        assertTrue(counted.warnings.any { it.chapterId == aliasNode.id && it.relatedChapterId == broken.id })
                        assertEquals(EpubCompleteness.UNRELIABLE_BOUNDARY,
                            session.countSelectedChapters(setOf(aliasNode.id)).completeness)
                    }
                    val result = session.extractSelection(EpubUnitSelection(directory.version, units.map { it.id }.toSet()))
                    assertEquals(EpubCompleteness.UNRELIABLE_BOUNDARY, result.selection.completeness)
                    assertEquals(emptyList<EpubResourceSlice>(), result.selection.slices)
                    assertNull(result.text)
                    assertNull(result.completeText)
                    val scan = session.scanSupplements()
                    assertFalse(scan.complete)
                    assertEquals(setOf(0), scan.uncertainSpineIndices)
                    assertTrue("Unexpected supplements for $target with terminal=$terminal ${scan.entries.map { it.slice }}",
                        scan.entries.isEmpty())
                    assertEquals("First\n\n", session.extractChapters(setOf(directory.chapters.first().id)).completeText)
                    if (!terminal) assertEquals("C", session.extractChapters(setOf(directory.chapters.last().id)).completeText)
                }
            }
        }
    }

    @Test fun sharedChildStartCannotBecomeIndependentParentText() = runBlocking {
        val alias = link("../Setup/a.xhtml#a", "Alias")
        val parent = link("../Setup/a.xhtml#a", "Parent",
            alias + link("https://example.invalid/unknown", "Broken") + alias)
        val toc = parent + link("../Setup/a.xhtml#c", "C")
        EpubParser().openFile(book(toc, mapOf("a.xhtml" to "<p id='a'>A</p><p>Unknown</p><p id='c'>C</p>"))).use { session ->
            val (parentNode, c) = session.validateDirectory().chapters
            val broken = parentNode.children[1].id
            val units = session.chapterUnits(parentNode.id).filter { it.chapterId != broken }
            assertEquals(3, units.size)
            assertTrue(units.all { it.sharesStart && it.ranges.isEmpty() })
            val request = EpubUnitSelection(session.directorySnapshot.version, units.map { it.id }.toSet())
            val result = session.extractSelection(request)
            assertEquals(EpubCompleteness.UNRELIABLE_BOUNDARY, result.selection.completeness)
            assertEquals(result.selection, session.countSelection(request))
            assertNull(result.completeText)
            assertTrue(result.selection.warnings.any { it.chapterId == parentNode.id && it.relatedChapterId == broken })
            assertTrue(session.scanSupplements().entries.isEmpty())
            assertEquals("C", session.extractChapters(setOf(c.id)).completeText)
        }
    }

    @Test fun aTrustedBoundaryBeforeTheBrokenEntryStillBoundsEveryAlias() = runBlocking {
        val alias = link("../Setup/a.xhtml#a", "Alias")
        for (target in listOf("../Setup/a.xhtml#missing", "https://example.invalid/unknown")) {
            val toc = alias + link("../Setup/a.xhtml#b", "B") + link(target, "Broken") + alias
            val file = book(toc, mapOf("a.xhtml" to "<p id='a'>A</p><p id='b'>B</p><p>Unknown</p>"))
            EpubParser().openFile(file).use { session ->
                val directory = session.validateDirectory()
                assertEquals(EpubDirectory.NAV, directory.source)
                val first = session.chapterUnits(directory.chapters.first().id).single()
                val last = session.chapterUnits(directory.chapters.last().id).single()
                assertNotEquals(first.id, last.id)
                assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(0, 3))), first.ranges)
                assertEquals(first.ranges, last.ranges)
                for (ids in listOf(setOf(first.id), setOf(last.id), setOf(first.id, last.id))) {
                    val request = EpubUnitSelection(directory.version, ids)
                    val result = session.extractSelection(request)
                    assertEquals("A\n\n", result.completeText)
                    assertEquals(listOf(EpubResourceSlice(0, 0, 3)), result.selection.slices)
                    assertEquals(result.selection, session.countSelection(request))
                }
            }
        }
    }

    @Test fun everyRepeatedSpineCandidateIsCheckedBeforeChoosingParentText() = runBlocking {
        val cases = listOf(
            listOf(false) to listOf(true),
            listOf(true) to listOf(false),
            listOf(true) to listOf(false, true),
            emptyList<Boolean>() to listOf(true, true),
            listOf(false, true) to listOf(false, true, true),
            listOf(true, false) to emptyList()
        )
        for ((before, inside) in cases) {
            val refs = before.joinToString("") { ref("x", it) } + ref("parent") +
                inside.joinToString("") { ref("x", it) } + ref("next") + ref("aux", false)
            val bad = link("../Setup/x.xhtml", "Ambiguous")
            val toc = link("../Setup/parent.xhtml", "Parent", group("Level 2", group("Level 3", group("Level 4", bad)))) +
                link("../Setup/next.xhtml", "Next") + link("../Setup/aux.xhtml", "Auxiliary")
            val items = listOf("x", "parent", "next", "aux").joinToString("") { item(it, "$it.xhtml") }
            val file = fixture(temp.newFile(), packageXml(item("nav", "../Navigation/contents.html", extra = "properties='nav'") +
                items, refs), mapOf(TOC_PATH to nav(toc), "Book/Setup/x.xhtml" to "<p>Unknown child text</p>",
                "Book/Setup/parent.xhtml" to "<p>Parent</p>", "Book/Setup/next.xhtml" to "<p>Next</p>",
                "Book/Setup/aux.xhtml" to "<p>Notes</p>"))
            EpubParser().openFile(file).use { session ->
                val directory = session.validateDirectory()
                assertEquals(EpubDirectory.NAV, directory.source)
                val (parent, next, auxiliary) = directory.chapters
                val units = session.chapterUnits(parent.id)
                val child = units.single { it.chapterId != parent.id }
                assertEquals(ChapterStatus.INVALID_TARGET, child.status)
                assertTrue(child.warnings.any { it.code == EpubWarningCode.DUPLICATE_SPINE_RESOURCE &&
                    it.chapterId == child.chapterId })
                val own = session.chapterUnits(parent.id, false).single()
                val end = inside.indexOf(true).let { if (it < 0) inside.size else it } + before.size + 1
                assertEquals(listOf(ChapterRange(BookPosition(before.size, 0), BookPosition(end, 0))), own.ranges)
                val request = EpubUnitSelection(directory.version, setOf(own.id))
                val result = session.extractSelection(request)
                assertEquals("Parent", result.completeText)
                assertEquals(listOf(EpubResourceSlice(before.size, 0, 6)), result.selection.slices)
                assertEquals(result.selection, session.countSelection(request))
                assertEquals(result, session.extractSelection(EpubUnitSelection(directory.version,
                    units.map { it.id }.toSet() - child.id)))
                val all = session.extractChapters(setOf(parent.id))
                assertEquals("Parent", all.text)
                assertEquals(EpubCompleteness.PARTIAL, all.selection.completeness)
                assertNull(all.completeText)
                assertEquals(ChapterLength.Partial(EpubTextLength(6, 6)), session.countChapter(parent.id).length)
                assertEquals(inside.any { it }, result.selection.warnings.any { it.relatedChapterId == child.chapterId })
                assertEquals("Next", session.extractChapters(setOf(next.id)).completeText)
                assertEquals("Notes", session.extractChapters(setOf(auxiliary.id)).completeText)
                assertTrue(session.scanSupplements().entries.isEmpty())
            }
        }
    }

    @Test fun firstBrokenAnchorProtectsContinuationAndTheNextFilesPrefix() = runBlocking {
        for ((badMarkup, fragment, warning) in listOf(
            Triple("<p>Broken</p>", "missing", EpubWarningCode.MISSING_ANCHOR),
            Triple("<p id='dup'>First</p><p id='dup'>Second</p>", "dup", EpubWarningCode.DUPLICATE_ANCHOR)
        )) {
            for (nested in listOf(false, true)) {
                val bad = link("../Setup/a.xhtml#$fragment", "Broken")
                val toc = (if (nested) group("Group", bad) else bad) + link("../Setup/c.xhtml#c", "C")
                val file = book(toc, linkedMapOf("pre.xhtml" to "<p>Preface</p>", "a.xhtml" to badMarkup,
                    "b.xhtml" to "<p>Continuation</p>", "bridge.xhtml" to "<p>More unknown text</p>",
                    "c.xhtml" to "<p>Unknown prefix</p><p id='c'>C</p>"))
                EpubParser().openFile(file).use { session ->
                    val directory = session.validateDirectory()
                    assertEquals(EpubDirectory.NAV, directory.source)
                    val broken = if (nested) directory.chapters.first().children.single() else directory.chapters.first()
                    val scan = session.scanSupplements()
                    assertFalse(scan.complete)
                    assertEquals(setOf(1, 2, 3, 4), scan.uncertainSpineIndices)
                    assertEquals(emptyList<EpubResourceFailure>(), scan.failedResources)
                    assertTrue(scan.warnings.any { it.code == warning && it.chapterId == broken.id })
                    assertThrows(UnsupportedOperationException::class.java) {
                        (scan.uncertainSpineIndices as MutableSet<Int>).clear()
                    }
                    assertThrows(UnsupportedOperationException::class.java) {
                        (scan.warnings as MutableList<EpubWarning>).clear()
                    }
                    val supplement = scan.entries.single()
                    assertEquals(EpubResourceSlice(0, 0, 7), supplement.slice)
                    assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(0, 7))), supplement.unit.ranges)
                    val cached = session.scanSupplements()
                    assertEquals(supplement.unit.id, cached.entries.single().unit.id)
                    assertEquals(setOf(1, 2, 3, 4), cached.uncertainSpineIndices)
                    assertEquals(scan.warnings, cached.warnings)
                    assertEquals("Preface", session.extractSupplement(supplement).completeText)
                    val chapter = session.chapterUnits(directory.chapters.last().id).single()
                    val request = EpubUnitSelection(scan.version, setOf(supplement.unit.id, chapter.id))
                    val result = session.extractSelection(request)
                    assertEquals("Preface\n\nC", result.completeText)
                    assertEquals(listOf(supplement.slice, EpubResourceSlice(4, 16, 17)), result.selection.slices)
                    assertEquals(result.selection, session.countSelection(request))
                    assertEquals(EpubCompleteness.UNAVAILABLE, session.countSelectedChapters(setOf(broken.id)).completeness)
                }
            }
        }
    }

    @Test fun terminalBrokenChapterKeepsItsContinuationOutOfSupplements() = runBlocking {
        val toc = link("../Setup/pre.xhtml#start", "Start") + link("../Setup/a.xhtml#missing", "Broken")
        val file = book(toc, linkedMapOf("pre.xhtml" to "<p>Preface</p><p id='start'>Start</p>",
            "a.xhtml" to "<p>Broken</p>", "b.xhtml" to "<p>Continuation</p>"))
        EpubParser().openFile(file).use { session ->
            val directory = session.validateDirectory()
            assertEquals(EpubDirectory.NAV, directory.source)
            val scan = session.scanSupplements()
            assertFalse(scan.complete)
            assertEquals(setOf(1, 2), scan.uncertainSpineIndices)
            assertEquals(EpubResourceSlice(0, 0, 9), scan.entries.single().slice)
            assertEquals("Preface\n\n", session.extractSupplement(scan.entries.single()).completeText)
            val start = session.extractChapters(setOf(directory.chapters.first().id))
            assertEquals("Start", start.text)
            assertNull(start.completeText)
            assertEquals(EpubCompleteness.PARTIAL, start.selection.completeness)
        }
    }

    @Test fun selectionAndCachedSupplementsAreProtectedSnapshots() = runBlocking {
        val file = book(link("../Setup/a.xhtml#a", "A"), linkedMapOf("pre.xhtml" to "<p>Preface</p>",
            "a.xhtml" to "<p>Note</p><p id='a'>A</p>"))
        val parser = EpubParser()
        parser.openFile(file).use { session ->
            val scan = session.scanSupplements()
            val directory = session.directorySnapshot
            val unit = session.chapterUnits(directory.chapters.single().id).single()
            val expectedSlices = listOf(EpubResourceSlice(0, 0, 7), EpubResourceSlice(1, 0, 6))
            for (list in listOf(scan.entries, scan.failedResources, scan.warnings, scan.entries.first().unit.ranges)) {
                assertThrows(UnsupportedOperationException::class.java) { (list as MutableList<*>).clear() }
            }
            assertThrows(UnsupportedOperationException::class.java) { (scan.uncertainSpineIndices as MutableSet<Int>).clear() }
            val requested = linkedSetOf(unit.id, scan.entries.first().unit.id)
            val request = EpubUnitSelection(scan.version, requested)
            val expectedIds = requested.toSet()
            requested.clear()
            val result = session.extractSelection(request)
            assertEquals(expectedIds, result.selection.request.unitIds)
            assertThrows(UnsupportedOperationException::class.java) {
                (result.selection.request.unitIds as MutableSet<EpubTextUnitId>).clear()
            }
            assertEquals(scan.version, result.selection.request.version)
            assertEquals(result.selection, session.countSelection(request))
            assertEquals(expectedSlices, session.scanSupplements().entries.map { it.slice })
            assertEquals(scan.entries.map { it.unit.id }, session.scanSupplements().entries.map { it.unit.id })
            assertEquals("Preface\n\nA", result.completeText)
            assertEquals("Note\n\n", session.extractSupplement(scan.entries[1]).completeText)
            parser.openFile(file).use { other ->
                val otherDirectory = other.validateDirectory()
                assertEquals(directory.chapters.single().id, otherDirectory.chapters.single().id)
                assertEquals(scan.version.revision, otherDirectory.version.revision)
                assertNotEquals(scan.version.sessionId, otherDirectory.version.sessionId)
                val otherUnit = other.chapterUnits(otherDirectory.chapters.single().id).single()
                assertEpubError(EpubError.STALE_SELECTION) { other.countSelection(request) }
                assertEpubError(EpubError.STALE_SELECTION) {
                    session.extractSelection(request.copy(unitIds = expectedIds + otherUnit.id))
                }
                val latest = session.extractSelection(request.copy(unitIds = setOf(unit.id)))
                assertEquals("A", latest.completeText)
                assertNotEquals(latest.selection.request, result.selection.request)
            }
            session.close()
            assertEpubError(EpubError.CLOSED) { session.countSelection(request) }
            assertEquals("Preface\n\nA", result.completeText)
            assertEquals(expectedIds, result.selection.request.unitIds)
        }
    }

    @Test fun reversedEndCannotClearAProblemBetweenAliases() = runBlocking {
        val c = link("../Setup/a.xhtml#c", "C")
        val a = link("../Setup/a.xhtml#a", "A")
        val body = "<p id='a'>A</p><p>Unknown</p><p id='c'>C</p><p id='d'>D</p>"
        for ((target, kind) in listOf("https://example.invalid/unknown" to EpubBoundaryKind.UNKNOWN,
            "../Setup/absent.xhtml" to EpubBoundaryKind.MISSING_RESOURCE,
            "../Setup/a.xhtml#missing" to EpubBoundaryKind.MISSING_ANCHOR)) {
            for (repeatC in listOf(false, true)) {
                val nodes = c + a + link(target, "Broken") + link("../Setup/a.xhtml#a", "Alias A") +
                    if (repeatC) link("../Setup/a.xhtml#c", "Alias C") else ""
                for (nested in listOf(false, true)) {
                    val toc = (if (nested) group("Group", nodes) else nodes) + link("../Setup/a.xhtml#d", "D")
                    EpubParser().openFile(book(toc, mapOf("a.xhtml" to body))).use { session ->
                        val directory = session.validateDirectory()
                        assertEquals(EpubDirectory.NAV, directory.source)
                        val entries = if (nested) directory.chapters.first().children else directory.chapters
                        assertRejectedStarts(session, listOf(entries[1], entries[3]), entries[2], kind, BookPosition(0, 0))
                        val scan = session.scanSupplements()
                        assertFalse(scan.complete)
                        assertTrue(scan.entries.isEmpty())
                        val d = session.extractChapters(setOf(directory.chapters.last().id))
                        assertEquals("D", d.completeText)
                        assertEquals(listOf(EpubResourceSlice(0, 15, 16)), d.selection.slices)
                    }
                }
            }
        }
    }

    @Test fun earliestProblemDeterminesWhetherAReversedRangeHasASafePrefix() = runBlocking {
        val a = link("../Setup/a.xhtml", "A")
        val placed = link("../Setup/b.xhtml#missing", "Bad anchor")
        val unplaced = link("https://example.invalid/unknown", "Unplaced")
        for (placedFirst in listOf(false, true)) {
            val problems = if (placedFirst) placed + unplaced else unplaced + placed
            val toc = link("../Setup/c.xhtml#c", "C") + a + problems + a + link("../Setup/c.xhtml#d", "D")
            val file = book(toc, linkedMapOf("a.xhtml" to "<p>A</p>", "b.xhtml" to "<p>Unknown</p>",
                "c.xhtml" to "<p id='c'>C</p><p id='d'>D</p>"))
            EpubParser().openFile(file).use { session ->
                val directory = session.validateDirectory()
                assertEquals(EpubDirectory.NAV, directory.source)
                val entries = directory.chapters
                val aliases = listOf(entries[1], entries[4])
                if (placedFirst) {
                    val request = session.selectChapters(aliases.map { it.id }.toSet())
                    val result = session.extractSelection(request)
                    assertEquals("A", result.text)
                    assertNull(result.completeText)
                    assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
                    assertEquals(listOf(EpubResourceSlice(0, 0, 1)), result.selection.slices)
                    assertEquals(result.selection, session.countSelection(request))
                    for (node in aliases) {
                        assertTrue(result.selection.warnings.any { it.chapterId == node.id &&
                            it.code == EpubWarningCode.MISSING_ANCHOR && it.relatedChapterId == entries[2].id })
                    }
                } else {
                    assertRejectedStarts(session, aliases, entries[2], EpubBoundaryKind.UNKNOWN, BookPosition(0, 0))
                }
                assertTrue(session.scanSupplements().entries.isEmpty())
                assertEquals("D", session.extractChapters(setOf(entries.last().id)).completeText)
            }
        }
    }

    @Test fun reversedChapterCannotReappearAsASupplement() = runBlocking {
        val toc = link("../Setup/a.xhtml#missing", "Broken") + link("../Setup/a.xhtml#c", "C") +
            link("../Setup/a.xhtml#a", "A")
        val body = "<p id='a'>A</p><p>Unknown</p><p id='c'>C</p>"
        EpubParser().openFile(book(toc, mapOf("a.xhtml" to body))).use { session ->
            val directory = session.validateDirectory()
            assertEquals(EpubDirectory.NAV, directory.source)
            val (broken, c, a) = directory.chapters
            assertRejectedStarts(session, listOf(a), broken, EpubBoundaryKind.MISSING_ANCHOR, BookPosition(0, 0))
            assertNull(session.extractChapters(setOf(a.id)).completeText)
            val scan = session.scanSupplements()
            assertFalse(scan.complete)
            assertEquals(setOf(0), scan.uncertainSpineIndices)
            assertTrue(scan.entries.isEmpty())
            assertTrue(session.uncoveredLinearText().isEmpty())
            val result = session.extractChapters(setOf(c.id))
            assertEquals("C", result.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 12, 13)), result.selection.slices)
        }
    }

    @Test fun reversedAliasesProtectTheGapAcrossFilesButKeepThePreface() = runBlocking {
        val alias = link("../Setup/a.xhtml#a", "A")
        val toc = group("Group", link("../Setup/a.xhtml#dup", "Broken") + link("../Setup/c.xhtml#c", "C") +
            alias + alias + alias) + link("../Setup/d.xhtml", "D")
        val file = book(toc, linkedMapOf("pre.xhtml" to "<p>Preface</p>",
            "a.xhtml" to "<p id='a'>A</p><p id='dup'>Unknown</p><p id='dup'>More</p>",
            "b.xhtml" to "<p>Continuation</p>", "c.xhtml" to "<p>Tail</p><p id='c'>C</p>",
            "d.xhtml" to "<p>D</p>"))
        EpubParser().openFile(file).use { session ->
            val directory = session.validateDirectory()
            assertEquals(EpubDirectory.NAV, directory.source)
            val entries = directory.chapters.first().children
            assertRejectedStarts(session, entries.drop(2), entries.first(), EpubBoundaryKind.DUPLICATE_ANCHOR,
                BookPosition(1, 0))
            val scan = session.scanSupplements()
            assertFalse(scan.complete)
            assertEquals(setOf(1, 2, 3), scan.uncertainSpineIndices)
            val preface = scan.entries.single()
            assertEquals(EpubResourceSlice(0, 0, 7), preface.slice)
            assertEquals(ChapterStatus.AVAILABLE, preface.unit.status)
            val request = EpubUnitSelection(scan.version, setOf(preface.unit.id))
            val extracted = session.extractSupplement(preface)
            assertEquals("Preface", extracted.completeText)
            assertEquals(extracted, session.extractSelection(request))
            assertEquals(extracted.selection, session.countSelection(request))
            val c = session.chapterUnits(entries[1].id).single()
            val mixed = request.copy(unitIds = setOf(c.id, preface.unit.id))
            val result = session.extractSelection(mixed)
            assertEquals("Preface\n\nC", result.completeText)
            assertEquals(listOf(preface.slice, EpubResourceSlice(3, 6, 7)), result.selection.slices)
            assertEquals(EpubCapacity.FITS_EDITOR, result.selection.capacity)
            assertEquals(result.selection, session.countSelection(mixed))
            assertEquals("D", session.extractChapters(setOf(directory.chapters.last().id)).completeText)
        }
    }

    @Test fun aPartialChapterProtectsOnlyTheSuffixAfterItsSafePrefix() = runBlocking {
        val start = link("../Setup/a.xhtml#start", "Start")
        val toc = start + link("../Setup/b.xhtml#missing", "Broken") + link("../Setup/c.xhtml#c", "C") + start
        val file = book(toc, linkedMapOf("a.xhtml" to "<p>Intro</p><p id='start'>Start</p>",
            "b.xhtml" to "<p>Unknown</p>", "c.xhtml" to "<p>Tail</p><p id='c'>C</p>"))
        EpubParser().openFile(file).use { session ->
            val directory = session.validateDirectory()
            assertEquals(EpubDirectory.NAV, directory.source)
            val (first, broken, c, alias) = directory.chapters
            for (node in listOf(first, alias)) {
                val chapter = session.countChapter(node.id)
                assertEquals(ChapterStatus.PARTIAL, chapter.status)
                assertEquals(listOf(ChapterRange(BookPosition(0, 7), BookPosition(1, 0))), chapter.ranges)
                assertTrue(chapter.warnings.any { it.relatedChapterId == broken.id })
            }
            val request = session.selectChapters(setOf(first.id, alias.id))
            val result = session.extractSelection(request)
            assertEquals("Start", result.text)
            assertNull(result.completeText)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(EpubCapacity.UNKNOWN, result.selection.capacity)
            assertEquals(listOf(EpubResourceSlice(0, 7, 12)), result.selection.slices)
            assertEquals(result.selection, session.countSelection(request))
            val scan = session.scanSupplements()
            assertFalse(scan.complete)
            assertEquals(setOf(1, 2), scan.uncertainSpineIndices)
            val intro = scan.entries.single()
            assertEquals(EpubResourceSlice(0, 0, 7), intro.slice)
            val supplement = session.extractSupplement(intro)
            assertEquals("Intro\n\n", supplement.completeText)
            assertEquals(supplement.selection, session.countSelection(EpubUnitSelection(scan.version, setOf(intro.unit.id))))
            assertEquals("C", session.extractChapters(setOf(c.id)).completeText)
        }
    }

    @Test fun trustedChildBoundaryStillProtectsAliasesWhenTheParentEndIsReversed() = runBlocking {
        val child = link("../Setup/a.xhtml#a", "Child")
        val toc = link("../Setup/a.xhtml#c", "C") +
            link("../Setup/a.xhtml#a", "Parent", child + link("../Setup/a.xhtml#b", "B")) +
            link("https://example.invalid/unknown", "Broken") + link("../Setup/a.xhtml#a", "Alias") +
            link("../Setup/a.xhtml#d", "D")
        val body = "<p id='a'>A</p><p id='b'>B</p><p>Unknown</p><p id='c'>C</p><p id='d'>D</p>"
        EpubParser().openFile(book(toc, mapOf("a.xhtml" to body))).use { session ->
            val directory = session.validateDirectory()
            assertEquals(EpubDirectory.NAV, directory.source)
            val (_, parent, broken, alias, d) = directory.chapters
            val own = session.chapterUnits(parent.id, false).single()
            assertEquals(ChapterStatus.UNRELIABLE_BOUNDARY, own.status)
            assertTrue(own.ranges.isEmpty())
            assertTrue(own.warnings.any { it.relatedChapterId == broken.id })
            val ownRequest = EpubUnitSelection(directory.version, setOf(own.id))
            assertNull(session.extractSelection(ownRequest).completeText)
            val first = session.chapterUnits(parent.children.first().id).single()
            val last = session.chapterUnits(alias.id).single()
            assertEquals(listOf(ChapterRange(BookPosition(0, 0), BookPosition(0, 3))), first.ranges)
            assertEquals(first.ranges, last.ranges)
            val request = EpubUnitSelection(directory.version, setOf(first.id, last.id))
            val result = session.extractSelection(request)
            assertEquals("A\n\n", result.completeText)
            assertEquals(listOf(EpubResourceSlice(0, 0, 3)), result.selection.slices)
            assertEquals(result.selection, session.countSelection(request))
            assertEquals("D", session.extractChapters(setOf(d.id)).completeText)
            assertTrue(session.scanSupplements().entries.isEmpty())
        }
    }

    private suspend fun assertRejectedStarts(session: EpubBookSession, nodes: List<EpubChapterNode>,
                                             broken: EpubChapterNode, kind: EpubBoundaryKind, start: BookPosition) {
        val units = nodes.map { node ->
            val chapter = session.countChapter(node.id)
            assertEquals(start, chapter.startBoundary?.position)
            assertEquals(EpubBoundary(kind, chapterId = broken.id), chapter.endBoundary)
            assertEquals(ChapterStatus.UNRELIABLE_BOUNDARY, chapter.status)
            assertEquals(EpubCapacity.UNKNOWN, chapter.capacity)
            assertTrue(chapter.ranges.isEmpty())
            assertTrue(chapter.warnings.any { it.chapterId == node.id && it.relatedChapterId == broken.id })
            session.chapterUnits(node.id).single()
        }
        val ids = units.map { it.id }.toSet()
        assertEquals(nodes.size, ids.size)
        assertTrue(units.all { it.status == ChapterStatus.UNRELIABLE_BOUNDARY && it.ranges.isEmpty() })
        if (nodes.size > 1) assertTrue(units.all { it.sharesStart })
        val selections = ids.map { setOf(it) }.toMutableSet()
        selections.add(ids)
        for (selected in selections) {
            val request = EpubUnitSelection(session.directorySnapshot.version, selected)
            val result = session.extractSelection(request)
            assertEquals(result.selection, session.countSelection(request))
            assertEquals(EpubCompleteness.UNRELIABLE_BOUNDARY, result.selection.completeness)
            assertEquals(EpubCapacity.UNKNOWN, result.selection.capacity)
            assertEquals(0L, result.selection.utf16Length)
            assertTrue(result.selection.slices.isEmpty())
            assertTrue(result.selection.warnings.any { it.relatedChapterId == broken.id })
            assertNull(result.text)
            assertNull(result.completeText)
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
