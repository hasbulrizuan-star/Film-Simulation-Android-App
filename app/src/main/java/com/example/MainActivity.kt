package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.FilmSimViewModel
import com.example.ui.batch.BatchExportModal
import com.example.ui.batch.BatchScreen
import com.example.ui.batch.CopySettingsModal
import com.example.ui.camera.CameraScreen
import com.example.ui.editor.EditorScreen
import com.example.ui.sony.SonySyncScreen
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberPrimary
import com.example.ui.theme.FilmSimPocketTheme
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.ZincSurface

enum class AppDest(
    val route: String,
    val label: String,
    val activeIcon: ImageVector,
    val inactiveIcon: ImageVector,
) {
    EDITOR("editor", "Darkroom", Icons.Filled.Tune, Icons.Outlined.Tune),
    CAMERA("camera", "Camera", Icons.Filled.CameraAlt, Icons.Outlined.CameraAlt),
    SONY("sony", "Sony Sync", Icons.Filled.Wifi, Icons.Outlined.Wifi),
    BATCH("batch", "Batch", Icons.Filled.GridView, Icons.Outlined.GridView),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FilmSimPocketTheme {
                FilmSimPocketApp()
            }
        }
    }
}

@Composable
private fun FilmSimPocketApp(vm: FilmSimViewModel = viewModel()) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: AppDest.EDITOR.route

    val state by vm.uiState.collectAsStateWithLifecycle()
    val copyMask by vm.copyMask.collectAsStateWithLifecycle()
    val exportConfig by vm.exportConfig.collectAsStateWithLifecycle()
    val recipes by vm.savedRecipes.collectAsStateWithLifecycle()
    val exportProgress by vm.exportProgress.collectAsStateWithLifecycle()
    val sonyProgress by vm.sonyProgress.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showCopyModal by remember { mutableStateOf(false) }
    var showExportModal by remember { mutableStateOf(false) }
    var showSaveRecipeDialog by remember { mutableStateOf(false) }
    var recipeNameInput by remember { mutableStateOf("") }

    LaunchedEffect(state.statusToast) {
        state.statusToast?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            vm.clearToast()
        }
    }

    val context = LocalContext.current
    var pendingForegroundAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        pendingForegroundAction?.invoke()
        pendingForegroundAction = null
    }
    fun runWithNotificationPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingForegroundAction = action
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            action()
        }
    }

    // Zero-permission Android Photo Picker
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            vm.importPhotoUri(uri)
        }
    }

    // SAF File Explorer multi-file picker (supports JPEG/PNG/WebP and RAW .dng/.arw/.cr2/.cr3/.nef/.raf/.rw2/.orf/.pef)
    val fileExplorerPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.importPhotoUris(uris)
        }
    }

    // SAF .cube 3D LUT picker
    val lutPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            vm.importCubeLut(uri)
        }
    }

    // SAF folder tree picker for Sony SD card sync
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            vm.scanSafFolder(uri)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = ObsidianBlack,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = ZincSurface) {
                        AppDest.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(AppDest.EDITOR.route) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        if (selected) dest.activeIcon else dest.inactiveIcon,
                                        contentDescription = dest.label,
                                    )
                                },
                                label = { Text(dest.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = AmberPrimary,
                                    selectedTextColor = AmberPrimary,
                                    indicatorColor = AmberContainer,
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary,
                                ),
                                modifier = Modifier.testTag("nav_${dest.route}"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                if (useRail) {
                    NavigationRail(containerColor = ZincSurface) {
                        AppDest.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(dest.route) {
                                        popUpTo(AppDest.EDITOR.route) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        if (selected) dest.activeIcon else dest.inactiveIcon,
                                        contentDescription = dest.label,
                                    )
                                },
                                label = { Text(dest.label) },
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = AppDest.EDITOR.route,
                    ) {
                        composable(AppDest.EDITOR.route) {
                            EditorScreen(
                                state = state,
                                onSelectPhoto = vm::selectPhoto,
                                onSelectTab = vm::selectTab,
                                onUpdateParams = vm::updateActiveParams,
                                onUndo = vm::undo,
                                onRedo = vm::redo,
                                onJumpToUndoStep = vm::jumpToUndoStep,
                                onReset = vm::resetActiveEdits,
                                onAutoEdit = vm::runAutoEditOnActive,
                                onAutoWb = vm::runAutoWbOnActive,
                                onOpenCopyModal = { showCopyModal = true },
                                onPaste = { vm.pasteToSelectedOrActive() },
                                onOpenExportModal = { showExportModal = true },
                                onPickPhoto = {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                                onBrowseFiles = { fileExplorerPicker.launch(arrayOf("*/*")) },
                                onRemovePhoto = vm::removeActivePhoto,
                                onPickLut = { lutPicker.launch(arrayOf("*/*")) },
                                onShowBefore = vm::setShowBefore,
                                onAddMask = vm::addLocalMask,
                                onSelectMask = vm::selectMask,
                                onToggleMaskOverlay = vm::toggleMaskOverlay,
                                onUpdateMask = vm::updateMask,
                                onDeleteMask = vm::deleteMask,
                            )
                        }

                        composable(AppDest.CAMERA.route) {
                            CameraScreen(
                                settings = state.cameraSettings,
                                onUpdateSettings = vm::updateCameraSettings,
                                onPhotoCaptured = { uri, isRaw, name -> vm.importCapturedPhoto(uri, isRaw, name) },
                                onStatusToast = vm::showToast,
                            )
                        }

                        composable(AppDest.SONY.route) {
                            SonySyncScreen(
                                state = state,
                                sonyProgress = sonyProgress,
                                onDiscoverWifi = vm::discoverSonyWifi,
                                onRefreshUsb = vm::refreshUsbCameras,
                                onPickSafFolder = { folderPicker.launch(null) },
                                onStartWifiImport = { runWithNotificationPermission { vm.startSonyWifiImport() } },
                                onStartSafImport = { runWithNotificationPermission { vm.startSonySafImport() } },
                                onImportUsbCamera = { deviceName ->
                                    runWithNotificationPermission { vm.importFromUsbCamera(deviceName) }
                                },
                                onCancelImport = vm::cancelSonyImport,
                            )
                        }

                        composable(AppDest.BATCH.route) {
                            BatchScreen(
                                state = state,
                                recipes = recipes,
                                exportProgress = exportProgress,
                                onToggleSelect = vm::toggleBatchSelect,
                                onSelectAll = vm::selectAllBatch,
                                onSelectPicks = vm::selectPicks,
                                onClearSelection = vm::clearBatchSelection,
                                onOpenInEditor = { id ->
                                    vm.selectPhoto(id)
                                    navController.navigate(AppDest.EDITOR.route) { launchSingleTop = true }
                                },
                                onAutoAll = vm::runBatchAutoAll,
                                onAutoWbAll = vm::runBatchAutoWb,
                                onOpenCopyModal = { showCopyModal = true },
                                onPaste = { vm.pasteToSelectedOrActive() },
                                onSyncActive = { vm.syncActiveToSelected() },
                                onResetSelected = vm::resetSelectedBatch,
                                onRemoveSelected = vm::removeSelectedBatch,
                                onRemoveRejected = vm::removeRejectedBatch,
                                onCycleCullFlag = vm::cyclePhotoCullFlag,
                                onSetStarRating = vm::setPhotoStarRating,
                                onOpenExportModal = { showExportModal = true },
                                onCancelExport = vm::cancelBatchExport,
                                onSaveRecipe = {
                                    recipeNameInput = "${state.activePhoto?.editParams?.filmSim?.shortName ?: "Film"} Look"
                                    showSaveRecipeDialog = true
                                },
                                onApplyRecipe = vm::applyRecipe,
                                onDeleteRecipe = vm::deleteRecipe,
                                onBrowseFiles = { fileExplorerPicker.launch(arrayOf("*/*")) },
                                onPickPhotos = {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCopyModal) {
        val active = state.activePhoto
        val summary = active?.let { p ->
            val ev = p.editParams.exposure
            val evStr = if (kotlin.math.abs(ev) > 0.01f) {
                " • ${if (ev > 0f) "+" else ""}${"%.2f".format(ev)} EV"
            } else ""
            "${p.displayName} (${p.editParams.filmSim.shortName}$evStr)"
        }
        CopySettingsModal(
            initialMask = copyMask,
            sourceSummary = summary,
            onDismiss = { showCopyModal = false },
            onConfirmCopy = { mask ->
                vm.copyFromActive(mask)
                showCopyModal = false
            },
        )
    }

    if (showExportModal) {
        val hasSel = state.selectedBatchIds.isNotEmpty()
        val exportTargets = if (hasSel) {
            state.photos.filter { it.id in state.selectedBatchIds }
        } else {
            state.photos
        }
        val count = exportTargets.size
        val scope = if (hasSel) "$count selected" else "all $count"
        val sampleName = exportTargets.firstOrNull()?.displayName
        val hasRaw = exportTargets.any { it.isRaw }
        val allRaw = exportTargets.isNotEmpty() && exportTargets.all { it.isRaw }
        BatchExportModal(
            initialConfig = exportConfig,
            photoCount = count,
            scopeLabel = scope,
            sampleFileName = sampleName,
            hasRawPhotos = hasRaw,
            allRawPhotos = allRaw,
            onDismiss = { showExportModal = false },
            onStartExport = { cfg ->
                showExportModal = false
                runWithNotificationPermission {
                    vm.startBatchExport(cfg, onlySelected = hasSel)
                }
            },
        )
    }

    if (showSaveRecipeDialog) {
        AlertDialog(
            onDismissRequest = { showSaveRecipeDialog = false },
            containerColor = ZincSurface,
            title = { Text("Save Film Recipe") },
            text = {
                OutlinedTextField(
                    value = recipeNameInput,
                    onValueChange = { recipeNameInput = it },
                    label = { Text("Recipe Name") },
                    singleLine = true,
                )
            },
            dismissButton = {
                TextButton(onClick = { showSaveRecipeDialog = false }) { Text("Cancel") }
            },
            confirmButton = {
                Button(onClick = {
                    vm.saveCurrentAsRecipe(recipeNameInput)
                    showSaveRecipeDialog = false
                }) { Text("Save") }
            },
        )
    }
}
