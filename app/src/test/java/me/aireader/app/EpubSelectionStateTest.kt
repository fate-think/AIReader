package me.aireader.app

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import java.util.UUID
import kotlinx.coroutines.runBlocking
import me.aireader.app.epub.*
import org.junit.Assert.*
import org.junit.Test

class EpubSelectionStateTest {
    @Test fun startsWithOnlyRootsAndNoSelection() {
        val view = directoryView()
        assertEquals(listOf(chapter("parent"), chapter("other")), view.keys())
        assertTrue(view.selected.unitIds.isEmpty())
        assertFalse(view.canConfirm)
        assertFalse(view.onlySelected)
    }

    @Test fun expandsMultipleLevelsWithoutChangingSelectionsOrStatistics() {
        val view = directoryView().select("leaf")
        val expanded = view.copy(expanded = setOf("parent", "group"))
        assertEquals(listOf(chapter("parent"), EpubRowKey.Own("parent"), chapter("first"),
            chapter("group"), chapter("leaf"), chapter("other")), expanded.keys())
        assertEquals(view.selected, expanded.selected)
        val collapsed = expanded.copy(expanded = emptySet())
        assertEquals(view.keys(), collapsed.keys())
        assertEquals(EpubCheck.PARTIAL, collapsed.check("parent"))
    }

    @Test fun parentStateUsesOnlySelectableBodiesIncludingItsOwn() {
        val view = directoryView()
        assertEquals(EpubCheck.OFF, view.check("parent"))
        assertEquals(EpubCheck.PARTIAL, view.select("first", "leaf").check("parent"))
        assertEquals(EpubCheck.ON, view.select("parent", "first", "leaf").check("parent"))
        assertEquals(EpubCheck.PARTIAL, view.select("parent").check("parent"))
        assertEquals(EpubCheck.ON, view.select("leaf").check("group"))
    }

    @Test fun unknownDescendantCannotMakeParentAppearFullySelected() {
        val view = directoryView().select("parent", "first").let { it.copy(own = it.own - "leaf") }
        assertEquals(EpubCheck.PARTIAL, view.check("parent"))
    }

    @Test fun pureGroupHasNoOwnRowAndStableKeysSeparateVirtualRows() {
        val initial = directoryView()
        val view = initial.copy(expanded = initial.index.expandable)
        assertFalse(EpubRowKey.Own("group") in view.keys())
        assertTrue(EpubRowKey.Own("parent") in view.keys())
        val keys = view.keys().map { it.stableKey(view.version) }
        assertEquals(keys.size, keys.toSet().size)
        assertNotEquals(chapter("parent").stableKey(view.version), EpubRowKey.Own("parent").stableKey(view.version))
    }

    @Test fun titleSearchMatchesChineseAndCaseInsensitiveEnglishAndKeepsContext() {
        val view = directoryView().select("other")
        val search = view.copy(query = "正文")
        assertEquals(setOf("leaf"), search.projection().chapterHits)
        assertEquals(listOf(chapter("parent"), chapter("group"), chapter("leaf")), search.keys())
        assertTrue(search.projection().rows().first().contextOnly)
        assertFalse(search.projection().rows().first().selectable)
        assertEquals(view.selected, search.selected)
        assertEquals(view.keys(), search.copy(query = "").keys())
        assertEquals(setOf("first"), view.copy(query = "FiRsT").projection().chapterHits)
        assertTrue(view.copy(query = "no result").keys().isEmpty())
    }

    @Test fun batchSearchScopesUseOnlyMatchedRootsAndRemoveOverlaps() {
        val view = directoryView()
        val roots = view.index.disjointRoots(linkedSetOf("parent", "first", "leaf"))
        assertEquals(listOf("parent"), roots.map { it.node.id })
        assertEquals(listOf("parent", "first", "group", "leaf"), view.index.subtree(roots.single()).map { it.node.id })
        assertEquals(listOf("leaf"), view.index.disjointRoots(view.copy(query = "正文").projection().chapterHits)
            .map { it.node.id })
    }

