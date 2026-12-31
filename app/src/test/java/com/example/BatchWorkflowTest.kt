package com.example

import com.example.data.BatchFilterMode
import com.example.data.BatchQueueHelper
import com.example.data.BatchSortMode
import com.example.data.CullFlag
import com.example.data.EditParams
import com.example.data.FilmSimProfile
import com.example.data.PhotoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchWorkflowTest {

    private fun sampleQueue(): List<PhotoItem> = listOf(
        PhotoItem(
            id = "p1",
            displayName = "DSC0003.ARW",
            isRaw = true,
            rawFormat = "ARW",
            iso = 1600,
            cullFlag = CullFlag.PICK,
            starRating = 5,
            editParams = EditParams(filmSim = FilmSimProfile.PORTRA_400),
        ),
        PhotoItem(
            id = "p2",
            displayName = "DSC0001.JPG",
            isRaw = false,
            rawFormat = "JPG",
            iso = 100,
            cullFlag = CullFlag.REJECT,
            starRating = 0,
            editParams = EditParams(),
        ),
        PhotoItem(
            id = "p3",
            displayName = "DSC0002.DNG",
            isRaw = true,
            rawFormat = "DNG",
            iso = 3200,
            cullFlag = CullFlag.PICK,
            starRating = 3,
            editParams = EditParams(exposure = 0.5f),
        ),
        PhotoItem(
            id = "p4",
            displayName = "DSC0004.JPG",
            isRaw = false,
            rawFormat = "JPG",
            iso = 400,
            cullFlag = CullFlag.UNFLAGGED,
            starRating = 4,
            editParams = EditParams(),
        ),
    )

    @Test
    fun `isEdited accurately detects modified photos versus untouched originals`() {
        val photos = sampleQueue()
        assertTrue(BatchQueueHelper.isEdited(photos[0])) // film sim
        assertFalse(BatchQueueHelper.isEdited(photos[1])) // untouched
        assertTrue(BatchQueueHelper.isEdited(photos[2])) // exposure
        assertFalse(BatchQueueHelper.isEdited(photos[3])) // untouched

        val withUndoOnly = photos[1].copy(undoStack = listOf(EditParams()))
        assertTrue(BatchQueueHelper.isEdited(withUndoOnly))
    }

    @Test
    fun `filter modes and filter counts match culling flags raw format edits and selection`() {
        val photos = sampleQueue()
        val selected = setOf("p2", "p3")

        assertEquals(4, BatchQueueHelper.countByFilter(photos, selected, BatchFilterMode.ALL))
        assertEquals(2, BatchQueueHelper.countByFilter(photos, selected, BatchFilterMode.PICKS))
        assertEquals(1, BatchQueueHelper.countByFilter(photos, selected, BatchFilterMode.REJECTED))
        assertEquals(2, BatchQueueHelper.countByFilter(photos, selected, BatchFilterMode.RAW_ONLY))
        assertEquals(2, BatchQueueHelper.countByFilter(photos, selected, BatchFilterMode.EDITED))
        assertEquals(2, BatchQueueHelper.countByFilter(photos, selected, BatchFilterMode.SELECTED))

        assertEquals(
            listOf("p1", "p3"),
            BatchQueueHelper.filterAndSort(photos, selected, BatchFilterMode.PICKS, BatchSortMode.RECENT).map { it.id },
        )
        assertEquals(
            listOf("p2"),
            BatchQueueHelper.filterAndSort(photos, selected, BatchFilterMode.REJECTED, BatchSortMode.RECENT).map { it.id },
        )
        assertEquals(
            listOf("p1", "p3"),
            BatchQueueHelper.filterAndSort(photos, selected, BatchFilterMode.RAW_ONLY, BatchSortMode.RECENT).map { it.id },
        )
        assertEquals(
            listOf("p1", "p3"),
            BatchQueueHelper.filterAndSort(photos, selected, BatchFilterMode.EDITED, BatchSortMode.RECENT).map { it.id },
        )
        assertEquals(
            listOf("p2", "p3"),
            BatchQueueHelper.filterAndSort(photos, selected, BatchFilterMode.SELECTED, BatchSortMode.RECENT).map { it.id },
        )
    }

    @Test
    fun `sort modes order photos consistently by order name rating and iso`() {
        val photos = sampleQueue()

        assertEquals(
            listOf("p1", "p2", "p3", "p4"),
            BatchQueueHelper.filterAndSort(photos, emptySet(), BatchFilterMode.ALL, BatchSortMode.RECENT).map { it.id },
        )
        assertEquals(
            listOf("p2", "p3", "p1", "p4"),
            BatchQueueHelper.filterAndSort(photos, emptySet(), BatchFilterMode.ALL, BatchSortMode.NAME).map { it.id },
        )
        assertEquals(
            listOf("p1", "p4", "p3", "p2"),
            BatchQueueHelper.filterAndSort(photos, emptySet(), BatchFilterMode.ALL, BatchSortMode.RATING).map { it.id },
        )
        assertEquals(
            listOf("p3", "p1", "p4", "p2"),
            BatchQueueHelper.filterAndSort(photos, emptySet(), BatchFilterMode.ALL, BatchSortMode.ISO).map { it.id },
        )
    }
}
