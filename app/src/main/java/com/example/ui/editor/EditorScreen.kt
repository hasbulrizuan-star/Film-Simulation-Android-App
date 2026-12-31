package com.example.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.WbAuto
import java.util.Locale
import kotlin.math.abs
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.EditParams
import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.editor.metadata.ExifReader
import com.example.editor.metadata.PhotoExifInfo
import com.example.ui.EditorTab
import com.example.ui.EditorUiState
import com.example.ui.components.LiveRgbHistogram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.ZincBorder
import com.example.ui.theme.ZincSurface
import com.example.ui.theme.ZincSurfaceElevated

@Composable
fun EditorScreen(
    state: EditorUiState,
    onSelectPhoto: (String) -> Unit,
    onSelectTab: (EditorTab) -> Unit,
    onUpdateParams: (Boolean, (EditParams) -> EditParams) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onJumpToUndoStep: (Int) -> Unit = {},
    onReset: () -> Unit,
    onAutoEdit: () -> Unit,
    onAutoWb: () -> Unit,
    onOpenCopyModal: () -> Unit,
    onPaste: () -> Unit,
    onOpenExportModal: () -> Unit,
    onPickPhoto: () -> Unit,
    onBrowseFiles: () -> Unit,
    onRemovePhoto: () -> Unit,
    onPickLut: () -> Unit,
    onShowBefore: (Boolean) -> Unit,
    onAddMask: (MaskType) -> Unit,
    onSelectMask: (String?) -> Unit,
    onToggleMaskOverlay: () -> Unit,
    onUpdateMask: (String, (LocalMask) -> LocalMask) -> Unit,
    onDeleteMask: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = state.activePhoto
    val context = LocalContext.current
    var showRemoveConfirm by remember { mutableStateOf(false) }
    var splitCompareEnabled by remember { mutableStateOf(false) }
    var showClippingOverlay by remember { mutableStateOf(false) }
    var isCanvasExpanded by remember { mutableStateOf(false) }
    var showExifDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var exifInfo by remember(active?.id) { mutableStateOf<PhotoExifInfo?>(null) }

    BackHandler(enabled = isCanvasExpanded) {
        isCanvasExpanded = false
    }

    LaunchedEffect(showExifDialog, active?.id) {
        if (showExifDialog && active != null) {
            exifInfo = withContext(Dispatchers.IO) {
                ExifReader.read(
                    context = context,
                    uriString = active.sourceUri,
                    displayName = active.displayName,
                    formatLabel = active.rawFormat,
                    fallbackWidth = state.originalBitmap?.width ?: 0,
                    fallbackHeight = state.originalBitmap?.height ?: 0,
                    fallbackIso = active.iso,
                    fallbackShutter = active.shutterSpeed,
                )
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBlack),
    ) {
        // Top Darkroom Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZincSurface)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
                Text(
                    text = active?.displayName ?: "FilmSim Pocket",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        if (active != null) {
                            append(active.rawFormat)
                            if (active.isSmartPreviewActive && active.smartPreviewWidth > 0 && active.widthPx > 0) {
                                append(" • Smart ${active.smartPreviewWidth}×${active.smartPreviewHeight} → Full ${active.widthPx}×${active.heightPx}")
                            } else if (active.widthPx > 0) {
                                append(" • Full ${active.widthPx}×${active.heightPx}")
                            } else {
                                append(" • ISO ${active.iso} • ${active.shutterSpeed}")
                            }
                            if (state.renderTimeMs > 0) append(" • ${state.renderTimeMs}ms")
                        } else {
                            append("No photo loaded")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onBrowseFiles,
                modifier = Modifier.testTag("editor_browse_files_button"),
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Add Files from Explorer", tint = AmberPrimary)
            }
            IconButton(
                onClick = onPickPhoto,
                modifier = Modifier.testTag("editor_import_photo_button"),
            ) {
                Icon(Icons.Default.AddPhotoAlternate, contentDescription = "Import Photo", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(
                onClick = { showRemoveConfirm = true },
                enabled = active != null,
                modifier = Modifier.testTag("editor_remove_photo_button"),
            ) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "Remove Photo",
                    tint = if (active != null) MaterialTheme.colorScheme.onSurfaceVariant else ZincBorder,
                )
            }
            IconButton(
                onClick = onUndo,
                enabled = (active?.undoStack?.isNotEmpty() == true),
                modifier = Modifier.testTag("editor_undo_button"),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Undo,
                    contentDescription = "Undo",
                    tint = if (active?.undoStack?.isNotEmpty() == true) MaterialTheme.colorScheme.onSurface else ZincBorder,
                )
            }
            IconButton(
                onClick = onRedo,
                enabled = (active?.redoStack?.isNotEmpty() == true),
                modifier = Modifier.testTag("editor_redo_button"),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Redo,
                    contentDescription = "Redo",
                    tint = if (active?.redoStack?.isNotEmpty() == true) MaterialTheme.colorScheme.onSurface else ZincBorder,
                )
            }
            IconButton(
                onClick = onOpenExportModal,
                enabled = active != null,
                modifier = Modifier.testTag("editor_export_button"),
            ) {
                Icon(
                    Icons.Default.FileDownload,
                    contentDescription = "Export Photo",
                    tint = if (active != null) AmberPrimary else ZincBorder,
                )
            }
        }

        // Main Linear-Light Preview Canvas (pinch-to-zoom, pan, double-tap zoom, press & hold Before/After, split wipe, crop grid, clipping warnings)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1.0f)
                .background(ObsidianBlack),
            contentAlignment = Alignment.Center,
        ) {
            if (active == null) {
                @OptIn(ExperimentalLayoutApi::class)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Icon(
                        Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = AmberPrimary,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = "Open a photo or RAW file to start editing",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "JPEG, PNG, WebP, DNG, ARW, CR2, CR3, NEF, RAF, RW2, ORF, PEF",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onBrowseFiles,
                            colors = ButtonDefaults.buttonColors(containerColor = AmberPrimary, contentColor = ObsidianBlack),
                            modifier = Modifier.height(48.dp).testTag("empty_browse_files_button"),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Browse Files")
                        }
                        OutlinedButton(
                            onClick = onPickPhoto,
                            modifier = Modifier.height(48.dp).testTag("empty_pick_photo_button"),
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Photo Picker")
                        }
                    }
                }
            } else {
                InteractiveEditorCanvas(
                    originalBitmap = state.originalBitmap,
                    renderedBitmap = state.renderedBitmap,
                    contentDescription = active.displayName,
                    showBeforeHold = state.showBefore,
                    splitCompareEnabled = splitCompareEnabled,
                    showCropGrid = state.activeTab == EditorTab.CROP && !isCanvasExpanded,
                    showClippingOverlay = showClippingOverlay,
                    photoKey = active.id,
                    onShowBeforeHold = onShowBefore,
                )

                // Live Interactive RGB + Luma Histogram (tap to toggle red/blue clipping overlay)
                LiveRgbHistogram(
                    data = state.histogram,
                    clippingOverlayActive = showClippingOverlay,
                    onToggleClipping = { showClippingOverlay = !showClippingOverlay },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .width(112.dp)
                        .height(54.dp),
                )

                // Top-left compact badge + floating pro inspection controls (Compare, EXIF, Fullscreen)
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (state.showBefore) AmberPrimary else Color(0xCC09090B))
                            .border(1.dp, if (state.showBefore) AmberPrimary else ZincBorder, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = if (state.showBefore) "BEFORE (RAW)" else active.editParams.filmSim.shortName,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.showBefore) ObsidianBlack else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(
                            onClick = { splitCompareEnabled = !splitCompareEnabled },
                            modifier = Modifier.testTag("editor_split_compare_button"),
                        ) {
                            Icon(
                                Icons.Default.Compare,
                                contentDescription = "Toggle Split Before/After",
                                tint = if (splitCompareEnabled) AmberPrimary else Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        IconButton(
                            onClick = { showExifDialog = true },
                            modifier = Modifier.testTag("editor_exif_info_button"),
                        ) {
                            Icon(
                                Icons.Default.Info,
                                contentDescription = "Photo Info and EXIF",
                                tint = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        IconButton(
                            onClick = { showHistoryDialog = true },
                            enabled = active.undoStack.isNotEmpty(),
                            modifier = Modifier.testTag("editor_history_button"),
                        ) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = "Edit History",
                                tint = if (active.undoStack.isNotEmpty()) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.30f),
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        IconButton(
                            onClick = { isCanvasExpanded = !isCanvasExpanded },
                            modifier = Modifier.testTag("editor_expand_canvas_button"),
                        ) {
                            Icon(
                                if (isCanvasExpanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                                contentDescription = if (isCanvasExpanded) "Show Controls" else "Expand Preview Canvas",
                                tint = if (isCanvasExpanded) AmberPrimary else Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // Auto Edit / Auto WB diagnosis pill
                val diag = active.autoDiagnosis ?: active.autoWbDiagnosis
                if (diag != null && !state.showBefore && !splitCompareEnabled && !showClippingOverlay) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xD9111114))
                            .border(1.dp, AmberPrimary.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = diag,
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberOnContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (!isCanvasExpanded) {
        // Quick Action Row: Auto Edit | Auto WB | Copy | Paste | Reset
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZincSurface)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = onAutoEdit,
                enabled = active != null,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = AmberContainer,
                    contentColor = AmberOnContainer,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(48.dp).weight(1f).testTag("auto_edit_button"),
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Auto", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            FilledTonalButton(
                onClick = onAutoWb,
                enabled = active != null,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = ZincSurfaceElevated,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(48.dp).weight(1f).testTag("auto_wb_button"),
            ) {
                Icon(Icons.Default.WbAuto, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Auto WB", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            IconButton(
                onClick = onOpenCopyModal,
                enabled = active != null,
                modifier = Modifier.testTag("editor_copy_button"),
            ) {
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = "Selective Copy Settings",
                    modifier = Modifier.size(18.dp),
                    tint = if (active != null) MaterialTheme.colorScheme.onSurface else ZincBorder,
                )
            }
            IconButton(
                onClick = onPaste,
                enabled = active != null && state.copiedParams != null,
                modifier = Modifier.testTag("editor_paste_button"),
            ) {
                Icon(
                    Icons.Default.ContentPaste,
                    contentDescription = "Paste Settings",
                    modifier = Modifier.size(18.dp),
                    tint = if (active != null && state.copiedParams != null) AmberPrimary else ZincBorder,
                )
            }
            IconButton(
                onClick = onReset,
                enabled = active != null,
                modifier = Modifier.testTag("editor_reset_button"),
            ) {
                Icon(
                    Icons.Default.RestartAlt,
                    contentDescription = "Reset Edits",
                    modifier = Modifier.size(19.dp),
                    tint = if (active != null) MaterialTheme.colorScheme.onSurface else ZincBorder,
                )
            }
        }

        // Compact Filmstrip Thumbnail Selector (only when photos exist)
        if (state.photos.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZincSurface)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
            items(state.photos, key = { it.id }) { photo ->
                val isSelected = photo.id == state.activePhotoId
                val model: Any? = photo.drawableResId ?: photo.sourceUri
                val previewPainter = if (LocalInspectionMode.current && photo.drawableResId != null) {
                    painterResource(photo.drawableResId)
                } else null
                Box(
                    modifier = Modifier
                        .size(width = 58.dp, height = 48.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) AmberPrimary else ZincBorder,
                            shape = RoundedCornerShape(6.dp),
                        )
                        .clickable { onSelectPhoto(photo.id) }
                        .testTag("filmstrip_${photo.id}"),
                ) {
                    AsyncImage(
                        model = model,
                        contentDescription = photo.displayName,
                        placeholder = previewPainter,
                        error = previewPainter,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (photo.isRaw) {
                        Text(
                            text = "RAW",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberPrimary,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .background(Color(0xB309090B))
                                .padding(horizontal = 3.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
        }

        HorizontalDivider(color = ZincBorder)

        // Editor Tab Strip (Film, Light, Color, PureRAW, Effects, Masks, Optics, Crop)
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(ZincSurface)
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .testTag("editor_tabs_row"),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(EditorTab.entries) { tab ->
                val selected = tab == state.activeTab
                Surface(
                    onClick = { onSelectTab(tab) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selected) AmberContainer else Color.Transparent,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("tab_${tab.name.lowercase()}"),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) AmberPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        } // end if (!isCanvasExpanded)

        // Scrollable Adjustment Drawer (only shown when a photo is loaded and canvas is not expanded)
        if (active != null && !isCanvasExpanded) {
            val params = active.editParams
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(226.dp)
                    .background(ZincSurface)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                when (state.activeTab) {
                    EditorTab.FILM -> FilmSimPanel(params, onUpdateParams, onPickLut)
                    EditorTab.LIGHT -> LightTonePanel(params, onUpdateParams, histogramLuma = state.histogram.luma)
                    EditorTab.COLOR -> ColorAndHslPanel(params, onUpdateParams, onAutoWb, active.autoWbDiagnosis)
                    EditorTab.DETAIL -> PureRawDetailPanel(params, state.usedNativeEngine, onUpdateParams)
                    EditorTab.EFFECTS -> EffectsPanel(params, onUpdateParams)
                    EditorTab.MASKS -> MaskPanel(
                        masks = params.masks,
                        selectedMaskId = state.selectedMaskId,
                        showOverlay = state.showMaskOverlay,
                        onAddMask = onAddMask,
                        onSelectMask = onSelectMask,
                        onToggleOverlay = onToggleMaskOverlay,
                        onUpdateMask = onUpdateMask,
                        onDeleteMask = onDeleteMask,
                    )
                    EditorTab.OPTICS -> OpticsPanel(params, onUpdateParams)
                    EditorTab.CROP -> CropPanel(params, onUpdateParams)
                }
            }
        }
    }

    if (showRemoveConfirm && active != null) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirm = false },
            containerColor = ZincSurface,
            title = { Text("Remove photo?") },
            text = {
                Text(
                    "Remove \"${active.displayName}\" from the FilmSim Pocket library? The original file on your device will not be deleted.",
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
                        onRemovePhoto()
                    },
                    modifier = Modifier.testTag("confirm_remove_photo_button"),
                ) {
                    Text("Remove")
                }
            },
        )
    }

    if (showExifDialog && active != null) {
        val info = exifInfo ?: PhotoExifInfo(
            displayName = active.displayName,
            formatLabel = active.rawFormat,
            dimensionsLabel = state.originalBitmap?.let { "${it.width} × ${it.height} px" } ?: "—",
            isoLabel = if (active.iso > 0) "ISO ${active.iso}" else "—",
            shutterLabel = active.shutterSpeed.ifBlank { "—" },
        )
        PhotoExifDialog(
            exif = info,
            activeFilmSim = active.editParams.filmSim.displayName,
            activeMaskCount = active.editParams.masks.size,
            onDismiss = { showExifDialog = false },
        )
    }

    if (showHistoryDialog && active != null) {
        EditHistoryDialog(
            currentParams = active.editParams,
            undoStack = active.undoStack,
            onJumpBack = { stepsBack ->
                showHistoryDialog = false
                onJumpToUndoStep(stepsBack)
            },
            onDismiss = { showHistoryDialog = false },
        )
    }
}

