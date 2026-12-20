package me.aireader.app

import java.io.File
import kotlinx.coroutines.CoroutineScope
import me.aireader.app.epub.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubSelectionIntegrationTest {
    @get:Rule val temp = TemporaryFolder()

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
            controller.toggleRow(chapter(root.id))
            val all = controller.awaitConfirmed()
            assertEquals(14L, all.characters())
            controller.toggleRow(chapter(root.children[1].id))
            val withoutB = controller.awaitConfirmed()
            assertTrue(checkNotNull(initial.own[root.id]?.id) in withoutB.selected.unitIds)
            assertEquals(11L, withoutB.characters())
            assertEquals(EpubCheck.PARTIAL, withoutB.projection().check(withoutB.index.entries.first()))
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
