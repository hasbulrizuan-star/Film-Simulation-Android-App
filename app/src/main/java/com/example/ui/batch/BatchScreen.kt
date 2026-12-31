package com.example.ui.batch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.WbAuto
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.BatchFilterMode
import com.example.data.BatchQueueHelper
import com.example.data.BatchSortMode
import com.example.data.CullFlag
import com.example.data.SavedRecipeEntity
import com.example.export.BatchExportProgress
import com.example.ui.EditorUiState
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.DarkroomCanvas
import com.example.ui.theme.FilmTeal
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.SignalGreen
import com.example.ui.theme.SignalRed
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated
import kotlin.math.abs

@Composable
fun BatchScreen(
    state: EditorUiState,
    recipes: List<SavedRecipeEntity>,
    exportProgress: BatchExportProgress,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onSelectPicks: () -> Unit,
    onClearSelection: () -> Unit,
    onOpenInEditor: (String) -> Unit,
    onAutoAll: (Boolean) -> Unit,
    onAutoWbAll: (Boolean) -> Unit,
    onOpenCopyModal: () -> Unit,
    onPaste: () -> Unit,
    onSyncActive: () -> Unit,
    onResetSelected: () -> Unit,
    onRemoveSelected: () -> Unit,
    onRemoveRejected: () -> Unit,
    onCycleCullFlag: (String) -> Unit,
    onSetStarRating: (String, Int) -> Unit,
    onOpenExportModal: () -> Unit,
    onCancelExport: () -> Unit,
    onSaveRecipe: () -> Unit,
    onApplyRecipe: (SavedRecipeEntity) -> Unit,
    onDeleteRecipe: (String) -> Unit,
    onBrowseFiles: () -> Unit,
    onPickPhotos: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var filterMode by remember { mutableStateOf(BatchFilterMode.ALL) }
    var sortMode by remember { mutableStateOf(BatchSortMode.RECENT) }
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var showClearRejectsConfirm by remember { mutableStateOf(false) }

    val selCount = state.selectedBatchIds.size
    val totalCount = state.photos.size
    val pickCount = remember(state.photos) { state.photos.count { it.cullFlag == CullFlag.PICK } }
    val rejectCount = remember(state.photos) { state.photos.count { it.cullFlag == CullFlag.REJECT } }
    val visiblePhotos = remember(state.photos, state.selectedBatchIds, filterMode, sortMode) {
        BatchQueueHelper.filterAndSort(state.photos, state.selectedBatchIds, filterMode, sortMode)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(DarkroomCanvas),
    ) {
        // Pinned Batch Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZincSurface)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Batch Darkroom", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        when {
                            selCount > 0 -> "$selCount of $totalCount selected"
                            totalCount > 0 && (pickCount > 0 || rejectCount > 0) ->
                                "$totalCount photos • $pickCount pick • $rejectCount rej"
                            else -> "$totalCount photos loaded"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = onBrowseFiles,
                        modifier = Modifier.testTag("batch_browse_files_button"),
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Add Files from Explorer", tint = AmberPrimary)
                    }
                    OutlinedButton(
                        onClick = if (selCount == totalCount && totalCount > 0) onClearSelection else onSelectAll,
                        enabled = totalCount > 0,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text(if (selCount == totalCount && totalCount > 0) "Clear" else "All", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = onOpenExportModal,
                        enabled = totalCount > 0,
                        colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.height(48.dp).testTag("batch_export_modal_button"),
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (selCount > 0) "Export ($selCount)" else "Export", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Primary one-tap Auto all (N) & Auto WB all (N)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onAutoAll(selCount > 0) },
                    enabled = !state.isBatchBusy && totalCount > 0,
                    colors = ButtonDefaults.buttonColors(containerColor = AmberContainer, contentColor = AmberOnContainer),
                    modifier = Modifier.weight(1f).height(48.dp).testTag("batch_auto_all_button"),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (selCount > 0) "Auto ($selCount)" else "Auto all ($totalCount)",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                OutlinedButton(
                    onClick = { onAutoWbAll(selCount > 0) },
                    enabled = !state.isBatchBusy && totalCount > 0,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("batch_auto_wb_all_button"),
                ) {
                    Icon(Icons.Default.WbAuto, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (selCount > 0) "Auto WB ($selCount)" else "Auto WB all ($totalCount)",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }

            // Copy / Paste / Sync / Save Look strip
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    OutlinedButton(
                        onClick = onOpenCopyModal,
                        enabled = totalCount > 0,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(48.dp).testTag("batch_copy_settings_button"),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy…", style = MaterialTheme.typography.labelSmall)
                    }
                }
                item {
                    OutlinedButton(
                        onClick = onPaste,
                        enabled = totalCount > 0 && state.copiedParams != null,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(48.dp).testTag("batch_paste_settings_button"),
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Paste", style = MaterialTheme.typography.labelSmall)
                    }
                }
                item {
                    OutlinedButton(
                        onClick = onSyncActive,
                        enabled = selCount > 0 && state.activePhoto != null,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(48.dp).testTag("batch_sync_active_button"),
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sync", style = MaterialTheme.typography.labelSmall)
                    }
                }
                item {
                    OutlinedButton(
                        onClick = onSaveRecipe,
                        enabled = state.activePhoto != null,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(48.dp).testTag("batch_save_recipe_button"),
                    ) {
                        Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save Look", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // Bulk contextual selection / culling actions
            if (selCount > 0 || rejectCount > 0 || pickCount > 0) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (pickCount > 0) {
                        item {
                            FilterChip(
                                selected = false,
                                onClick = onSelectPicks,
                                label = { Text("Select Picks ($pickCount)", style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(labelColor = SignalGreen),
                            )
                        }
                    }
                    if (selCount > 0) {
                        item {
                            FilterChip(
                                selected = false,
                                onClick = onResetSelected,
                                leadingIcon = { Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Reset ($selCount)", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                        item {
                            FilterChip(
                                selected = false,
                                onClick = { showRemoveConfirm = true },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Remove ($selCount)", style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(labelColor = SignalRed),
                            )
                        }
                    }
                    if (rejectCount > 0) {
                        item {
                            FilterChip(
                                selected = false,
                                onClick = { showClearRejectsConfirm = true },
                                leadingIcon = { Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text("Clear Rejects ($rejectCount)", style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(labelColor = SignalRed),
                            )
                        }
                    }
                }
            }

            // Live Batch Auto Edit / WB progress indicator
            if (state.isBatchBusy && state.batchBusyLabel != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = state.batchBusyLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    LinearProgressIndicator(
                        color = AmberPrimary,
                        trackColor = ZincBorder,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Live Background Export progress indicator
            if (exportProgress.active) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(exportProgress.statusMessage, style = MaterialTheme.typography.labelSmall, color = AmberPrimary)
                        Text(
                            "Cancel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable(onClick = onCancelExport)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (exportProgress.percent / 100f).coerceIn(0f, 1f) },
                        color = AmberPrimary,
                        trackColor = ZincBorder,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Filter & Sort Bar (when photos are loaded)
        if (totalCount > 0) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZincSurface)
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .testTag("batch_filter_row"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(BatchFilterMode.entries) { mode ->
                    val count = BatchQueueHelper.countByFilter(state.photos, state.selectedBatchIds, mode)
                    FilterChip(
                        selected = filterMode == mode,
                        onClick = { filterMode = mode },
                        label = { Text("${mode.label} ($count)", style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AmberContainer,
                            selectedLabelColor = AmberPrimary,
                        ),
                        modifier = Modifier.testTag("batch_filter_${mode.name.lowercase()}"),
                    )
                }
                item {
                    FilterChip(
                        selected = sortMode != BatchSortMode.RECENT,
                        onClick = {
                            val entries = BatchSortMode.entries
                            sortMode = entries[(entries.indexOf(sortMode) + 1) % entries.size]
                        },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Sort: ${sortMode.label}", style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("batch_sort_chip"),
                    )
                }
            }
        }

        // Saved Recipes from Room (applies to selected photos, or active if none selected)
        if (recipes.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZincSurface)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(recipes, key = { it.id }) { recipe ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(ZincSurfaceElevated)
                            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp))
                            .clickable { onApplyRecipe(recipe) }
                            .padding(start = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                            Text(recipe.name, style = MaterialTheme.typography.labelLarge)
                            Text(
                                text = if (selCount > 0) "${recipe.filmSimName} • → $selCount" else recipe.filmSimName,
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberPrimary,
                            )
                        }
                        IconButton(onClick = { onDeleteRecipe(recipe.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete Recipe", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        // Multi-Select Batch Photo Grid or Empty State
        if (state.photos.isEmpty()) {
            @OptIn(ExperimentalLayoutApi::class)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = AmberPrimary,
                        modifier = Modifier.size(38.dp),
                    )
                    Text(
                        text = "No photos in batch queue",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onBrowseFiles,
                            colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                            modifier = Modifier.height(48.dp).testTag("batch_empty_browse_button"),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browse Files")
                        }
                        OutlinedButton(
                            onClick = onPickPhotos,
                            modifier = Modifier.height(48.dp).testTag("batch_empty_pick_button"),
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Photo Picker")
                        }
                    }
                }
            }
        } else if (visiblePhotos.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No photos match \"${filterMode.label}\"", style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(
                        onClick = { filterMode = BatchFilterMode.ALL },
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text("Show All Photos")
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(158.dp),
                modifier = Modifier.fillMaxSize().padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visiblePhotos, key = { it.id }) { photo ->
                    val isSelected = photo.id in state.selectedBatchIds
                    val isRejected = photo.cullFlag == CullFlag.REJECT
                    val isPicked = photo.cullFlag == CullFlag.PICK
                    val borderColor = when {
                        isSelected -> AmberPrimary
                        isPicked -> SignalGreen
                        isRejected -> SignalRed.copy(alpha = 0.7f)
                        else -> ZincBorder
                    }
                    val previewPainter = if (LocalInspectionMode.current && photo.drawableResId != null) {
                        painterResource(photo.drawableResId)
                    } else null
                    val evStr = if (abs(photo.editParams.exposure) > 0.05f) {
                        " • ${if (photo.editParams.exposure > 0f) "+" else ""}${"%.1f".format(photo.editParams.exposure)}EV"
                    } else ""

                    Box(
                        modifier = Modifier
                            .alpha(if (isRejected) 0.52f else 1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ZincSurface)
                            .border(
                                width = if (isSelected || isPicked) 2.5.dp else 1.dp,
                                color = borderColor,
                                shape = RoundedCornerShape(10.dp),
                            )
                            .clickable { onToggleSelect(photo.id) }
                            .testTag("batch_card_${photo.id}"),
                    ) {
                        Column {
                            Box(modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3f)) {
                                AsyncImage(
                                    model = photo.drawableResId ?: photo.sourceUri,
                                    contentDescription = photo.displayName,
                                    placeholder = previewPainter,
                                    error = previewPainter,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Text(
                                    text = photo.statusBadge,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when (photo.statusBadge) {
                                        "AUTO", "RECIPE", "SYNCED" -> SignalGreen
                                        else -> AmberPrimary
                                    },
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(6.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xCC09090B))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                                if (isSelected) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = AmberPrimary,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp)
                                            .size(22.dp),
                                    )
                                }
                                // Quick inline cull indicator (bottom-start)
                                if (isPicked || isRejected) {
                                    Text(
                                        text = if (isPicked) "PICK" else "REJECT",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (isPicked) SignalGreen.copy(alpha = 0.9f) else SignalRed.copy(alpha = 0.9f))
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                                Text(
                                    photo.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${photo.editParams.filmSim.shortName}$evStr",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FilmTeal,
                                    maxLines = 1,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { onCycleCullFlag(photo.id) }) {
                                            Icon(
                                                imageVector = if (isRejected) Icons.Default.Close else Icons.Default.Flag,
                                                contentDescription = "Cycle Pick or Reject flag",
                                                tint = when {
                                                    isPicked -> SignalGreen
                                                    isRejected -> SignalRed
                                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(onClick = {
                                            val next = if (photo.starRating >= 5) 0 else photo.starRating + 1
                                            onSetStarRating(photo.id, next)
                                        }) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    imageVector = Icons.Default.Star,
                                                    contentDescription = "Cycle Star Rating",
                                                    tint = if (photo.starRating > 0) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                                if (photo.starRating > 0) {
                                                    Text(
                                                        "${photo.starRating}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = AmberPrimary,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Text(
                                        text = "Edit",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AmberPrimary,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(AmberContainer)
                                            .clickable { onOpenInEditor(photo.id) }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRemoveConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirm = false },
            containerColor = ZincSurface,
            title = { Text("Remove $selCount selected photo(s)?") },
            text = {
                Text(
                    "Removes these items from the FilmSim Pocket queue. Original files on your device are not deleted.",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            dismissButton = {
                TextButton(onClick = { showRemoveConfirm = false }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRemoveConfirm = false
                        onRemoveSelected()
                    },
                ) { Text("Remove") }
            },
        )
    }

    if (showClearRejectsConfirm) {
        AlertDialog(
            onDismissRequest = { showClearRejectsConfirm = false },
            containerColor = ZincSurface,
            title = { Text("Clear $rejectCount rejected photo(s)?") },
            text = {
                Text(
                    "Removes all photos flagged as Reject from the queue. Original files on your device remain intact.",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            dismissButton = {
                TextButton(onClick = { showClearRejectsConfirm = false }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearRejectsConfirm = false
                        onRemoveRejected()
                    },
                ) { Text("Clear Rejects") }
            },
        )
    }
}