internal fun summarizeEditParams(params: EditParams): String {
    val parts = mutableListOf<String>()
    parts += if (params.filmSim == com.example.data.FilmSimProfile.NATURAL) "Natural" else params.filmSim.shortName
    if (abs(params.exposure) > 0.01f) {
        val sign = if (params.exposure > 0f) "+" else ""
        parts += "${sign}${String.format(Locale.US, "%.2f", params.exposure)} EV"
    }
    val wbParts = mutableListOf<String>()
    if (abs(params.warmth) >= 1f) {
        wbParts += "W${if (params.warmth > 0f) "+" else ""}${params.warmth.toInt()}"
    }
    if (abs(params.tint) >= 1f) {
        wbParts += "T${if (params.tint > 0f) "+" else ""}${params.tint.toInt()}"
    }
    if (wbParts.isNotEmpty()) parts += wbParts.joinToString(" ")
    if (params.masks.isNotEmpty()) {
        parts += "${params.masks.size} mask${if (params.masks.size == 1) "" else "s"}"
    }
    return parts.joinToString(" • ")
}

@Composable
private fun EditHistoryDialog(
    currentParams: EditParams,
    undoStack: List<EditParams>,
    onJumpBack: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZincSurface,
        title = { Text("Edit History") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = AmberContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(
                            text = "Current",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = AmberPrimary,
                        )
                        Text(
                            text = summarizeEditParams(currentParams),
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberOnContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                undoStack.asReversed().forEachIndexed { idx, snapshot ->
                    val stepsBack = idx + 1
                    Surface(
                        onClick = { onJumpBack(stepsBack) },
                        shape = RoundedCornerShape(8.dp),
                        color = ZincSurfaceElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("history_step_$stepsBack"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (stepsBack == 1) "1 step back" else "$stepsBack steps back",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = summarizeEditParams(snapshot),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "Restore",
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