    @Test fun selectedOnlyLiftsPathsAndIntersectsSearchWithoutTouchingSelection() {
        val initial = directoryView().select("parent", "leaf", "other")
        val filtered = initial.copy(onlySelected = true)
        assertEquals(listOf(chapter("parent"), EpubRowKey.Own("parent"), chapter("group"), chapter("leaf"),
            chapter("other")), filtered.keys())
        val searched = filtered.copy(query = "正文")
        assertEquals(listOf(chapter("parent"), chapter("group"), chapter("leaf")), searched.keys())
        assertEquals(initial.selected, searched.selected)
        assertTrue(searched.projection().rows().first().contextOnly)
        assertEquals(initial.keys(), filtered.copy(onlySelected = false).keys())
        assertTrue(filtered.select().keys().isEmpty())
    }

    @Test fun selectedOnlyIncludesMatchingSelectedSupplements() {
        val initial = directoryView()
        val id = EpubTextUnitId(initial.version, "supplement:1")
        val supplements = EpubSupplements.Found(listOf(EpubSupplementRow(id, "English Appendix")), false)
        val view = initial.copy(onlySelected = true, query = "appendix", supplements = supplements,
            selected = initial.selected.copy(unitIds = setOf(id)))
        assertEquals(listOf(id), view.projection().visibleSupplements.map { it.id })
        assertTrue(view.copy(query = "正文").projection().visibleSupplements.isEmpty())
        assertTrue(view.select().projection().visibleSupplements.isEmpty())
    }

    @Test fun bulkSupplementButtonFollowsPendingDirectionsForShownRows() {
        val initial = directoryView()
        val id = EpubTextUnitId(initial.version, "supplement:1")
        val visible = listOf(EpubSupplementRow(id, "Appendix"))
        val available = initial.copy(supplements = EpubSupplements.Found(visible, true))
        val selected = available.copy(selected = available.selected.copy(unitIds = setOf(id)))
        val choice = EpubChoicePlan(initial.index.entries.size)
        val add = choice.write(initial.index, emptyList(), null, setOf(id), EpubChoiceAction.ADD)
        val remove = choice.write(initial.index, emptyList(), null, setOf(id), EpubChoiceAction.REMOVE)

        assertTrue(available.canSelectShownSupplements(visible))
        assertFalse(selected.canSelectShownSupplements(visible))
        assertTrue(selected.copy(choice = remove).canSelectShownSupplements(visible))
        assertFalse(available.copy(choice = add).canSelectShownSupplements(visible))
        assertFalse(available.canSelectShownSupplements(emptyList()))
        assertFalse(available.copy(onlySelected = true).canSelectShownSupplements(visible))
    }

    @Test fun fallbackRebuildClearsSelectionFilteringExpansionAndStatistics() {
        val initial = directoryView().select("parent")
        val view = initial.copy(expanded = setOf("parent"), query = "First", onlySelected = true,
            statistics = mapOf(chapter("parent") to EpubRowStatistic(ChapterLength.Counted(8))))
        val fresh = view.index.snapshot.copy(version = EpubDirectoryVersion(view.version.sessionId, 1))
        val next = view.withDirectory(EpubDirectoryIndex(fresh), hasGlobalWarning = false)
        assertTrue(next.fallback)
        assertTrue(next.selected.unitIds.isEmpty())
        assertTrue(next.expanded.isEmpty() && next.statistics.isEmpty())
        assertFalse(next.onlySelected)
        assertEquals("", next.query)
        assertNotEquals(chapter("parent").stableKey(view.version), chapter("parent").stableKey(next.version))
        assertSame(view, view.withDirectory(view.index, hasGlobalWarning = false))
    }

