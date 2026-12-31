package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.FilmSimApp
import com.example.camera.CameraManualSettings
import com.example.catalog.CatalogWorkingBuffer
import com.example.catalog.SmartCatalogManager
import com.example.data.CopyField
import com.example.data.CopySettingsMask
import com.example.data.CullFlag
import com.example.data.EditParams
import com.example.data.EditParamsSerializer
import com.example.data.ExportConfig
import com.example.data.LocalMask
import com.example.data.MaskType
import com.example.data.PhotoItem
import com.example.data.SavedRecipeEntity
import com.example.data.SelectiveCopyPaste
import com.example.editor.auto.AutoEditEngine
import com.example.editor.auto.AutoWbEngine
import com.example.editor.pipeline.FilmSimLibrary
import com.example.editor.pipeline.LinearEditProcessor
import com.example.editor.pipeline.SafeBitmapDecoder
import com.example.export.BatchExportService
import com.example.export.BatchExportWorker
import com.example.sony.DetectedUsbCamera
import com.example.sony.ImportedFolderFile
import com.example.sony.SonyImportJob
import com.example.sony.SonyImportService
import com.example.sony.SonyMtpImporter
import com.example.sony.SonyRemoteMediaItem
import com.example.sony.SonySsdpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

enum class EditorTab(val label: String) {
    FILM("Film"),
    LIGHT("Light"),
    COLOR("Color"),
    DETAIL("PureRAW"),
    EFFECTS("Effects"),
    MASKS("Masks"),
    OPTICS("Optics"),
    CROP("Crop"),
}

data class EditorUiState(
    val photos: List<PhotoItem> = emptyList(),
    val activePhotoId: String = "",
    val selectedBatchIds: Set<String> = emptySet(),
    val activeTab: EditorTab = EditorTab.FILM,
    val renderedBitmap: Bitmap? = null,
    val originalBitmap: Bitmap? = null,
    val histogram: LinearEditProcessor.HistogramData = LinearEditProcessor.HistogramData(),
    val renderTimeMs: Long = 0L,
    val usedNativeEngine: Boolean = false,
    val isRendering: Boolean = false,
    val showBefore: Boolean = false,
    val selectedMaskId: String? = null,
    val showMaskOverlay: Boolean = false,
    val copiedParams: EditParams? = null,
    val statusToast: String? = null,
    val isBatchBusy: Boolean = false,
    val batchBusyLabel: String? = null,
    val cameraSettings: CameraManualSettings = CameraManualSettings(),
    val sonyStatus: String = "Ready — connect to Sony a6400 hotspot or USB",
    val sonySearching: Boolean = false,
    val sonyRemoteItems: List<SonyRemoteMediaItem> = emptyList(),
    val usbCameras: List<DetectedUsbCamera> = emptyList(),
    val safFiles: List<ImportedFolderFile> = emptyList(),
    val customLut: FilmSimLibrary.CubeLut3D? = null,
) {
    val activePhoto: PhotoItem?
        get() = photos.find { it.id == activePhotoId } ?: photos.firstOrNull()
}

class FilmSimViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FilmSimApp
    private val repository = app.repository
    private val settingsStore = app.settingsStore
    private val sonySsdpClient = SonySsdpClient(application)
    private val sonyMtpImporter = SonyMtpImporter(application)

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    val copyMask: StateFlow<CopySettingsMask> = settingsStore.copySettingsMask
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CopySettingsMask())

    val exportConfig: StateFlow<ExportConfig> = settingsStore.exportConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ExportConfig())

    val savedRecipes: StateFlow<List<SavedRecipeEntity>> = repository.recipes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val exportProgress = BatchExportService.progress
    val sonyProgress = SonyImportService.progress

    private val maxCacheKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 8L)
        .coerceIn(32_768L, 131_072L).toInt()
    private val catalogCache = object : LruCache<String, CatalogWorkingBuffer>(maxCacheKb) {
        override fun sizeOf(key: String, value: CatalogWorkingBuffer): Int =
            ((value.linearRgb.size.toLong() * 4L) / 1024L).toInt().coerceAtLeast(1)
    }
    private var activeWorkingBuffer: CatalogWorkingBuffer? = null
    private var renderJob: Job? = null
    private var persistJob: Job? = null

    init {
        refreshUsbCameras()
        // Automatically bring Sony-imported full-res files into the filmstrip
        viewModelScope.launch {
            SonyImportService.importedEvents.collect { evt ->
                importCapturedPhoto(evt.uri, evt.isRaw, evt.displayName, sourceLabel = "Sony Sync")
            }
        }
    }

    fun selectPhoto(photoId: String) {
        _uiState.update {
            it.copy(
                activePhotoId = photoId,
                selectedMaskId = it.photos.find { p -> p.id == photoId }?.editParams?.masks?.firstOrNull()?.id,
                showMaskOverlay = false,
            )
        }
        val photo = _uiState.value.photos.find { it.id == photoId } ?: return
        viewModelScope.launch {
            try {
                val buf = loadCatalogBuffer(photo)
                if (buf != null) {
                    activeWorkingBuffer = buf
                    val beforeBmp = withContext(Dispatchers.Default) {
                        LinearEditProcessor.linearToBitmap(buf.linearRgb, buf.width, buf.height)
                    }
                    _uiState.update { state ->
                        state.copy(
                            originalBitmap = beforeBmp,
                            photos = state.photos.map { p ->
                                if (p.id == photoId) {
                                    p.copy(
                                        widthPx = buf.originalWidth,
                                        heightPx = buf.originalHeight,
                                        smartPreviewWidth = buf.width,
                                        smartPreviewHeight = buf.height,
                                        smartPreviewPath = buf.smartPreviewPath,
                                        isSmartPreviewActive = buf.isSmartPreviewScaled,
                                    )
                                } else p
                            },
                        )
                    }
                    val latestParams = _uiState.value.photos.find { it.id == photoId }?.editParams ?: photo.editParams
                    triggerRender(latestParams, debounceMs = 0L)
                } else {
                    showToast(
                        if (photo.isRaw) {
                            "Full-res RAW decode unavailable for ${photo.displayName} (no preview fallback)"
                        } else {
                            "Unable to decode ${photo.displayName}"
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showToast("Catalog load error: ${t.message ?: "unsupported format"}")
            }
        }
    }

    fun selectTab(tab: EditorTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setShowBefore(show: Boolean) {
        _uiState.update { it.copy(showBefore = show) }
    }

    fun clearToast() {
        _uiState.update { it.copy(statusToast = null) }
    }

    fun showToast(msg: String) {
        _uiState.update { it.copy(statusToast = msg) }
    }

    fun updateActiveParams(
        pushUndo: Boolean = false,
        transform: (EditParams) -> EditParams,
    ) {
        var updatedPhoto: PhotoItem? = null
        _uiState.update { state ->
            val photos = state.photos.map { item ->
                if (item.id == state.activePhotoId) {
                    val newParams = transform(item.editParams)
                    val undo = if (pushUndo) {
                        (item.undoStack + item.editParams.deepCopy()).takeLast(30)
                    } else item.undoStack
                    val redo = if (pushUndo) emptyList() else item.redoStack
                    item.copy(
                        editParams = newParams,
                        undoStack = undo,
                        redoStack = redo,
                        statusBadge = "EDITED",
                    ).also { updatedPhoto = it }
                } else item
            }
            state.copy(photos = photos)
        }
        updatedPhoto?.let { photo ->
            triggerRender(photo.editParams, debounceMs = 38L)
            persistEdit(photo)
        }
    }

    fun undo() {
        var changed: PhotoItem? = null
        _uiState.update { state ->
            val photos = state.photos.map { item ->
                if (item.id == state.activePhotoId && item.undoStack.isNotEmpty()) {
                    val prev = item.undoStack.last()
                    item.copy(
                        editParams = prev,
                        undoStack = item.undoStack.dropLast(1),
                        redoStack = (item.redoStack + item.editParams.deepCopy()).takeLast(30),
                    ).also { changed = it }
                } else item
            }
            state.copy(photos = photos)
        }
        changed?.let {
            triggerRender(it.editParams, debounceMs = 0L)
            showToast("Undo")
        }
    }

    fun redo() {
        var changed: PhotoItem? = null
        _uiState.update { state ->
            val photos = state.photos.map { item ->
                if (item.id == state.activePhotoId && item.redoStack.isNotEmpty()) {
                    val next = item.redoStack.last()
                    item.copy(
                        editParams = next,
                        redoStack = item.redoStack.dropLast(1),
                        undoStack = (item.undoStack + item.editParams.deepCopy()).takeLast(30),
                    ).also { changed = it }
                } else item
            }
            state.copy(photos = photos)
        }
        changed?.let {
            triggerRender(it.editParams, debounceMs = 0L)
            showToast("Redo")
        }
    }

    fun jumpToUndoStep(stepsBack: Int) {
        if (stepsBack <= 0) return
        var changed: PhotoItem? = null
        _uiState.update { state ->
            val photos = state.photos.map { item ->
                if (item.id == state.activePhotoId && stepsBack <= item.undoStack.size) {
                    val targetIndex = item.undoStack.size - stepsBack
                    val targetParams = item.undoStack[targetIndex].deepCopy()
                    val newUndo = item.undoStack.subList(0, targetIndex).toList()
                    // States newer than targetIndex become redoable in LIFO pop order
                    val movedToRedo = (item.undoStack.subList(targetIndex + 1, item.undoStack.size) + item.editParams.deepCopy()).reversed()
                    val newRedo = (item.redoStack + movedToRedo).takeLast(30)
                    item.copy(
                        editParams = targetParams,
                        undoStack = newUndo,
                        redoStack = newRedo,
                    ).also { changed = it }
                } else item
            }
            state.copy(photos = photos)
        }
        changed?.let {
            triggerRender(it.editParams, debounceMs = 0L)
            persistEdit(it)
            showToast("Jumped back $stepsBack step(s)")
        }
    }

    fun resetActiveEdits() {
        updateActiveParams(pushUndo = true) { EditParams() }
        showToast("Reset to linear neutral")
    }

    fun runAutoEditOnActive() {
        val photo = _uiState.value.activePhoto ?: return
        viewModelScope.launch {
            try {
                val buf = loadCatalogBuffer(photo) ?: run {
                    showToast("Catalog buffer still loading — try again")
                    return@launch
                }
                val result = withContext(Dispatchers.Default) {
                    AutoEditEngine.analyzeLinear(buf.linearRgb, buf.width, buf.height)
                }
                updateActiveParams(pushUndo = true) { result.applyTo(it) }
                _uiState.update { state ->
                    state.copy(
                        photos = state.photos.map { p ->
                            if (p.id == photo.id) p.copy(autoDiagnosis = result.diagnosis, statusBadge = "AUTO") else p
                        },
                        statusToast = result.diagnosis,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showToast("Auto Edit failed: ${t.message ?: "error"}")
            }
        }
    }

    fun runAutoWbOnActive() {
        val photo = _uiState.value.activePhoto ?: return
        viewModelScope.launch {
            try {
                val buf = loadCatalogBuffer(photo) ?: run {
                    showToast("Catalog buffer still loading — try again")
                    return@launch
                }
                val result = withContext(Dispatchers.Default) {
                    AutoWbEngine.analyzeLinear(buf.linearRgb, buf.width, buf.height)
                }
                updateActiveParams(pushUndo = true) { result.applyTo(it) }
                _uiState.update { state ->
                    state.copy(
                        photos = state.photos.map { p ->
                            if (p.id == photo.id) p.copy(autoWbDiagnosis = result.diagnosis) else p
                        },
                        statusToast = result.diagnosis,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showToast("Auto WB failed: ${t.message ?: "error"}")
            }
        }
    }

    private fun batchWorkerCount(): Int {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val maxMemMb = Runtime.getRuntime().maxMemory() / (1024L * 1024L)
        val heapCap = when {
            maxMemMb >= 768L -> 4
            maxMemMb >= 512L -> 3
            else -> 2
        }
        return min(cores, heapCap)
    }

    private suspend fun runParallelBatch(
        label: String,
        targets: List<PhotoItem>,
        analyzer: (PhotoItem, CatalogWorkingBuffer) -> Pair<EditParams, String>,
    ): Pair<Map<String, Pair<EditParams, String>>, Int> {
        val results = ConcurrentHashMap<String, Pair<EditParams, String>>()
        val completed = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val semaphore = Semaphore(batchWorkerCount())
        val total = targets.size

        withContext(Dispatchers.Default) {
            coroutineScope {
                targets.map { p ->
                    async {
                        semaphore.withPermit {
                            try {
                                val buf = loadCatalogBuffer(p)
                                if (buf != null) {
                                    results[p.id] = analyzer(p, buf)
                                } else {
                                    failed.incrementAndGet()
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                failed.incrementAndGet()
                            } finally {
                                val done = completed.incrementAndGet()
                                _uiState.update {
                                    it.copy(batchBusyLabel = "$label $done/$total • ${p.displayName}")
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        return results to failed.get()
    }

    fun runBatchAutoAll(onlySelected: Boolean = false) {
        val targets = targetBatchPhotos(onlySelected)
        if (targets.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBatchBusy = true, batchBusyLabel = "Auto Edit 0/${targets.size}…") }
            try {
                val (updatedMap, failedCount) = runParallelBatch("Auto Edit", targets) { p, buf ->
                    val res = AutoEditEngine.analyzeLinear(buf.linearRgb, buf.width, buf.height)
                    res.applyTo(p.editParams) to res.diagnosis
                }
                val toast = if (failedCount > 0) {
                    "Auto Edit applied to ${updatedMap.size} photo(s) ($failedCount skipped)"
                } else {
                    "Auto Edit applied to ${updatedMap.size} photo(s)"
                }
                _uiState.update { state ->
                    state.copy(
                        photos = state.photos.map { p ->
                            val pair = updatedMap[p.id]
                            if (pair != null) p.copy(
                                undoStack = (p.undoStack + p.editParams.deepCopy()).takeLast(30),
                                editParams = pair.first,
                                autoDiagnosis = pair.second,
                                statusBadge = "AUTO",
                            ) else p
                        },
                        statusToast = toast,
                    )
                }
                _uiState.value.activePhoto?.let { triggerRender(it.editParams, debounceMs = 0L) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showToast("Batch Auto failed: ${t.message ?: "error"}")
            } finally {
                _uiState.update { it.copy(isBatchBusy = false, batchBusyLabel = null) }
            }
        }
    }

    fun runBatchAutoWb(onlySelected: Boolean = false) {
        val targets = targetBatchPhotos(onlySelected)
        if (targets.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBatchBusy = true, batchBusyLabel = "Auto WB 0/${targets.size}…") }
            try {
                val (updatedMap, failedCount) = runParallelBatch("Auto WB", targets) { p, buf ->
                    val res = AutoWbEngine.analyzeLinear(buf.linearRgb, buf.width, buf.height)
                    res.applyTo(p.editParams) to res.diagnosis
                }
                val toast = if (failedCount > 0) {
                    "Auto WB balanced ${updatedMap.size} photo(s) ($failedCount skipped)"
                } else {
                    "Auto WB balanced ${updatedMap.size} photo(s)"
                }
                _uiState.update { state ->
                    state.copy(
                        photos = state.photos.map { p ->
                            val pair = updatedMap[p.id]
                            if (pair != null) p.copy(
                                undoStack = (p.undoStack + p.editParams.deepCopy()).takeLast(30),
                                editParams = pair.first,
                                autoWbDiagnosis = pair.second,
                                statusBadge = if (p.statusBadge == "NEW" || p.statusBadge == "READY" || p.statusBadge == "RAW") "WB" else p.statusBadge,
                            ) else p
                        },
                        statusToast = toast,
                    )
                }
                _uiState.value.activePhoto?.let { triggerRender(it.editParams, debounceMs = 0L) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showToast("Batch Auto WB failed: ${t.message ?: "error"}")
            } finally {
                _uiState.update { it.copy(isBatchBusy = false, batchBusyLabel = null) }
            }
        }
    }

    private fun targetBatchPhotos(onlySelected: Boolean): List<PhotoItem> {
        val state = _uiState.value
        return if (onlySelected && state.selectedBatchIds.isNotEmpty()) {
            state.photos.filter { it.id in state.selectedBatchIds }
        } else {
            state.photos
        }
    }

    fun toggleBatchSelect(photoId: String) {
        _uiState.update { state ->
            val set = state.selectedBatchIds.toMutableSet()
            if (!set.add(photoId)) set.remove(photoId)
            state.copy(selectedBatchIds = set)
        }
    }

    fun clearBatchSelection() {
        _uiState.update { it.copy(selectedBatchIds = emptySet()) }
    }

    fun selectAllBatch() {
        _uiState.update { it.copy(selectedBatchIds = it.photos.map { p -> p.id }.toSet()) }
    }

    fun updateCopyMaskFields(fields: Set<CopyField>) {
        viewModelScope.launch { settingsStore.saveCopySettings(CopySettingsMask(fields)) }
    }

    fun copyFromActive(mask: CopySettingsMask = copyMask.value) {
        val src = _uiState.value.activePhoto?.editParams ?: return
        viewModelScope.launch { settingsStore.saveCopySettings(mask) }
        _uiState.update {
            it.copy(
                copiedParams = src.deepCopy(),
                statusToast = "Copied ${mask.fields.size} setting group(s)",
            )
        }
    }

    fun pasteToSelectedOrActive(mask: CopySettingsMask = copyMask.value) {
        val src = _uiState.value.copiedParams ?: run {
            showToast("Copy settings from a photo first")
            return
        }
        val state = _uiState.value
        val targets = if (state.selectedBatchIds.isNotEmpty()) state.selectedBatchIds else setOf(state.activePhotoId)
        _uiState.update { st ->
            st.copy(
                photos = st.photos.map { p ->
                    if (p.id in targets) {
                        p.copy(
                            undoStack = (p.undoStack + p.editParams.deepCopy()).takeLast(30),
                            editParams = SelectiveCopyPaste.apply(src, p.editParams, mask),
                            statusBadge = "PASTED",
                        )
                    } else p
                },
                statusToast = "Pasted ${mask.fields.size} group(s) to ${targets.size} photo(s)",
            )
        }
        _uiState.value.activePhoto?.let { triggerRender(it.editParams, debounceMs = 0L) }
    }

    fun saveCurrentAsRecipe(name: String) {
        val active = _uiState.value.activePhoto ?: return
        val clean = name.trim().ifBlank { "${active.editParams.filmSim.shortName} Recipe" }
        viewModelScope.launch {
            repository.saveRecipe(
                SavedRecipeEntity(
                    id = UUID.randomUUID().toString(),
                    name = clean,
                    category = active.editParams.filmSim.badge,
                    filmSimName = active.editParams.filmSim.displayName,
                    paramsJson = EditParamsSerializer.toJson(active.editParams),
                ),
            )
            showToast("Saved recipe \"$clean\"")
        }
    }

    fun selectIds(ids: Set<String>) {
        _uiState.update { it.copy(selectedBatchIds = ids) }
    }

    fun selectPicks() {
        _uiState.update { state ->
            val picks = state.photos.filter { it.cullFlag == CullFlag.PICK }.map { it.id }.toSet()
            state.copy(
                selectedBatchIds = picks,
                statusToast = if (picks.isEmpty()) "No picked photos yet" else "Selected ${picks.size} picked photo(s)",
            )
        }
    }

    fun cyclePhotoCullFlag(photoId: String) {
        _uiState.update { state ->
            state.copy(
                photos = state.photos.map { p ->
                    if (p.id == photoId) {
                        val next = when (p.cullFlag) {
                            CullFlag.UNFLAGGED -> CullFlag.PICK
                            CullFlag.PICK -> CullFlag.REJECT
                            CullFlag.REJECT -> CullFlag.UNFLAGGED
                        }
                        p.copy(cullFlag = next)
                    } else p
                },
            )
        }
    }

    fun setPhotoStarRating(photoId: String, rating: Int) {
        val clamped = rating.coerceIn(0, 5)
        _uiState.update { state ->
            state.copy(
                photos = state.photos.map { p ->
                    if (p.id == photoId) {
                        val nextRating = if (p.starRating == clamped) 0 else clamped
                        p.copy(starRating = nextRating)
                    } else p
                },
            )
        }
    }

    fun syncActiveToSelected(mask: CopySettingsMask = copyMask.value) {
        val state = _uiState.value
        val active = state.activePhoto ?: return
        val targets = state.selectedBatchIds - active.id
        if (targets.isEmpty()) {
            showToast("Select other photos in Batch to sync from ${active.displayName}")
            return
        }
        val src = active.editParams
        _uiState.update { st ->
            st.copy(
                copiedParams = src.deepCopy(),
                photos = st.photos.map { p ->
                    if (p.id in targets) {
                        p.copy(
                            undoStack = (p.undoStack + p.editParams.deepCopy()).takeLast(30),
                            editParams = SelectiveCopyPaste.apply(src, p.editParams, mask),
                            statusBadge = "SYNCED",
                        )
                    } else p
                },
                statusToast = "Synced ${mask.fields.size} group(s) from ${active.displayName} to ${targets.size} photo(s)",
            )
        }
    }

    fun resetSelectedBatch() {
        val targets = _uiState.value.selectedBatchIds
        if (targets.isEmpty()) return
        _uiState.update { state ->
            state.copy(
                photos = state.photos.map { p ->
                    if (p.id in targets) {
                        p.copy(
                            undoStack = (p.undoStack + p.editParams.deepCopy()).takeLast(30),
                            editParams = EditParams(),
                            autoDiagnosis = null,
                            autoWbDiagnosis = null,
                            statusBadge = if (p.isRaw) "RAW" else "RESET",
                        )
                    } else p
                },
                statusToast = "Reset edits on ${targets.size} photo(s)",
            )
        }
        _uiState.value.activePhoto?.let { if (it.id in targets) triggerRender(it.editParams, debounceMs = 0L) }
    }

    fun removeSelectedBatch() {
        val ids = _uiState.value.selectedBatchIds.toList()
        if (ids.isEmpty()) return
        for (id in ids) {
            removePhoto(id)
        }
        _uiState.update { it.copy(selectedBatchIds = emptySet(), statusToast = "Removed ${ids.size} photo(s)") }
    }

    fun removeRejectedBatch() {
        val rejectedIds = _uiState.value.photos.filter { it.cullFlag == CullFlag.REJECT }.map { it.id }
        if (rejectedIds.isEmpty()) return
        for (id in rejectedIds) {
            removePhoto(id)
        }
        _uiState.update { it.copy(statusToast = "Cleared ${rejectedIds.size} rejected photo(s)") }
    }

    fun applyRecipe(recipe: SavedRecipeEntity) {
        val decoded = EditParamsSerializer.fromJson(recipe.paramsJson) ?: return
        val state = _uiState.value
        val targets = if (state.selectedBatchIds.isNotEmpty()) {
            state.selectedBatchIds
        } else {
            state.activePhoto?.id?.let(::setOf).orEmpty()
        }
        if (targets.isEmpty()) return
        _uiState.update { st ->
            st.copy(
                photos = st.photos.map { p ->
                    if (p.id in targets) {
                        p.copy(
                            undoStack = (p.undoStack + p.editParams.deepCopy()).takeLast(30),
                            editParams = decoded.deepCopy(),
                            statusBadge = "RECIPE",
                        )
                    } else p
                },
                statusToast = "Applied \"${recipe.name}\" to ${targets.size} photo(s)",
            )
        }
        _uiState.value.activePhoto?.let { if (it.id in targets) triggerRender(it.editParams, debounceMs = 0L) }
    }

    fun deleteRecipe(id: String) {
        viewModelScope.launch { repository.deleteRecipe(id) }
    }

    // Local Masks (up to 8)
    fun addLocalMask(type: MaskType) {
        val active = _uiState.value.activePhoto ?: return
        if (active.editParams.masks.size >= EditParams.MAX_MASKS) {
            showToast("Maximum of ${EditParams.MAX_MASKS} local masks reached")
            return
        }
        val newMask = LocalMask(
            name = "${type.label} ${active.editParams.masks.size + 1}",
            type = type,
            exposure = if (type == MaskType.SKY) -0.4f else if (type == MaskType.FACE_SKIN) 0.3f else 0f,
            dehaze = if (type == MaskType.SKY) 25f else 0f,
        )
        updateActiveParams(pushUndo = true) { it.copy(masks = it.masks + newMask) }
        _uiState.update { it.copy(selectedMaskId = newMask.id, showMaskOverlay = true) }
    }

    fun selectMask(maskId: String?) {
        _uiState.update { it.copy(selectedMaskId = maskId) }
        _uiState.value.activePhoto?.let { triggerRender(it.editParams, debounceMs = 0L) }
    }

    fun toggleMaskOverlay() {
        _uiState.update { it.copy(showMaskOverlay = !it.showMaskOverlay) }
        _uiState.value.activePhoto?.let { triggerRender(it.editParams, debounceMs = 0L) }
    }

    fun updateMask(maskId: String, transform: (LocalMask) -> LocalMask) {
        updateActiveParams(pushUndo = false) { params ->
            params.copy(masks = params.masks.map { if (it.id == maskId) transform(it) else it })
        }
    }

    fun deleteMask(maskId: String) {
        updateActiveParams(pushUndo = true) { params ->
            params.copy(masks = params.masks.filterNot { it.id == maskId })
        }
        _uiState.update { state ->
            state.copy(
                selectedMaskId = state.activePhoto?.editParams?.masks?.firstOrNull()?.id,
                showMaskOverlay = false,
            )
        }
    }

    // Import photo(s) from Photo Picker / SAF File Explorer / .cube LUT / Camera2 / Sony Sync
    fun importPhotoUri(uri: Uri) = importPhotoUris(listOf(uri))

    fun importPhotoUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val supportedExts = setOf(
                "jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "tif", "tiff",
                "dng", "arw", "cr2", "cr3", "nef", "raf", "rw2", "orf", "pef",
            )
            val rawExts = setOf("dng", "arw", "cr2", "cr3", "nef", "raf", "rw2", "orf", "pef")
            val added = ArrayList<PhotoItem>()
            var skipped = 0

            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    runCatching {
                        app.contentResolver.takePersistableUriPermission(
                            uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                    val displayName = SafeBitmapDecoder.queryDisplayName(
                        app,
                        uri,
                        "FILE_${System.currentTimeMillis() % 10000}.JPG",
                    )
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase()
                    val isSupported = ext in supportedExts || mime.startsWith("image/")
                    if (!isSupported) {
                        skipped++
                        continue
                    }
                    val isRaw = ext in rawExts
                    added += PhotoItem(
                        id = "uri_${UUID.randomUUID()}",
                        displayName = displayName,
                        sourceUri = uri.toString(),
                        isRaw = isRaw,
                        rawFormat = if (isRaw) ext.uppercase() else ext.uppercase().ifBlank { "IMAGE" },
                        cameraModel = "Imported",
                        statusBadge = if (isRaw) "RAW" else "NEW",
                    )
                }
            }

            if (added.isEmpty()) {
                showToast("No supported photo or RAW files selected")
                return@launch
            }
            _uiState.update { it.copy(photos = added + it.photos) }
            selectPhoto(added.first().id)
            val msg = buildString {
                if (added.size == 1) append("Loaded ${added.first().displayName}")
                else append("Loaded ${added.size} files")
                if (skipped > 0) append(" ($skipped unsupported skipped)")
            }
            showToast(msg)
        }
    }

    fun removeActivePhoto() {
        val activeId = _uiState.value.activePhoto?.id ?: return
        removePhoto(activeId)
    }

    fun removePhoto(photoId: String) {
        val removed = _uiState.value.photos.find { it.id == photoId } ?: return
        val wasActive = _uiState.value.activePhotoId == photoId
        if (wasActive) {
            renderJob?.cancel()
            persistJob?.cancel()
            activeWorkingBuffer = null
        }
        catalogCache.remove(photoId)

        var nextActiveId: String? = null
        _uiState.update { state ->
            val remaining = state.photos.filterNot { it.id == photoId }
            val newSelected = state.selectedBatchIds - photoId
            if (wasActive) {
                nextActiveId = remaining.firstOrNull()?.id
                state.copy(
                    photos = remaining,
                    activePhotoId = nextActiveId ?: "",
                    selectedBatchIds = newSelected,
                    originalBitmap = if (nextActiveId == null) null else state.originalBitmap,
                    renderedBitmap = if (nextActiveId == null) null else state.renderedBitmap,
                    histogram = if (nextActiveId == null) LinearEditProcessor.HistogramData() else state.histogram,
                    renderTimeMs = if (nextActiveId == null) 0L else state.renderTimeMs,
                    selectedMaskId = null,
                    showMaskOverlay = false,
                    showBefore = false,
                    statusToast = "Removed ${removed.displayName}",
                )
            } else {
                state.copy(
                    photos = remaining,
                    selectedBatchIds = newSelected,
                    statusToast = "Removed ${removed.displayName}",
                )
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.deletePhotoHistory(photoId) }
            SmartCatalogManager.deleteCatalogEntry(app, photoId, repository)
        }
        if (wasActive && nextActiveId != null) {
            selectPhoto(nextActiveId)
        }
    }

    fun importCapturedPhoto(
        uri: Uri,
        isRaw: Boolean,
        displayName: String,
        sourceLabel: String = "FilmSim Cam2",
    ) {
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val id = "cap_${UUID.randomUUID()}"
        val item = PhotoItem(
            id = id,
            displayName = displayName,
            sourceUri = uri.toString(),
            isRaw = isRaw,
            rawFormat = if (isRaw) ext.uppercase().ifBlank { "DNG" } else "JPEG",
            cameraModel = sourceLabel,
            statusBadge = if (isRaw) "RAW" else "NEW",
        )
        _uiState.update { it.copy(photos = listOf(item) + it.photos) }
    }

    fun importCubeLut(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val fileName = SafeBitmapDecoder.queryDisplayName(app, uri, "custom.cube")
                val content = app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Cannot read LUT file")
                val lut = FilmSimLibrary.parseCubeLut(content, fileName.substringBeforeLast('.'))
                    ?: error("Invalid .cube 3D LUT format")
                _uiState.update { it.copy(customLut = lut) }
                updateActiveParams(pushUndo = true) {
                    it.copy(customLutName = lut.title, customLutPath = uri.toString(), customLutStrength = 100f)
                }
                showToast("Loaded LUT: ${lut.title} (${lut.size}³)")
            }.onFailure {
                showToast("LUT error: ${it.message}")
            }
        }
    }

    // Export config & Foreground Service dispatch
    fun updateExportConfig(config: ExportConfig) {
        viewModelScope.launch { settingsStore.saveExportConfig(config) }
    }

    fun startBatchExport(config: ExportConfig = exportConfig.value, onlySelected: Boolean = false) {
        val targets = targetBatchPhotos(onlySelected)
        if (targets.isEmpty()) return
        viewModelScope.launch { settingsStore.saveExportConfig(config) }
        val started = BatchExportService.startBatch(app, targets, config)
        if (started) {
            BatchExportWorker.enqueueGuard(app)
            showToast("Started background export (${targets.size} photo(s))")
        } else {
            showToast("Could not start export service on this device state")
        }
    }

    fun cancelBatchExport() {
        BatchExportService.cancelBatch(app)
    }

    // Camera2 state
    fun updateCameraSettings(transform: (CameraManualSettings) -> CameraManualSettings) {
        _uiState.update { it.copy(cameraSettings = transform(it.cameraSettings)) }
    }

    // Sony Sync actions (Camera Sensor OFF)
    fun discoverSonyWifi() {
        viewModelScope.launch {
            _uiState.update { it.copy(sonySearching = true, sonyStatus = "Scanning Wi-Fi network via SSDP (239.255.255.250:1900)…") }
            val result = sonySsdpClient.discoverContentDirectoryUrl()
            result.onSuccess { url ->
                _uiState.update { it.copy(sonyStatus = "Found UPnP server: $url — browsing full-res originals…") }
                val listRes = sonySsdpClient.browseFullResMedia(url)
                listRes.onSuccess { items ->
                    _uiState.update {
                        it.copy(
                            sonySearching = false,
                            sonyRemoteItems = items,
                            sonyStatus = "Connected • ${items.size} full-res item(s) ready",
                        )
                    }
                }.onFailure { e ->
                    _uiState.update {
                        it.copy(sonySearching = false, sonyStatus = "SOAP browse failed: ${e.message}")
                    }
                }
            }.onFailure {
                _uiState.update {
                    it.copy(
                        sonySearching = false,
                        sonyStatus = "No Sony hotspot detected. Join camera Wi-Fi (DIRECT-xxxx:ILCE-6400) or use USB/SD sync.",
                    )
                }
            }
        }
    }

    fun refreshUsbCameras() {
        val cams = sonyMtpImporter.scanConnectedUsbCameras()
        _uiState.update { it.copy(usbCameras = cams) }
    }

    fun scanSafFolder(treeUri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(sonyStatus = "Scanning SD card / folder via SAF…") }
            sonyMtpImporter.scanSafFolderTree(treeUri).onSuccess { files ->
                _uiState.update {
                    it.copy(
                        safFiles = files,
                        sonyStatus = "Found ${files.size} photo(s) (${files.count { f -> f.isRaw }} RAW)",
                    )
                }
            }.onFailure { e ->
                _uiState.update { it.copy(sonyStatus = "Folder scan failed: ${e.message}") }
            }
        }
    }

    fun startSonyWifiImport() {
        val items = _uiState.value.sonyRemoteItems
        if (items.isEmpty()) {
            showToast("Discover Sony camera media first")
            return
        }
        val started = SonyImportService.startImportJob(app, SonyImportJob.Wifi(items))
        if (!started) showToast("Unable to start Wi-Fi import service")
    }

    fun startSonySafImport() {
        val files = _uiState.value.safFiles
        if (files.isEmpty()) {
            showToast("Pick a DCIM folder first")
            return
        }
        val started = SonyImportService.startImportJob(app, SonyImportJob.Saf(files))
        if (!started) showToast("Unable to start folder sync service")
    }

    fun importFromUsbCamera(deviceName: String) {
        sonyMtpImporter.requestUsbPermission(deviceName) { granted ->
            if (!granted) {
                showToast("USB permission denied")
                return@requestUsbPermission
            }
            refreshUsbCameras()
            viewModelScope.launch {
                _uiState.update { it.copy(sonyStatus = "Listing MTP objects…") }
                sonyMtpImporter.listMtpPhotos(deviceName).onSuccess { refs ->
                    if (refs.isEmpty()) {
                        _uiState.update { it.copy(sonyStatus = "No photos found on USB camera") }
                    } else {
                        _uiState.update { it.copy(sonyStatus = "Importing ${refs.size} MTP photo(s)…") }
                        val started = SonyImportService.startImportJob(app, SonyImportJob.Mtp(refs))
                        if (!started) showToast("Unable to start MTP import service")
                    }
                }.onFailure { e ->
                    _uiState.update { it.copy(sonyStatus = "MTP scan failed: ${e.message}") }
                }
            }
        }
    }

    fun cancelSonyImport() {
        SonyImportService.cancelImport(app)
    }

    /**
     * Progressive two-stage Lightroom-style linear renderer sourced strictly from the
     * FP16 Smart Preview catalog buffer (up to 2560px) or 1:1 original — NEVER an embedded thumbnail.
     * - Stage 1 (during rapid slider drag): responsive linear pass from the same catalog buffer.
     * - Stage 2 (after 180ms settle): full Smart Preview resolution (maxEdgePx = null) matching export.
     */
    private fun triggerRender(params: EditParams, debounceMs: Long) {
        val buf = activeWorkingBuffer ?: return
        val lut = _uiState.value.customLut
        val overlayId = if (_uiState.value.showMaskOverlay) _uiState.value.selectedMaskId else null
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            if (debounceMs > 0) delay(debounceMs)
            _uiState.update { it.copy(isRendering = true) }
            try {
                if (debounceMs > 0L && kotlin.math.max(buf.width, buf.height) > INTERACTIVE_DRAG_EDGE) {
                    val fastResult = LinearEditProcessor.renderLinearBuffer(
                        sourceLinear = buf.linearRgb,
                        sourceWidth = buf.width,
                        sourceHeight = buf.height,
                        params = params,
                        customLut = lut,
                        showMaskOverlayId = overlayId,
                        maxEdgePx = INTERACTIVE_DRAG_EDGE,
                    )
                    _uiState.update {
                        it.copy(
                            renderedBitmap = fastResult.bitmap,
                            histogram = fastResult.histogram,
                            renderTimeMs = fastResult.renderTimeMs,
                            usedNativeEngine = fastResult.usedNativeEngine,
                        )
                    }
                    delay(SETTLE_DELAY_MS)
                }
                // Full Smart Preview (up to 2560px FP16) or exact 1:1 original linear float simulation
                val fullResult = LinearEditProcessor.renderLinearBuffer(
                    sourceLinear = buf.linearRgb,
                    sourceWidth = buf.width,
                    sourceHeight = buf.height,
                    params = params,
                    customLut = lut,
                    showMaskOverlayId = overlayId,
                    maxEdgePx = null,
                )
                _uiState.update {
                    it.copy(
                        renderedBitmap = fullResult.bitmap,
                        histogram = fullResult.histogram,
                        renderTimeMs = fullResult.renderTimeMs,
                        usedNativeEngine = fullResult.usedNativeEngine,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                showToast("Render skipped: ${t.message ?: "error"}")
            } finally {
                _uiState.update { it.copy(isRendering = false) }
            }
        }
    }

    private fun persistEdit(photo: PhotoItem) {
        persistJob?.cancel()
        persistJob = viewModelScope.launch(Dispatchers.IO) {
            delay(350L)
            runCatching {
                repository.savePhotoEdit(
                    photoId = photo.id,
                    displayName = photo.displayName,
                    sourceUri = photo.sourceUri,
                    paramsJson = EditParamsSerializer.toJson(photo.editParams),
                    filmSimName = photo.editParams.filmSim.displayName,
                    autoDiagnosis = photo.autoDiagnosis,
                    autoWbDiagnosis = photo.autoWbDiagnosis,
                )
            }
        }
    }

    private suspend fun loadCatalogBuffer(photo: PhotoItem): CatalogWorkingBuffer? {
        catalogCache.get(photo.id)?.let { return it }
        val loaded = SmartCatalogManager.loadOrBuildWorkingBuffer(app, photo, repository)
        if (loaded != null) {
            catalogCache.put(photo.id, loaded)
        }
        return loaded
    }

    companion object {
        private const val INTERACTIVE_DRAG_EDGE = 1280
        private const val SETTLE_DELAY_MS = 180L
    }
}
