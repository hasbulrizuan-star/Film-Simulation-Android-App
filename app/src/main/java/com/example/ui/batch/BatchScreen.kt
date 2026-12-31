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
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.WbAuto
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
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
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated

@Composable
fun BatchScreen(
    state: EditorUiState,
    recipes: List<SavedRecipeEntity>,
    exportProgress: BatchExportProgress,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onOpenInEditor: (String) -> Unit,
    onAutoAll: (Boolean) -> Unit,
    onAutoWbAll: (Boolean) -> Unit,
    onOpenCopyModal: () -> Unit,
    onPaste: () -> Unit,
    onOpenExportModal: () -> Unit,
    onCancelExport: () -> Unit,
    onSaveRecipe: () -> Unit,
    onApplyRecipe: (SavedRecipeEntity) -> Unit,
    onDeleteRecipe: (String) -> Unit,
    onBrowseFiles: () -> Unit,
    onPickPhotos: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selCount = state.selectedBatchIds.size
    val totalCount = state.photos.size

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
                Column {
                    Text("Batch Darkroom", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        if (selCount > 0) "$selCount of $totalCount selected" else "$totalCount photos loaded",
                        style = MaterialTheme.typography.labelSmall,
                        color = AmberPrimary,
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
                        Text("Export", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Pinned one-tap Auto all (N) & Auto WB all (N) (or bulk selection actions)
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

            // Copy / Paste / Save Recipe strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenCopyModal,
                    enabled = totalCount > 0,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("batch_copy_settings_button"),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy…", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = onPaste,
                    enabled = totalCount > 0 && state.copiedParams != null,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("batch_paste_settings_button"),
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Paste", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = onSaveRecipe,
                    enabled = state.activePhoto != null,
                    modifier = Modifier.weight(1f).height(48.dp).testTag("batch_save_recipe_button"),
                ) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save Look", style = MaterialTheme.typography.labelSmall)
                }
            }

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

        // Saved Recipes from Room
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
                            Text(recipe.filmSimName, style = MaterialTheme.typography.labelSmall, color = AmberPrimary)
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
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(156.dp),
                modifier = Modifier.fillMaxSize().padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            items(state.photos, key = { it.id }) { photo ->
                val isSelected = photo.id in state.selectedBatchIds
                val previewPainter = if (LocalInspectionMode.current && photo.drawableResId != null) {
                    painterResource(photo.drawableResId)
                } else null
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(ZincSurface)
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) AmberPrimary else ZincBorder,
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
                                color = if (photo.statusBadge == "AUTO") SignalGreen else AmberPrimary,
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
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    photo.displayName,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${photo.editParams.filmSim.shortName} • ISO ${photo.iso}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = FilmTeal,
                                )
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
