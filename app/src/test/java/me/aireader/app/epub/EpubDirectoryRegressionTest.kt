package me.aireader.app.epub

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubDirectoryRegressionTest {
    @get:Rule val temp = TemporaryFolder()
    private val navItem = item("nav", "../Navigation/contents.html", extra = "properties='nav'")
    private val ncxItem = item("ncx", "../Navigation/toc-custom.ncx", "application/x-dtbncx+xml")

    @Test fun allBrokenAnchorsAdvanceToNcxThenSpineAndInvalidateOldSelections() = runBlocking {
        for ((target, expected) in listOf("a" to EpubDirectory.NCX, "missing" to EpubDirectory.SPINE)) {
            val opf = packageXml(navItem + ncxItem + item("a", "a.xhtml"), ref("a"))
            val file = fixture(temp.newFile(), opf, mapOf("Book/Setup/a.xhtml" to "<p id='a'>Text</p>",
                TOC_PATH to nav(link("../Setup/a.xhtml#broken", "Provisional")),
                NCX_PATH to ncx(point("toc", "Legacy", "../Setup/a.xhtml#$target"))))
            EpubParser().openFile(file).use { book ->
                val initial = book.directorySnapshot
                assertEquals(EpubDirectory.NAV, initial.source)
                assertFalse(initial.validated)
                assertEquals(0, book.workload().contentReads)
                val oldId = EpubTextUnitId(initial.version, initial.chapters.single().id)
                val old = EpubUnitSelection(initial.version, setOf(oldId))
                val validated = book.validateDirectory()
                assertTrue(validated.validated)
                assertEquals(expected, validated.source)
                assertTrue(validated.version.revision > initial.version.revision)
                assertEquals(initial.version.sessionId, validated.version.sessionId)
                assertEpubError(EpubError.STALE_SELECTION) { book.extractSelection(old) }
                assertEpubError(EpubError.STALE_SELECTION) {
                    book.countSelection(EpubUnitSelection(validated.version, setOf(oldId)))
                }
                assertEpubError(EpubError.STALE_SELECTION) { book.chapterUnits(initial.chapters.single().id) }
                assertEquals("Text", book.extractChapters(setOf(validated.chapters.single().id)).completeText)
                val scan = book.scanSupplements()
                assertEquals(validated.version, scan.version)
                assertTrue(scan.complete)
                assertTrue(scan.uncertainSpineIndices.isEmpty())
                assertTrue(book.warnings.any { it.code == EpubWarningCode.INVALID_DIRECTORY && it.resource == TOC_PATH })
                assertEquals(1, book.workload().cachedBoundaryTables)
            }
        }
    }

    @Test fun validationStopsAfterFindingAnEarlySelectableChapterInAGroup() = runBlocking {
        val content = (1..8).associate { "Book/Setup/$it.xhtml" to "<p id='a'>Chapter $it</p>" }
        val items = (1..8).joinToString("") { item("b$it", "$it.xhtml") }
        val spine = (1..8).joinToString("") { ref("b$it") }
        val toc = group("Group", (1..8).joinToString("") { link("../Setup/$it.xhtml#a", "Chapter $it") })
        val file = fixture(temp.newFile(), packageXml(navItem + items, spine), content + (TOC_PATH to nav(toc)))
        EpubParser().openFile(file).use { book ->
            val snapshot = book.validateDirectory()
            assertEquals(EpubDirectory.NAV, snapshot.source)
            assertEquals(ChapterStatus.GROUP, snapshot.chapters.single().initialStatus)
            assertEquals(2, book.workload().contentReads)
            assertEquals(2, book.workload().boundaryBuilds)
        }
    }

    @Test fun spineRetainsUnavailableSlotsAndActualFallbackOccurrences() = runBlocking {
        val items = item("a", "a.xhtml") + item("missing", "missing.xhtml") +
            item("unknown", "image.bin", "image/example") +
            item("badfallback", "document.bin", "application/example", "fallback='absent'") +
            item("supported", "supported.bin", "application/example", "fallback='target'") +
            item("target", "target.xhtml") + item("malformed", "malformed.xhtml")
        val ids = listOf("a", "unmapped", "missing", "unknown", "badfallback", "supported", "malformed", "supported")
        val file = fixture(temp.newFile(), packageXml(items, ids.joinToString("") { ref(it) }),
            mapOf("Book/Setup/a.xhtml" to "<p>A</p>", "Book/Setup/target.xhtml" to "<p>Fallback</p>"),
            raw = mapOf("Book/Setup/malformed.xhtml" to byteArrayOf(0xc3.toByte(), 0x28)))
        EpubParser().openFile(file).use { book ->
            assertEquals(EpubDirectory.SPINE, book.directorySource)
            assertEquals(ids, book.spine.map { it.manifestId })
            assertEquals(ids.indices.map { "spine:$it" }, book.chapters.map { it.id })
            assertEquals(listOf(null, EpubSpineProblem.UNMAPPED_ID, EpubSpineProblem.MISSING_RESOURCE,
                EpubSpineProblem.UNSUPPORTED_MEDIA, EpubSpineProblem.BROKEN_FALLBACK, null, null, null),
                book.spine.map { it.problem })
            assertEquals("Book/Setup/target.xhtml", book.spine[5].path)
            val valid = book.extractChapters(setOf("spine:0", "spine:5", "spine:7"))
            assertEquals("A\n\nFallback\n\nFallback", valid.completeText)
            assertFalse(valid.selection.coversAllLinearPositions)
            val all = book.extractChapters(book.chapters.map { it.id }.toSet())
            assertEquals(valid.text, all.text)
            assertEquals(listOf(0, 5, 7), all.selection.slices.map { it.spineIndex })
            assertEquals(EpubCompleteness.PARTIAL, all.selection.completeness)
            assertEquals(listOf(1, 2, 3, 4, 6), all.selection.failedResources.map { it.spineIndex })
            assertEquals(EpubError.INVALID_CONTENT, all.selection.failedResources.last().error)
            assertEquals(ChapterStatus.INVALID_TARGET, book.countChapter("spine:6").status)
        }
    }

    @Test fun fallbackMemoizesLongChainsIncludingCyclesAndChecksCancellation() {
        val manifest = mutableMapOf<String, EpubManifestItem>()
        fun put(id: String, next: String?, type: String = "application/example") {
            manifest[id] = EpubManifestItem(id, id, id, type, emptySet(), next)
        }
        put("content", null, "application/xhtml+xml")
        for (i in 0..300) put("ref$i", if (i == 300) "content" else "ref${i + 1}")
        put("cycle", "other")
        put("other", "cycle")
        put("broken", "absent")
        put("unsupported", null)
        var checks = 0
        var probes = 0
        val resolver = EpubFallbacks(manifest, { probes++; it == "content" }, emptySet()) { checks++ }
        assertEquals("content", resolver.resolve("ref0").item?.id)
        val firstTraversal = checks
        for (i in 0..300) assertEquals("content", resolver.resolve("ref$i").item?.id)
        assertEquals(1, probes)
        assertEquals(2 * 301, checks - firstTraversal) // One request check and one memo lookup per result.
        assertEquals(EpubSpineProblem.FALLBACK_CYCLE, resolver.resolve("other").problem)
        assertEquals(EpubSpineProblem.FALLBACK_CYCLE, resolver.resolve("cycle").problem)
        assertEquals(EpubSpineProblem.BROKEN_FALLBACK, resolver.resolve("broken").problem)
        assertEquals(EpubSpineProblem.UNSUPPORTED_MEDIA, resolver.resolve("unsupported").problem)
        assertEquals(EpubSpineProblem.UNMAPPED_ID, resolver.resolve("absent").problem)
        assertThrows(CancellationException::class.java) {
            var inspected = 0
            EpubFallbacks(manifest, { true }, emptySet()) {
                if (++inspected == 20) throw CancellationException()
            }.resolve("ref0")
        }
    }

    @Test fun aBookWithOnlyUnavailableLinearPositionsStillReportsThePositions() = runBlocking {
        val opf = packageXml(item("unknown", "image.bin", "image/example"), ref("unknown") + ref("missing"))
        val file = fixture(temp.newFile(), opf, mapOf("Book/Setup/image.bin" to "image"))
        EpubParser().openFile(file).use { book ->
            assertEquals(EpubDirectory.SPINE, book.validateDirectory().source)
            val selected = book.extractChapters(book.chapters.map { it.id }.toSet())
            assertEquals(EpubCompleteness.UNAVAILABLE, selected.selection.completeness)
            assertEquals(EpubCapacity.UNKNOWN, selected.selection.capacity)
            assertEquals(listOf(EpubSpineProblem.UNSUPPORTED_MEDIA, EpubSpineProblem.UNMAPPED_ID),
                selected.selection.failedResources.map { it.spineProblem })
            assertNull(selected.text)
        }
    }

    @Test fun batchAndIndividualStatisticsReuseBoundariesWithNoCacheableBody() = runBlocking {
        val file = manyChapters()
        for (limits in listOf(EpubLimits(cacheEntries = 0), EpubLimits(cacheWeight = 64))) {
            val book = EpubParser(limits).openFile(file)
            book.use {
                val ids = book.validateDirectory().chapters.map { it.id }
                assertEquals(1, book.workload().contentReads)
                assertEquals(1, book.workload().boundaryBuilds)
                val batch = book.countChapters(ids.toSet())
                assertEquals(ids, batch.map { it.id })
                assertEquals(ChapterLength.Counted("Chapter 1\n\n".length.toLong()), batch.first().length)
                assertEquals(ChapterLength.Counted("Chapter 240".length.toLong()), batch.last().length)
                assertEquals(2, book.workload().contentReads)
                for (id in ids.take(8)) assertEquals(batch.first { it.id == id }, book.countChapter(id))
                assertEquals(1, book.workload().boundaryBuilds)
                assertEquals(0, book.workload().cachedContent)
            }
            assertEquals(0, book.workload().cachedBoundaryTables)
        }
    }

    @Test fun titleWeightRejectsOversizedEntriesAndLruEvictionKeepsTextStable() = runBlocking {
        val short = IndexedEpubText("x", mapOf("a" to 0), setOf("ambiguous"), "T")
        val long = short.copy(title = "T".repeat(500))
        assertEquals(499L, long.cacheWeight("a.xhtml") - short.cacheWeight("a.xhtml"))
        assertTrue(short.cacheWeight("a.xhtml") > short.copy(title = null, anchors = emptyMap(), ambiguous = emptySet())
            .cacheWeight("a.xhtml"))
        val items = listOf("a", "b", "c", "long").joinToString("") { item(it, "$it.xhtml") }
        val spine = listOf("a", "b", "c", "long").joinToString("") { ref(it) }
        val contents = mapOf("Book/Setup/a.xhtml" to html("<p id='a'>A</p>"),
            "Book/Setup/b.xhtml" to html("<p>B</p>"), "Book/Setup/c.xhtml" to html("<p>C</p>"),
            "Book/Setup/long.xhtml" to html("<p>Long</p>", "T".repeat(700)))
        val file = fixture(temp.newFile(), packageXml(items, spine), contents)
        EpubParser(EpubLimits(cacheWeight = 240)).openFile(file).use { book ->
            suspend fun extractWithReads(index: Int): Pair<String?, Int> {
                val before = book.workload().contentReads
                val text = book.extractChapters(setOf("spine:$index")).completeText
                return text to (book.workload().contentReads - before)
            }
            val extracted = listOf(0, 1, 0, 2, 3, 0, 1).map { extractWithReads(it) }
            // The first oversized resource read builds its boundary table. Extraction reads it again.
            assertEquals(listOf("A" to 1, "B" to 1, "A" to 0, "C" to 1, "Long" to 2, "A" to 0, "B" to 1), extracted)
            assertEquals(2, book.workload().cachedContent)
            assertTrue(book.workload().cachedWeight <= 240)
            assertEquals("Long" to 1, extractWithReads(3))
        }
    }

    @Test fun waitingStatisticsCanBeCancelledAndTheSessionRemainsUsable() = runBlocking {
        val file = manyChapters()
        EpubParser(EpubLimits(cacheEntries = 0)).openFile(file).use { book ->
            val ids = book.validateDirectory().chapters.map { it.id }
            val first = async {
                // Each task is serial. Repeated cancellation must leave the boundary table usable.
                repeat(15) { book.countChapters(ids.toSet()) }
            }
            withTimeout(10_000) {
                while (book.workload().contentReads < 2) yield()
            }
            val pending = async { book.countChapter(ids.last()) }
            yield()
            pending.cancelAndJoin()
            assertTrue(pending.isCancelled)
            first.cancelAndJoin()
            assertEquals("Chapter 240", book.extractChapters(setOf(ids.last())).completeText)
            assertEquals(1, book.workload().boundaryBuilds)
        }
    }

    @Test fun batchStatisticsKeepWarningsLocalAcrossHundredsOfBrokenPositions() = runBlocking {
        val count = 600
        val missing = (1..count).joinToString("") { item("missing$it", "missing$it.xhtml") }
        val refs = (1..count).joinToString("") { ref("missing$it", false) }
        val links = (1..count).joinToString("") { link("../Setup/missing$it.xhtml", "Missing $it") }
        val toc = link("../Setup/a.xhtml#a", "A") + link("../Setup/a.xhtml#bad", "Bad anchor") +
            link("../Setup/a.xhtml#b", "B") + link("../Setup/a.xhtml#c", "C") + links
        val opf = packageXml(navItem + item("a", "a.xhtml") + missing, ref("a") + refs)
        val file = fixture(temp.newFile(), opf, mapOf(TOC_PATH to nav(toc),
            "Book/Setup/a.xhtml" to "<p id='a'>A</p><p>Unknown</p><p id='b'>B</p><p id='c'>C</p>"))
        EpubParser().openFile(file).use { book ->
            val directory = book.validateDirectory()
            val (a, bad, b) = directory.chapters
            assertEquals(EpubDirectory.NAV, directory.source)
            assertEquals(count, book.packageWarnings.count { it.code == EpubWarningCode.MISSING_SPINE_ITEM })
            assertEquals(count, book.warnings.count { it.code == EpubWarningCode.INVALID_TARGET })
            assertTrue(directory.warnings.all { it.chapterId == null })
            assertTrue(book.warnings.size >= 3 * count)
            val ids = directory.chapters.map { it.id }.toSet()
            val batch = book.countChapters(ids)
            assertEquals(ids.toList(), batch.map { it.id })
            assertTrue(batch.sumOf { it.warnings.size } <= count + 4)
            assertEquals(ChapterStatus.UNRELIABLE_BOUNDARY, batch[0].status)
            assertEquals(listOf(EpubWarning(EpubWarningCode.MISSING_ANCHOR, "Book/Setup/a.xhtml", a.id, bad.id)),
                batch[0].warnings)
            assertEquals(ChapterLength.Counted(3), batch[2].length)
            assertTrue(batch[2].warnings.isEmpty())
            for (result in listOf(batch[0], batch[1], batch[2], batch.last())) {
                assertEquals(result, book.countChapter(result.id))
            }
            assertEquals(1, batch.last().warnings.size)
            assertEquals(batch.last().id, batch.last().warnings.single().chapterId)
            val result = book.extractChapters(setOf(a.id, b.id))
            assertEquals("B\n\n", result.text)
            assertNull(result.completeText)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
            assertEquals(batch[0].warnings, result.selection.warnings)
        }
    }

    @Test fun identicalCrossResourceCountsReuseLengthsUnderTheActualReadBudget() = runBlocking {
        val aliases = 18
        val parts = listOf("A".repeat(1_500), "B".repeat(1_500), "C".repeat(1_500))
        val expected = parts.joinToString("\n\n")
        val toc = (0 until aliases).joinToString("") { link("../Setup/a.xhtml#a", if (it == 1) "" else "Alias $it") }
        val opf = packageXml(navItem + listOf("a", "b", "c").joinToString("") { item(it, "$it.xhtml") },
            ref("a") + ref("b") + ref("c"))
        val file = fixture(temp.newFile(), opf, mapOf(TOC_PATH to nav(toc), "Book/Setup/a.xhtml" to "<p id='a'>${parts[0]}</p>",
            "Book/Setup/b.xhtml" to "<p>${parts[1]}</p>", "Book/Setup/c.xhtml" to "<p>${parts[2]}</p>"))
        val limits = listOf(EpubLimits(taskBytes = 6_000, cacheEntries = 0), EpubLimits(taskBytes = 6_000, cacheWeight = 100),
            EpubLimits(taskBytes = 6_000, cacheWeight = 1_800))
        for (limit in limits) {
            EpubParser(limit).openFile(file).use { book ->
                val directory = book.validateDirectory()
                val ids = directory.chapters.map { it.id }.toSet()
                val before = book.workload()
                assertEquals(1, before.contentReads)
                assertEquals(1, before.boundaryBuilds)
                val counts = book.countChapters(ids)
                val after = book.workload()
                assertEquals(if (before.cachedContent == 1) 2 else 3, after.contentReads - before.contentReads)
                assertEquals(1, after.boundaryBuilds)
                assertEquals(1, after.lastBatchMeasures)
                assertEquals(aliases - 1, after.lastBatchMeasureHits)
                assertTrue(after.cachedContent <= 1)
                assertTrue(counts.all {
                    it.status == ChapterStatus.AVAILABLE && it.length == ChapterLength.Counted(expected.length.toLong()) &&
                        it.capacity == EpubCapacity.FITS_EDITOR &&
                        it.ranges == listOf(ChapterRange(BookPosition(0, 0), BookPosition(3, 0)))
                })
                assertEquals(listOf(counts[1].id), counts.flatMap { it.warnings }
                    .filter { it.code == EpubWarningCode.MISSING_TITLE }.map { it.chapterId })
                val result = book.extractChapters(setOf(ids.first()))
                assertEquals(EpubCompleteness.COMPLETE, result.selection.completeness)
                assertEquals(expected, result.completeText)
                assertEquals(4L, result.selection.utf16Length - parts.sumOf { it.length })
                if (limit.cacheEntries == 0) {
                    val reads = book.workload().contentReads
                    val pending = async {
                        repeat(50) { book.countChapters(ids) }
                        awaitCancellation()
                    }
                    withTimeout(10_000) {
                        while (book.workload().contentReads == reads) yield()
                    }
                    pending.cancelAndJoin()
                    assertTrue(pending.isCancelled)
                    val retryReads = book.workload().contentReads
                    assertEquals(counts, book.countChapters(ids))
                    assertEquals(3, book.workload().contentReads - retryReads)
                    assertEquals(1, book.workload().boundaryBuilds)
                    assertEquals(aliases - 1, book.workload().lastBatchMeasureHits)
                }
            }
        }
    }

    @Test fun crossResourceCountReusePreservesReadFailures() = runBlocking {
        val toc = link("../Setup/a.xhtml", "First alias") + link("../Setup/a.xhtml", "Second alias")
        val opf = packageXml(navItem + item("a", "a.xhtml") + item("missing", "missing.xhtml") + item("c", "c.xhtml"),
            ref("a") + ref("missing") + ref("c"))
        val file = fixture(temp.newFile(), opf, mapOf(TOC_PATH to nav(toc), "Book/Setup/a.xhtml" to "<p>A</p>",
            "Book/Setup/c.xhtml" to "<p>C</p>"))
        EpubParser(EpubLimits(cacheEntries = 0)).openFile(file).use { book ->
            val ids = book.validateDirectory().chapters.map { it.id }.toSet()
            val before = book.workload()
            val counts = book.countChapters(ids)
            assertEquals(2, book.workload().contentReads - before.contentReads)
            assertEquals(1, book.workload().lastBatchMeasureHits)
            for (chapter in counts) {
                assertEquals(ChapterStatus.PARTIAL, chapter.status)
                assertEquals(ChapterLength.Partial(EpubTextLength(4, 4)), chapter.length)
                assertEquals(listOf(1), chapter.failedResources.map { it.spineIndex })
                assertEquals(EpubCapacity.UNKNOWN, chapter.capacity)
            }
            val result = book.extractChapters(ids)
            assertEquals("A\n\nC", result.text)
            assertNull(result.completeText)
            assertEquals(EpubCompleteness.PARTIAL, result.selection.completeness)
        }
    }

    private fun manyChapters(): java.io.File {
        val items = navItem + item("a", "a.xhtml")
        val links = (1..240).joinToString("") { link("../Setup/a.xhtml#c$it", "Chapter $it") }
        val body = (1..240).joinToString("") { "<p id='c$it'>Chapter $it</p>" }
        return fixture(temp.newFile(), packageXml(items, ref("a")),
            mapOf(TOC_PATH to nav(links), "Book/Setup/a.xhtml" to html(body)))
    }
}