    @Test fun largeDirectoryFlattensInOriginalOrderWithoutExpandingFoldersByDefault() {
        val roots = (0 until 100).map { folder ->
            node("group$folder", children = (0 until 99).map { item -> node("$folder/$item") }, group = true)
        }
        val view = directoryView(roots)
        assertEquals(10_000, view.index.entries.size)
        assertEquals(100, view.keys().size)
        val full = view.copy(expanded = view.index.expandable).keys()
        assertEquals(10_000, full.size)
        assertEquals(chapter("0/0"), full[1])
        assertEquals(chapter("99/98"), full.last())
    }

    @Test fun distinguishesUnknownEmptyAndPartialStatistics() {
        val view = directoryView()
        assertEquals(ChapterLength.Unknown, view.projection().rows().first().statistic.length)
        val empty = measured(view.selected, 0, EpubCompleteness.NO_TEXT)
        assertEquals(ChapterLength.Empty, empty.lengthStatistic().length)
        val partial = measured(view.selected, 15, EpubCompleteness.PARTIAL, EpubCapacity.UNKNOWN)
        assertEquals(ChapterLength.Partial(EpubTextLength(15, 15)), partial.lengthStatistic().length)
        assertFalse(partial.permits(view.selected))
    }

    @Test fun confirmsOnlyLatestCompleteNonemptySelectionAndAllowsRequiredSplit() {
        val view = directoryView().select("parent")
        fun EpubSelectionState.measuredState(length: Long, completeness: EpubCompleteness = EpubCompleteness.COMPLETE) =
            copy(total = EpubTotal.Measured(measured(selected, length, completeness)))
        assertTrue(view.measuredState(65_536).canConfirm)
        assertTrue(view.measuredState(65_537).canConfirm)
        assertTrue(view.measuredState(2_000_000).canConfirm)
        assertFalse(view.measuredState(2_000_001).canConfirm)
        assertFalse(view.measuredState(0).canConfirm)
        assertFalse(view.measuredState(12, EpubCompleteness.PARTIAL).canConfirm)
        assertFalse(view.measuredState(12).copy(selecting = true).canConfirm)
        assertFalse(view.measuredState(12).copy(selected = view.select("leaf").selected).canConfirm)
        assertFalse(view.copy(total = EpubTotal.Counting).canConfirm)
        assertFalse(view.copy(total = EpubTotal.Failed).canConfirm)
    }

