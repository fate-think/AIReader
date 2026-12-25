package me.aireader.app

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import me.aireader.app.epub.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubSelectionIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun formalImportRestoresVerifiedOwnAndSupplementBodiesAndReplacesThroughTheSameSession() = scenario {
        val path = "../Setup/chapter.xhtml"
        val file = book(link(path, "Parent", link("$path#child", "Child")), linkedMapOf(
            "pre.xhtml" to "<p>Preface</p>", "chapter.xhtml" to "<p>Intro</p><p id='child'>Child</p>"))
        val cache = temp.newFolder()
        val closes = AtomicInteger()
        val source = EpubImportSource(file.toURI().toString(), file.name, "application/epub+zip")
        val controller = PendingEpubImport(this, {
            val actual = SelectionBook(EpubParser().openStream(cache, file.name) { file.inputStream() })
            object : EpubSelectionBook by actual {
                override fun close() {
                    actual.close()
                    closes.incrementAndGet()
                }
            }
        }, debounceMillis = 0)
        var owner: EpubImportSession? = null
        try {
            controller.open(source)
            val initial = controller.awaitReady()
            val parent = initial.index.snapshot.chapters.single()
            controller.toggleExpanded(parent.id)
            controller.toggleRow(chapter(parent.id))
            controller.awaitConfirmed()
            controller.scanSupplements()
            val supplements = controller.awaitReady { it.supplements is EpubSupplements.Found }
            val preface = (supplements.supplements as EpubSupplements.Found).entries.single().id
            controller.toggleRow(EpubRowKey.Supplement(preface))
            val all = controller.awaitConfirmed()
            controller.setQuery("Parent")
            controller.toggleOnlySelected()

            val first = EpubImportTransaction(DocumentImportTarget(ArticleDocument.plain(), Any()), source)
            var confirmed: ConfirmedEpubSelection? = null
            assertTrue(controller.confirm(all.selected) {
                confirmed = it
                first.canAccept(it)
            })
            val accepted = checkNotNull(confirmed)
            owner = accepted.session
            assertTrue(first.accept(accepted))
            val initialArticle = first.prepared(accepted, accepted.extract()).let {
                ArticleDocument.plain(it.text, it.source)
            }
            assertEquals("Preface\n\nIntro\n\nChild", initialArticle.current)
            assertEquals(0, closes.get())
            assertEquals(1, cache.listFiles()!!.size)

            val committed = first.committed()
            controller.resume(committed.source, committed.session, committed.snapshot)
            val restored = controller.awaitReady()
            assertEquals(all.selected, restored.selected)
            assertEquals(all.total, restored.total)
            assertEquals("", restored.query)
            assertFalse(restored.onlySelected)
            assertEquals(setOf(parent.id), restored.expanded)
            assertTrue(checkNotNull(restored.own[parent.id]?.id) in restored.selected.unitIds)
            assertTrue(restored.supplementChosen(preface))
            assertFalse(restored.canConfirm)
            assertFalse(controller.confirm(restored.selected) { error("Identical selection") })

            controller.toggleRow(EpubRowKey.Supplement(preface))
            controller.awaitConfirmed()
            controller.toggleRow(EpubRowKey.Supplement(preface))
            val same = controller.awaitReady { it.matchesCommitted && it.total is EpubTotal.Measured }
            assertFalse(same.canConfirm)
            controller.toggleRow(EpubRowKey.Supplement(preface))
            controller.awaitConfirmed()
            controller.cancel()

            controller.resume(committed.source, committed.session, committed.snapshot)
            assertEquals(all.selected, controller.awaitReady().selected)
            assertEquals(0, closes.get())
            controller.toggleRow(EpubRowKey.Supplement(preface))
            val changed = controller.awaitConfirmed()
            val reselect = EpubImportTransaction(DocumentImportTarget(initialArticle, Any()), source, committed)
            var second: ConfirmedEpubSelection? = null
            assertTrue(controller.confirm(changed.selected) {
                second = it
                reselect.canAccept(it)
            })
            val chosen = checkNotNull(second)
            assertTrue(reselect.accept(chosen))
            assertSame(accepted.session, chosen.session)
            val replacement = reselect.prepared(chosen, chosen.extract()).let {
                ArticleDocument.plain(it.text, it.source)
            }
            assertEquals("Intro\n\nChild", replacement.current)
            assertEquals(changed.selected, reselect.committed().snapshot.selected)
            assertEquals(all.selected, committed.snapshot.selected)
            assertEquals(0, closes.get())
            committed.session.release()
            committed.session.release()
            assertEquals(1, closes.get())
            assertTrue(cache.listFiles()!!.isEmpty())
            assertTrue(file.isFile)
        } finally {
            controller.cancel()
            owner?.release()
        }
    }

    @Test fun aliasesKeepSeparateIdsWhileTheRealParserDeduplicatesSelectionLength() = scenario {
        val toc = link("../Setup/chapter.xhtml#start", "Alias one") +
            link("../Setup/chapter.xhtml#start", "Alias two") +
            link("../Setup/chapter.xhtml#end", "Next")
        val file = book(toc, mapOf("chapter.xhtml" to "<p id='start'>Shared</p><p id='end'>Other</p>"))
        val controller = open(file)
        try {
            val root = controller.awaitReady().index.snapshot.chapters
            controller.toggleRow(chapter(root[0].id))
            val single = controller.awaitConfirmed()
            controller.toggleRow(chapter(root[1].id))
            val aliases = controller.awaitConfirmed()
            assertEquals(2, aliases.selected.unitIds.size)
            assertEquals(single.characters(), aliases.characters())
            controller.toggleRow(chapter(root[0].id))
            val second = controller.awaitConfirmed()
            assertEquals(1, second.selected.unitIds.size)
            assertNotEquals(single.selected, second.selected)
            assertEquals(single.characters(), second.characters())
        } finally { controller.cancel() }
    }

    @Test fun actualParentStatisticsAndOwnBodyRemainAccurateAfterExcludingAChild() = scenario {
        val toc = link("../Setup/chapter.xhtml", "Parent",
            link("../Setup/chapter.xhtml#a", "A") + link("../Setup/chapter.xhtml#b", "B") +
                group("Group", link("../Setup/chapter.xhtml#c", "C")))
        val file = book(toc, mapOf("chapter.xhtml" to "<p>Intro</p><p id='a'>A</p><p id='b'>B</p><p id='c'>C</p>"))
        val controller = open(file)
        try {
            val root = controller.awaitReady().index.snapshot.chapters.single()
            controller.toggleExpanded(root.id)
            val initial = controller.awaitReady { it.own[root.id]?.id != null && chapter(root.id) in it.statistics }
            assertEquals(ChapterLength.Counted(14), initial.statistics[chapter(root.id)]?.length)
            assertEquals(ChapterLength.Counted(7), initial.own[root.id]?.statistic?.length)
            val ownId = checkNotNull(initial.own[root.id]?.id)
            controller.toggleRow(EpubRowKey.Own(root.id))
            val onlyOwn = controller.awaitConfirmed()
            assertEquals(setOf(ownId), onlyOwn.selected.unitIds)
            assertEquals(7L, onlyOwn.characters())
            controller.toggleRow(chapter(root.id))
            val all = controller.awaitConfirmed()
            assertEquals(14L, all.characters())
            controller.toggleRow(chapter(root.children[1].id))
            val withoutB = controller.awaitConfirmed()
            assertTrue(checkNotNull(initial.own[root.id]?.id) in withoutB.selected.unitIds)
            assertEquals(11L, withoutB.characters())
            assertEquals(EpubCheck.PARTIAL, withoutB.projection().check(withoutB.index.entries.first()))
            controller.toggleRow(EpubRowKey.Own(root.id))
            val children = controller.awaitConfirmed()
            assertEquals(withoutB.selected.unitIds - ownId, children.selected.unitIds)
            assertEquals(4L, children.characters())
        } finally { controller.cancel() }
    }

    @Test fun realSupplementAndChapterAreCountedTogetherWithoutExtractingDuringConfirmation() = scenario {
        val toc = link("../Setup/chapter.xhtml#start", "Chapter")
        val file = book(toc, linkedMapOf("pre.xhtml" to "<p>Preface</p>",
            "chapter.xhtml" to "<p>Note</p><p id='start'>Chapter</p>"))
        val controller = open(file)
        try {
            val ready = controller.awaitReady()
            assertEquals(EpubSupplements.Idle, ready.supplements)
            controller.toggleRow(chapter(ready.index.snapshot.chapters.single().id))
            controller.awaitConfirmed()
            controller.scanSupplements()
            controller.awaitReady { it.supplements is EpubSupplements.Found }
            controller.selectSupplements()
            val mixed = controller.awaitConfirmed()
            assertEquals(3, mixed.selected.unitIds.size)
            assertEquals("Preface\n\nNote\n\nChapter".length.toLong(), mixed.characters())
            var received: ConfirmedEpubSelection? = null
            assertTrue(controller.confirm(mixed.selected) { received = it; true })
            val result = checkNotNull(received)
            try {
                assertEquals(mixed.selected, result.selection)
                // Simulate Phase 6 using the transferred session only after confirmation.
                val extraction = result.extract()
                assertEquals("Preface\n\nNote\n\nChapter", extraction.completeText)
                assertEquals(result.statistics, extraction.selection)
            } finally { result.release() }
            assertTrue(file.isFile)
            assertEpubError(EpubError.CLOSED) { result.extract() }
        } finally { controller.cancel() }
    }

    @Test fun parserCapacityStillBlocksConfirmWhenTheSelectedTextExceedsItsConfiguredTotal() = scenario {
        val file = book(link("../Setup/chapter.xhtml", "Chapter"), mapOf("chapter.xhtml" to "<p>Too long</p>"))
        val controller = open(file, EpubParser(EpubLimits(selectionChars = 5)))
        try {
            val view = controller.awaitReady()
            controller.toggleRow(chapter(view.index.snapshot.chapters.single().id))
            val oversized = controller.awaitReady { it.total is EpubTotal.Measured }
            assertEquals(1, oversized.selected.unitIds.size)
            assertEquals(EpubCapacity.EXCEEDS_TOTAL, (oversized.total as EpubTotal.Measured).value.capacity)
            assertFalse(oversized.canConfirm)
        } finally { controller.cancel() }
    }

    @Test fun realGroupedChaptersKeepOnlyDThroughOverlappingPendingSelections() = scenario {
        val toc = group("Parent", link("../Setup/chapter.xhtml#c", "C") + link("../Setup/chapter.xhtml#d", "D"))
        val file = book(toc, mapOf("chapter.xhtml" to "<p id='c'>Content C</p><p id='d'>Content D</p>"))
        lateinit var pause: PausedUnits
        lateinit var actual: SelectionBook
        val controller = PendingEpubImport(this, {
            actual = SelectionBook(EpubParser().openFile(file))
            object : EpubSelectionBook by actual {
                override suspend fun chapterUnits(id: String, includeDescendants: Boolean): List<EpubTextUnit> {
                    pause.hold(id)
                    return actual.chapterUnits(id, includeDescendants)
                }
            }
        }, debounceMillis = 0)
        controller.open(phase51Source)
        val initial = controller.awaitReady()
        val parent = initial.index.snapshot.chapters.single()
        val (c, d) = parent.children
        pause = PausedUnits(c.id)
        try {
            controller.toggleRow(chapter(c.id))
            pause.started.await()
            controller.toggleRow(chapter(parent.id))
            controller.toggleRow(chapter(c.id))
            assertFalse(controller.awaitReady().canConfirm)
            pause.finish.complete(Unit)
            val choice = controller.awaitConfirmed()
            assertEquals(setOf(d.id), choice.selected.keys())
            assertEquals("Content D".length.toLong(), choice.characters())
            var transferred: ConfirmedEpubSelection? = null
            assertTrue(controller.confirm(choice.selected) { transferred = it; true })
            val result = checkNotNull(transferred)
            try { assertEquals("Content D", result.extract().completeText) }
            finally { result.release() }
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun realParentProofKeepsItsOwnTextWithoutCountingExcludedDescendants() = scenario {
        val path = "../Setup/chapter.xhtml"
        val toc = link(path, "Parent", link("$path#c", "C") +
            group("Excluded", link("$path#a1", "A1") + link("$path#a2", "A2")) + link("$path#d", "D"))
        val file = book(toc, mapOf("chapter.xhtml" to
            "<p>Intro</p><p id='c'>Content C</p><p id='a1'>Excluded A1</p>" +
                "<p id='a2'>Excluded A2</p><p id='d'>Content D</p>"))
        lateinit var pause: PausedUnits
        val queries = mutableListOf<Pair<String, Boolean>>()
        val counts = mutableListOf<Set<String>>()
        val controller = PendingEpubImport(this, {
            val actual = SelectionBook(EpubParser().openFile(file))
            object : EpubSelectionBook by actual {
                override suspend fun chapterUnits(id: String, includeDescendants: Boolean): List<EpubTextUnit> {
                    queries.add(id to includeDescendants)
                    pause.hold(id)
                    return actual.chapterUnits(id, includeDescendants)
                }

                override suspend fun countChapters(ids: Set<String>): List<EpubResolvedChapter> {
                    counts.add(ids)
                    return actual.countChapters(ids)
                }
            }
        }, debounceMillis = 0)
        controller.open(phase51Source)
        val parent = controller.awaitReady().index.snapshot.chapters.single()
        val (c, excluded, d) = parent.children
        pause = PausedUnits(c.id)
        try {
            controller.toggleRow(chapter(c.id))
            pause.started.await()
            controller.toggleRow(chapter(parent.id))
            controller.toggleRow(chapter(excluded.id))
            pause.finish.complete(Unit)

            val chosen = controller.awaitConfirmed()
            assertEquals(listOf(c.id to true, parent.id to false, d.id to true), queries)
            assertEquals(listOf(setOf(c.id), setOf(d.id)), counts)
            assertEquals(setOf(parent.id, c.id, d.id), chosen.selected.keys())
            assertEquals(setOf(parent.id, c.id, d.id), chosen.own.keys)
            val expected = "Intro\n\nContent C\n\nContent D"
            assertEquals(expected.length.toLong(), chosen.characters())

            var transferred: ConfirmedEpubSelection? = null
            assertTrue(controller.confirm(chosen.selected) { transferred = it; true })
            val result = checkNotNull(transferred)
            try { assertEquals(expected, result.extract().completeText) }
            finally { result.release() }
        } finally { pause.finish.complete(Unit); controller.cancel() }
    }

    @Test fun realInvalidChapterCannotReverseAnIndeterminateParentClick() = scenario {
        val toc = group("Parent", link("../Setup/chapter.xhtml#missing", "X") +
            link("../Setup/chapter.xhtml#good", "C"))
        val file = book(toc, mapOf("chapter.xhtml" to "<p id='good'>Readable C</p>"))
        val controller = open(file)
        try {
            val parent = controller.awaitReady().index.snapshot.chapters.single()
            val (x, c) = parent.children
            controller.toggleRow(chapter(c.id))
            val before = controller.awaitConfirmed()
            assertEquals(setOf(c.id), before.selected.keys())
            assertEquals(EpubCheck.PARTIAL, before.projection().check(before.index.entries.first()))
            controller.toggleRow(chapter(parent.id))
            val after = controller.awaitReady { it.canConfirm && x.id in it.own }
            assertEquals(setOf(c.id), after.selected.keys())
            assertNull(after.own.getValue(x.id).id)
            assertEquals(EpubCheck.ON, after.projection().check(after.index.entries.first()))
            assertEquals("Readable C".length.toLong(), after.characters())
        } finally { controller.cancel() }
    }

    @Test fun invalidStreamOpenAndSuccessfulCloseRemoveOnlyOwnedTemporaryFilesOnIo() = scenario {
        val cache = temp.newFolder()
        val invalid = fixture(temp.newFile(), "<not-an-epub-package/>", emptyMap())
        val valid = book(link("../Setup/chapter.xhtml", "Chapter"), mapOf("chapter.xhtml" to "<p>Content</p>"))
        val parser = EpubParser()
        val closed = CompletableDeferred<Thread>()
        val ioThread = AtomicReference<Thread>()
        val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "epub-fixture-io").also(ioThread::set)
        }
        executor.asCoroutineDispatcher().use { io ->
            val owner = Thread.currentThread()
            val controller = PendingEpubImport(this, { source ->
                assertSame(ioThread.get(), Thread.currentThread())
                val original = if (source == phase51Source) invalid else valid
                val actual = SelectionBook(parser.openStream(cache, original.name) { original.inputStream() })
                object : EpubSelectionBook by actual {
                    override fun close() {
                        actual.close()
                        closed.complete(Thread.currentThread())
                    }
                }
            }, io = io, debounceMillis = 0)
            try {
                controller.open(phase51Source)
                val failure = controller.state.first { it is PendingEpubState.Failed } as PendingEpubState.Failed
                assertEquals(EpubError.INVALID_PACKAGE, failure.issue)
                assertTrue(cache.listFiles()!!.isEmpty())
                assertTrue(invalid.isFile)
                controller.open(phase51Source.copy(uri = "content://phase51/valid"))
                controller.awaitReady()
                assertEquals(1, cache.listFiles()!!.size)
                controller.cancel()
                val closingThread = closed.await()
                assertSame(ioThread.get(), closingThread)
                assertNotSame(owner, closingThread)
                assertTrue(cache.listFiles()!!.isEmpty())
                assertTrue(valid.isFile)
            } finally { controller.cancel() }
        }
    }

    private fun CoroutineScope.open(file: File, parser: EpubParser = EpubParser()): PendingEpubImport {
        val controller = PendingEpubImport(this, { SelectionBook(parser.openFile(file)) }, debounceMillis = 0)
        controller.open(EpubImportSource(file.toURI().toString(), file.name, "application/epub+zip"))
        return controller
    }

    private fun book(toc: String, contents: Map<String, String>): File {
        val navItem = item("nav", "../Navigation/contents.html", extra = "properties='nav'")
        val items = contents.keys.mapIndexed { i, name -> item("file$i", name) }.joinToString("")
        val spine = contents.keys.indices.joinToString("") { ref("file$it") }
        val resources = contents.mapKeys { "Book/Setup/${it.key}" } + (TOC_PATH to nav(toc))
        return fixture(temp.newFile(), packageXml(navItem + items, spine), resources)
    }

    private fun EpubSelectionState.characters() = (total as EpubTotal.Measured).value.utf16Length
}