    @Test fun recommendsSplittingOnlyAfterTheConfiguredThreshold() {
        val selection = directoryView().select("first").selected
        assertNull(measured(selection, 20_000).capacityHint())
        assertEquals(EpubCapacityHint.SUGGEST_SPLIT, measured(selection, 20_001).capacityHint())
        assertEquals(EpubCapacityHint.NEEDS_SPLIT, measured(selection, 65_537).capacityHint())
        assertEquals(EpubCapacityHint.EXCEEDS_TOTAL, measured(selection, 2_000_001).capacityHint())
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test fun sheetRejectsImplicitDismissalAndKeepsVerticalScrollRemainderInside() = runBlocking {
        assertFalse(allowEpubSheetTransition(SheetValue.Hidden))
        assertTrue(allowEpubSheetTransition(SheetValue.Expanded))

        for (direction in listOf(-1f, 1f)) {
            val drag = Offset(12f, 100f * direction)
            val listConsumed = Offset(0f, 30f * direction)
            val remaining = drag - listConsumed
            assertEquals(Offset.Zero, EpubSheetScrollBoundary.onPreScroll(drag, NestedScrollSource.UserInput))
            assertEquals(Offset(0f, remaining.y),
                EpubSheetScrollBoundary.onPostScroll(listConsumed, remaining, NestedScrollSource.UserInput))
            assertEquals(Offset(0f, drag.y),
                EpubSheetScrollBoundary.onPostScroll(Offset.Zero, drag, NestedScrollSource.SideEffect))

            val velocity = Velocity(120f, 240f * direction)
            assertEquals(Velocity.Zero, EpubSheetScrollBoundary.onPreFling(velocity))
            assertEquals(Velocity(0f, velocity.y), EpubSheetScrollBoundary.onPostFling(Velocity.Zero, velocity))
        }
        assertEquals(Offset.Zero, EpubSheetScrollBoundary.onPostScroll(
            Offset.Zero, Offset(12f, 0f), NestedScrollSource.UserInput))
        assertEquals(Velocity.Zero, EpubSheetScrollBoundary.onPostFling(Velocity.Zero, Velocity(120f, 0f)))
    }

    @Test fun detectsEpubHintsWithoutRedirectingKnownTextExtensions() {
        assertTrue(EpubImportSource.matches("BOOK.EPUB", "application/octet-stream"))
        assertTrue(EpubImportSource.matches(null, "Application/EPUB+ZIP; charset=utf-8"))
        assertFalse(EpubImportSource.matches("notes.md", "application/epub+zip"))
        assertFalse(EpubImportSource.matches("data.zip", "application/octet-stream"))
    }

    private fun EpubSelectionState.keys() = projection().rows().map { it.key }
    private fun EpubSelectionState.check(id: String) = projection().check(index.entries[index.positions.getValue(id)])
}

internal fun node(id: String, title: String = id, children: List<EpubChapterNode> = emptyList(),
                  group: Boolean = false): EpubChapterNode =
    EpubChapterNode(id, title, if (group) null else ChapterTarget("book.xhtml", id), children,
        if (group) ChapterStatus.GROUP else ChapterStatus.UNRESOLVED)

internal fun chapter(id: String) = EpubRowKey.Chapter(id)

internal fun directoryView(roots: List<EpubChapterNode> = listOf(
    node("parent", "Parent", listOf(node("first", "First Chapter"),
        node("group", "Group", listOf(node("leaf", "中文正文")), group = true))), node("other", "Other")
)): EpubSelectionState {
    val snapshot = EpubDirectorySnapshot(EpubDirectoryVersion(UUID.randomUUID(), 0),
        EpubDirectory.NAV, roots, true, emptyList())
    val index = EpubDirectoryIndex(snapshot)
    return EpubSelectionState(index, EpubMetadata("书", emptyList(), "3.0", null, "book.epub"), false, false,
        own = index.entries.filter { it.node.initialStatus != ChapterStatus.GROUP }.associate {
            it.node.id to EpubOwnBody(EpubTextUnitId(snapshot.version, it.node.id),
                EpubRowStatistic(ChapterLength.Counted(8), ChapterStatus.AVAILABLE))
        })
}

internal fun EpubSelectionState.select(vararg ids: String) = copy(selected =
    EpubUnitSelection(version, ids.mapTo(linkedSetOf()) { EpubTextUnitId(version, it) }))

internal fun measured(
    request: EpubUnitSelection,
    length: Long,
    completeness: EpubCompleteness = EpubCompleteness.COMPLETE,
    capacity: EpubCapacity = when {
        length > DocumentCapacity.MAX_TEXT_LENGTH -> EpubCapacity.EXCEEDS_TOTAL
        completeness != EpubCompleteness.COMPLETE -> EpubCapacity.UNKNOWN
        length > DocumentCapacity.MAX_EDITOR_LENGTH -> EpubCapacity.NEEDS_SPLIT
        else -> EpubCapacity.FITS_EDITOR
    }
) = EpubSelection(emptySet(), emptyList(), EpubTextLength(length, length),
    when (completeness) {
        EpubCompleteness.NO_TEXT -> EpubSelectionStatus.NO_TEXT
        EpubCompleteness.PARTIAL -> EpubSelectionStatus.PARTIAL
        EpubCompleteness.COMPLETE -> if (capacity == EpubCapacity.EXCEEDS_TOTAL) EpubSelectionStatus.TOO_LARGE
            else EpubSelectionStatus.COMPLETE
        else -> EpubSelectionStatus.UNAVAILABLE
    },
    emptyMap(), emptyList(), completeness, capacity, emptyList(), request.version, false, request)
