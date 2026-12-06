package com.dccon.aihelper.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.dccon.aihelper.ai.ReasoningEffort
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.dccon.aihelper.model.AppSettings
import com.dccon.aihelper.model.ChatGptAuthState
import com.dccon.aihelper.model.DcConItem
import com.dccon.aihelper.model.EmbeddingModelStatus
import com.dccon.aihelper.model.IconRecommendation
import com.dccon.aihelper.model.RecommendationResult
import com.dccon.aihelper.model.ScreenContext
import com.dccon.aihelper.service.OverlayRecommendation
import com.dccon.aihelper.service.FloatingOverlayService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private data class ModelPreset(val label: String, val id: String, val tier: String = "", val effort: String? = null)

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("추천 & 연동", Icons.Default.AutoAwesome),
    LIBRARY("내 디시콘", Icons.Default.Collections),
    SETTINGS("ChatGPT 설정", Icons.Default.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val icons by viewModel.icons.collectAsStateWithLifecycle()
    val authState by viewModel.authState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val embeddingStatus by viewModel.embeddingStatus.collectAsStateWithLifecycle()
    val mutedIconIds by viewModel.mutedIconIds.collectAsStateWithLifecycle()
    val mutedPackNames by viewModel.mutedPackNames.collectAsStateWithLifecycle()
    val latestContext by viewModel.latestContext.collectAsStateWithLifecycle()
    val isAccessibilityConnected by viewModel.isAccessibilityConnected.collectAsStateWithLifecycle()
    val isOverlayRunning by viewModel.isOverlayRunning.collectAsStateWithLifecycle()
    val overlayResult by viewModel.latestOverlayRecommendation.collectAsStateWithLifecycle()
    val recommendationResult by viewModel.recommendationResult.collectAsStateWithLifecycle()
    val isRecommending by viewModel.isRecommending.collectAsStateWithLifecycle()
    val libraryEmbeddingResults by viewModel.libraryEmbeddingResults.collectAsStateWithLifecycle()
    val isLibraryEmbeddingSearching by viewModel.isLibraryEmbeddingSearching.collectAsStateWithLifecycle()
    val descriptionProgress by viewModel.descriptionProgress.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val accountSyncReport by viewModel.accountSyncReport.collectAsStateWithLifecycle()
    val accountPackPicker by viewModel.accountPackPicker.collectAsStateWithLifecycle()
    val queuedReanalyzeIds by viewModel.queuedReanalyzeIds.collectAsStateWithLifecycle()

    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    val selectedTab = AppTab.entries[selectedTabIndex]

    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasOverlayPermission = Settings.canDrawOverlays(context)
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    var editingItem by remember { mutableStateOf<DcConItem?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showJsonDialog by remember { mutableStateOf(false) }
    var jsonDialogContent by remember { mutableStateOf("") }
    var showDcLoginSyncDialog by remember { mutableStateOf(false) }
    var showPackUrlImportDialog by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedWidth = maxWidth >= 600.dp

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("디시콘 AI 추천", fontWeight = FontWeight.Bold)
                            Text(
                                text = if (authState.isSignedIn) {
                                    "ChatGPT 연결됨 · ${authState.displayName ?: authState.email ?: "계정"}"
                                } else {
                                    "Sign in with ChatGPT 미연결 (로컬 추천 가능)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        if (selectedTab == AppTab.LIBRARY) {
                            IconButton(onClick = { showDcLoginSyncDialog = true }) {
                                Icon(Icons.Default.CloudDownload, contentDescription = "디시 계정에서 내 디시콘 가져오기")
                            }
                            IconButton(onClick = { showPackUrlImportDialog = true }) {
                                Icon(Icons.Default.Link, contentDescription = "디시콘 팩 URL로 가져오기")
                            }
                            IconButton(onClick = {
                                viewModel.exportIconsJson { exported ->
                                    jsonDialogContent = exported
                                    showJsonDialog = true
                                }
                            }) {
                                Icon(Icons.Default.ImportExport, contentDescription = "JSON 가져오기/내보내기")
                            }
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
            floatingActionButton = {
                if (selectedTab == AppTab.LIBRARY) {
                    FloatingActionButton(
                        onClick = {
                            editingItem = null
                            showEditDialog = true
                        },
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "디시콘 추가")
                    }
                }
            },
            bottomBar = {
                if (!isExpandedWidth) {
                    NavigationBar {
                        AppTab.entries.forEachIndexed { idx, tab ->
                            NavigationBarItem(
                                selected = selectedTabIndex == idx,
                                onClick = { selectedTabIndex = idx },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (isExpandedWidth) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        Spacer(Modifier.height(12.dp))
                        AppTab.entries.forEachIndexed { idx, tab ->
                            NavigationRailItem(
                                selected = selectedTabIndex == idx,
                                onClick = { selectedTabIndex = idx },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (selectedTab) {
                        AppTab.HOME -> HomeTab(
                            isExpandedWidth = isExpandedWidth,
                            authState = authState,
                            hasOverlayPermission = hasOverlayPermission,
                            isAccessibilityConnected = isAccessibilityConnected,
                            isOverlayRunning = isOverlayRunning,
                            latestContext = latestContext,
                            iconCount = icons.size,
                            recommendationResult = recommendationResult,
                            overlayResult = overlayResult,
                            isRecommending = isRecommending,
                            onRequestOverlayPermission = { openOverlayPermissionSettings(context) },
                            onRequestAccessibilityPermission = { openAccessibilitySettings(context) },
                            onToggleOverlay = {
                                if (!Settings.canDrawOverlays(context)) {
                                    openOverlayPermissionSettings(context)
                                    viewModel.showMessage("먼저 '다른 앱 위에 표시' 권한을 허용해 주세요.")
                                } else if (isOverlayRunning) {
                                    FloatingOverlayService.stop(context)
                                } else {
                                    FloatingOverlayService.start(context)
                                }
                            },
                            onOpenDcInside = {
                                val launchIntent = context.packageManager
                                    .getLaunchIntentForPackage("com.dcinside.app.android")
                                if (launchIntent != null) {
                                    context.startActivity(launchIntent)
                                } else {
                                    viewModel.showMessage("디시인사이드 앱이 설치되어 있지 않습니다.")
                                }
                            },
                            onGoToSignIn = { selectedTabIndex = AppTab.SETTINGS.ordinal },
                            onRecommend = { screenCtx -> viewModel.recommendForContext(screenCtx) },
                            onSearchDirectEmbedding = { queryText -> viewModel.searchDirectByEmbedding(queryText) },
                            onCopyRecommendation = { rec ->
                                viewModel.recordIconUsed(rec.item)
                                val loc = rec.gridLocationLabel.ifBlank { rec.item.title }
                                viewModel.showMessage("📍 ${rec.item.packName} · $loc (사용 기록 저장됨)")
                            },
                        )

                        AppTab.LIBRARY -> LibraryTab(
                            isExpandedWidth = isExpandedWidth,
                            icons = icons,
                            descriptionProgress = descriptionProgress,
                            queuedReanalyzeIds = queuedReanalyzeIds,
                            embeddingStatus = embeddingStatus,
                            embeddingSearchResult = libraryEmbeddingResults,
                            isEmbeddingSearching = isLibraryEmbeddingSearching,
                            onSearchByEmbedding = viewModel::searchLibraryByEmbedding,
                            onFindSimilar = viewModel::findSimilarInLibrary,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onEdit = {
                                editingItem = it
                                showEditDialog = true
                            },
                            onDelete = viewModel::deleteIcon,
                            onDeletePacks = viewModel::deleteIconsBatch,
                            onCopy = {
                                copyToClipboard(context, "${it.packName} ${it.title}")
                                viewModel.recordIconUsed(it)
                                viewModel.showMessage("'${it.title}' 복사됨")
                            },
                            onGenerateSingleDescription = viewModel::reanalyzeSingleHighPrecision,
                            onReanalyzePack = viewModel::reanalyzePackHighPrecision,
                            onReanalyzeBatch = viewModel::reanalyzeAllBatchDescriptions,
                            onGenerateMissingDescriptions = viewModel::generateAndCacheMissingDescriptions,
                            onBuildLocalEmbeddings = viewModel::buildMissingLocalEmbeddings,
                            onCancelIndexing = viewModel::cancelIndexing,
                            onOpenDcAccountSync = { showDcLoginSyncDialog = true },
                            onOpenPackUrlImport = { showPackUrlImportDialog = true },
                        )

                        AppTab.SETTINGS -> SettingsTab(
                            authState = authState,
                            settings = settings,
                            embeddingStatus = embeddingStatus,
                            mutedIconCount = mutedIconIds.size,
                            mutedPackNames = mutedPackNames,
                            extAgentHostId = viewModel.extAgentHostId,
                            onSignIn = { viewModel.startChatGptSignIn(context) },
                            onCancelSignIn = viewModel::cancelChatGptSignIn,
                            onSignOut = viewModel::signOutChatGpt,
                            onDownloadEmbeddingModel = viewModel::downloadEmbeddingModel,
                            onUnmutePack = viewModel::unmutePack,
                            onClearAllMutes = viewModel::clearAllMutes,
                            onClearTrayCaches = viewModel::clearTrayPositionCaches,
                            onResyncPackPositions = viewModel::resyncPackPositions,
                            isTrayResyncBusy = descriptionProgress != null,
                            onUpdateSettings = viewModel::updateSettings,
                        )
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        DcConEditorDialog(
            initial = editingItem,
            onDismiss = { showEditDialog = false },
            onGenerateDescription = { draftItem, onComplete ->
                viewModel.generateDescriptionForPreview(draftItem, onComplete)
            },
            onSave = { item ->
                viewModel.saveIcon(item)
                showEditDialog = false
            },
        )
    }

    if (showJsonDialog) {
        JsonImportExportDialog(
            initialJson = jsonDialogContent,
            onDismiss = { showJsonDialog = false },
            onCopy = { text ->
                copyToClipboard(context, text)
                viewModel.showMessage("디시콘 JSON이 클립보드에 복사되었습니다.")
            },
            onImport = { text ->
                viewModel.importIconsJson(text)
                showJsonDialog = false
            },
        )
    }

    if (showDcLoginSyncDialog) {
        DcInsideWebViewSyncDialog(
            onDismiss = { showDcLoginSyncDialog = false },
            onSelectPacksRequested = { cookies ->
                showDcLoginSyncDialog = false
                viewModel.loadAccountPacksForSelection(cookies)
            },
        )
    }

    accountPackPicker?.let { pickerState ->
        DcConPackPickerDialog(
            state = pickerState,
            onDismiss = viewModel::dismissAccountPackPicker,
            onConfirm = { selectedIds, replaceExisting, autoIndexNew ->
                viewModel.syncSelectedDcInsidePacks(
                    cookieHeader = pickerState.cookieHeader,
                    packageIds = selectedIds,
                    unavailablePackageCount = pickerState.unavailablePackageCount,
                    replaceExisting = replaceExisting,
                    autoIndexNew = autoIndexNew,
                )
            },
        )
    }

    accountSyncReport?.let { report ->
        AlertDialog(
            onDismissRequest = viewModel::dismissAccountSyncReport,
            title = { Text("디시콘 가져오기 결과") },
            text = { Text(report) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissAccountSyncReport) { Text("확인") }
            },
        )
    }

    if (showPackUrlImportDialog) {
        DcConPackUrlImportDialog(
            onDismiss = { showPackUrlImportDialog = false },
            onImport = { raw, autoIndexNew ->
                showPackUrlImportDialog = false
                viewModel.importDcConPacksByUrlOrId(raw, autoIndexNew)
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeTab(
    isExpandedWidth: Boolean,
    authState: ChatGptAuthState,
    hasOverlayPermission: Boolean,
    isAccessibilityConnected: Boolean,
    isOverlayRunning: Boolean,
    latestContext: ScreenContext,
    iconCount: Int,
    recommendationResult: RecommendationResult?,
    overlayResult: OverlayRecommendation?,
    isRecommending: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestAccessibilityPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenDcInside: () -> Unit,
    onGoToSignIn: () -> Unit,
    onRecommend: (ScreenContext) -> Unit,
    onSearchDirectEmbedding: (String) -> Unit,
    onCopyRecommendation: (IconRecommendation) -> Unit,
) {
    var postTitleInput by rememberSaveable { mutableStateOf("") }
    var draftInput by rememberSaveable { mutableStateOf("") }
    var selectedMood by rememberSaveable { mutableStateOf("자동") }
    val moods = listOf("자동", "ㅋㅋㅋ", "당황", "팩폭", "감사", "위로", "분노")

    if (isExpandedWidth) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SetupStatusCard(
                    authState = authState,
                    hasOverlayPermission = hasOverlayPermission,
                    isAccessibilityConnected = isAccessibilityConnected,
                    isOverlayRunning = isOverlayRunning,
                    iconCount = iconCount,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestAccessibilityPermission = onRequestAccessibilityPermission,
                    onToggleOverlay = onToggleOverlay,
                    onOpenDcInside = onOpenDcInside,
                    onGoToSignIn = onGoToSignIn,
                )
                LiveContextCard(latestContext = latestContext)
            }
            Column(
                modifier = Modifier
                    .weight(1.1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RecommenderTesterCard(
                    postTitleInput = postTitleInput,
                    onPostTitleChange = { postTitleInput = it },
                    draftInput = draftInput,
                    onDraftChange = { draftInput = it },
                    moods = moods,
                    selectedMood = selectedMood,
                    onMoodSelected = { selectedMood = it },
                    latestContext = latestContext,
                    isRecommending = isRecommending,
                    recommendationResult = recommendationResult,
                    overlayResult = overlayResult,
                    onRecommend = onRecommend,
                    onSearchDirectEmbedding = onSearchDirectEmbedding,
                    onCopyRecommendation = onCopyRecommendation,
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SetupStatusCard(
                    authState = authState,
                    hasOverlayPermission = hasOverlayPermission,
                    isAccessibilityConnected = isAccessibilityConnected,
                    isOverlayRunning = isOverlayRunning,
                    iconCount = iconCount,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestAccessibilityPermission = onRequestAccessibilityPermission,
                    onToggleOverlay = onToggleOverlay,
                    onOpenDcInside = onOpenDcInside,
                    onGoToSignIn = onGoToSignIn,
                )
            }
            item { LiveContextCard(latestContext = latestContext) }
            item {
                RecommenderTesterCard(
                    postTitleInput = postTitleInput,
                    onPostTitleChange = { postTitleInput = it },
                    draftInput = draftInput,
                    onDraftChange = { draftInput = it },
                    moods = moods,
                    selectedMood = selectedMood,
                    onMoodSelected = { selectedMood = it },
                    latestContext = latestContext,
                    isRecommending = isRecommending,
                    recommendationResult = recommendationResult,
                    overlayResult = overlayResult,
                    onRecommend = onRecommend,
                    onSearchDirectEmbedding = onSearchDirectEmbedding,
                    onCopyRecommendation = onCopyRecommendation,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStatusCard(
    authState: ChatGptAuthState,
    hasOverlayPermission: Boolean,
    isAccessibilityConnected: Boolean,
    isOverlayRunning: Boolean,
    iconCount: Int,
    onRequestOverlayPermission: () -> Unit,
    onRequestAccessibilityPermission: () -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenDcInside: () -> Unit,
    onGoToSignIn: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("디시인사이드 연동 상태", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            StatusRow("Sign in with ChatGPT", authState.isSignedIn, if (authState.isSignedIn) "연결됨" else "로그인 필요")
            StatusRow("다른 앱 위에 표시 권한", hasOverlayPermission, if (hasOverlayPermission) "허용됨" else "권한 필요")
            StatusRow("디시인사이드 접근성 감지", isAccessibilityConnected, if (isAccessibilityConnected) "활성화됨" else "설정 필요")
            StatusRow("등록된 내 디시콘", iconCount > 0, "${iconCount}개")

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!authState.isSignedIn) {
                    Button(onClick = onGoToSignIn) {
                        Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("ChatGPT 로그인")
                    }
                }
                if (!hasOverlayPermission) {
                    FilledTonalButton(onClick = onRequestOverlayPermission) {
                        Text("오버레이 권한")
                    }
                }
                if (!isAccessibilityConnected) {
                    FilledTonalButton(onClick = onRequestAccessibilityPermission) {
                        Text("접근성 켜기")
                    }
                }
                FilledTonalButton(onClick = onToggleOverlay) {
                    Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isOverlayRunning) "플로팅 끄기" else "플로팅 켜기")
                }
                OutlinedButton(onClick = onOpenDcInside) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("디시인사이드 열기")
                }
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, statusText: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelMedium,
            color = if (ok) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun LiveContextCard(latestContext: ScreenContext) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("최근 감지된 디시인사이드 맥락", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                text = latestContext.summaryText(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecommenderTesterCard(
    postTitleInput: String,
    onPostTitleChange: (String) -> Unit,
    draftInput: String,
    onDraftChange: (String) -> Unit,
    moods: List<String>,
    selectedMood: String,
    onMoodSelected: (String) -> Unit,
    latestContext: ScreenContext,
    isRecommending: Boolean,
    recommendationResult: RecommendationResult?,
    overlayResult: OverlayRecommendation?,
    onRecommend: (ScreenContext) -> Unit,
    onSearchDirectEmbedding: (String) -> Unit,
    onCopyRecommendation: (IconRecommendation) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            var useOverlay by rememberSaveable { mutableStateOf(true) }
            Text("디시콘 추천 테스트", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                text = "디시인사이드에서 플로팅 버튼을 눌러 추천받거나, 아래에 상황을 입력해 바로 테스트해 보세요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = postTitleInput,
                onValueChange = onPostTitleChange,
                label = { Text("게시글 제목 / 상황 (비우면 최근 감지 맥락 사용)") },
                placeholder = { Text("예: 오늘 점심 메뉴 추천좀, 근데 민초는 사절") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            OutlinedTextField(
                value = draftInput,
                onValueChange = onDraftChange,
                label = { Text("내가 쓰려는 댓글 / 반응") },
                placeholder = { Text("예: 아니 그게 무슨 소리야 ㅋㅋㅋ") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 3,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                moods.forEach { mood ->
                    FilterChip(
                        selected = selectedMood == mood,
                        onClick = { onMoodSelected(mood) },
                        label = { Text(mood) },
                    )
                }
            }

            Button(
                onClick = {
                    val effectiveCtx = if (postTitleInput.isBlank() && draftInput.isBlank() && latestContext.hasContent()) {
                        latestContext.copy(userMoodHint = if (selectedMood == "자동") "" else selectedMood)
                    } else {
                        ScreenContext(
                            postTitle = postTitleInput.trim(),
                            draftInput = draftInput.trim(),
                            userMoodHint = if (selectedMood == "자동") "" else selectedMood,
                        )
                    }
                    useOverlay = false
                    onRecommend(effectiveCtx)
                },
                enabled = !isRecommending,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (isRecommending) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("후보를 확인하는 중…")
                } else {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("지금 가장 적절한 디시콘 추천받기")
                }
            }
            val directQuery = listOf(draftInput.trim(), postTitleInput.trim())
                .filter(String::isNotEmpty)
                .joinToString(" ")
                .ifBlank { if (selectedMood == "자동") "" else selectedMood }
            OutlinedButton(
                onClick = { useOverlay = false; onSearchDirectEmbedding(directQuery) },
                enabled = !isRecommending && directQuery.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("입력한 내용으로 온디바이스 임베딩 즉시 검색")
            }
            if (overlayResult != null && recommendationResult != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!useOverlay, { useOverlay = false }, label = { Text("이 화면의 결과") })
                    FilterChip(useOverlay, { useOverlay = true }, label = { Text("최근 오버레이 결과") })
                }
            }
            val showingOverlay = overlayResult != null && (useOverlay || recommendationResult == null && !isRecommending)
            if (showingOverlay) {
                Text(listOf("최근 오버레이 추천", overlayResult?.title.orEmpty()).filter(String::isNotBlank).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium)
            }
            (if (showingOverlay) overlayResult?.result else recommendationResult)?.let { result ->
                val reactionNames = result.reactionOptions.map { it.label }
                var selectedReactionIdx by remember(showingOverlay, reactionNames) { mutableIntStateOf(0) }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                result.fallbackNotice?.let { notice ->
                    Text(
                        text = "ℹ️ $notice",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                result.modelUsed?.let { model ->
                    Text(
                        text = "예상 반응 · $model",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                result.retrievalStats?.let { stats ->
                    Text(
                        text = stats,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (result.reactionOptions.isNotEmpty()) {
                    Text(
                        text = "내 예상 반응 선택",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        result.reactionOptions.forEachIndexed { idx, opt ->
                            FilterChip(
                                selected = selectedReactionIdx == idx,
                                onClick = { selectedReactionIdx = idx },
                                label = { Text("💬 ${opt.label}") },
                            )
                        }
                    }
                    val activeOption = result.reactionOptions.getOrNull(selectedReactionIdx)
                    activeOption?.subtitle
                        ?.takeIf(String::isNotBlank)
                        ?.let { sub ->
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    activeOption?.suggestedReply
                        ?.takeIf(String::isNotBlank)
                        ?.let { drip ->
                            val ctx = LocalContext.current
                            AssistChip(
                                onClick = { copyToClipboard(ctx, drip) },
                                label = { Text("✍️ 추천 한 줄: \"$drip\" (탭해 복사)") },
                            )
                        }
                }

                val displayedRecs = if (result.reactionOptions.isNotEmpty()) {
                    result.reactionOptions.getOrNull(selectedReactionIdx)?.recommendations.orEmpty()
                } else {
                    result.recommendations
                }

                if (displayedRecs.isEmpty()) {
                    Text(
                        text = "추천할 디시콘이 없습니다. '내 디시콘' 탭에서 아이콘을 추가해 주세요.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    displayedRecs.forEachIndexed { idx, rec ->
                        RecommendationCard(
                            rank = idx + 1,
                            rec = rec,
                            onCopy = { onCopyRecommendation(rec) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecommendationCard(
    rank: Int,
    rec: IconRecommendation,
    onCopy: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DcConAvatar(item = rec.item, rank = rank)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(rec.item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Badge {
                        Text("${(rec.score * 100).toInt()}%")
                    }
                }
                Text(
                    text = buildString {
                        append("📍 ").append(rec.item.packName)
                        if (rec.gridLocationLabel.isNotBlank()) {
                            append(" · ").append(rec.gridLocationLabel)
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                if (rec.reason.isNotBlank()) {
                    Text(
                        text = rec.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, contentDescription = "검색어 복사")
            }
        }
    }
}

private data class LibraryPackGroup(
    val key: String,
    val packName: String,
    val packageIdx: String?,
    val items: List<DcConItem>,
    val thumbnailUri: String?,
    val indexedCount: Int,
    val embeddedCount: Int,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryTab(
    isExpandedWidth: Boolean,
    icons: List<DcConItem>,
    descriptionProgress: String?,
    queuedReanalyzeIds: Set<Long>,
    embeddingStatus: EmbeddingModelStatus,
    embeddingSearchResult: RecommendationResult?,
    isEmbeddingSearching: Boolean,
    onSearchByEmbedding: (String) -> Unit,
    onFindSimilar: (DcConItem) -> Unit,
    onToggleFavorite: (DcConItem) -> Unit,
    onEdit: (DcConItem) -> Unit,
    onDelete: (DcConItem) -> Unit,
    onDeletePacks: (List<DcConItem>, Int) -> Unit,
    onCopy: (DcConItem) -> Unit,
    onGenerateSingleDescription: (DcConItem) -> Unit,
    onReanalyzePack: (String, List<DcConItem>) -> Unit,
    onReanalyzeBatch: (String, List<DcConItem>?) -> Unit,
    onGenerateMissingDescriptions: (String) -> Unit,
    onBuildLocalEmbeddings: () -> Unit,
    onCancelIndexing: () -> Unit,
    onOpenDcAccountSync: () -> Unit,
    onOpenPackUrlImport: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var onlyFavorites by rememberSaveable { mutableStateOf(false) }
    var useEmbeddingSearch by rememberSaveable { mutableStateOf(false) }
    var similarSeedTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var groupByPack by rememberSaveable { mutableStateOf(true) }
    var expandedPackKeys by remember { mutableStateOf(emptySet<String>()) }
    var packSelectionMode by remember { mutableStateOf(false) }
    var selectedPackKeys by remember { mutableStateOf(emptySet<String>()) }
    var pendingDeleteGroups by remember { mutableStateOf<List<LibraryPackGroup>?>(null) }
    var pendingReanalyzeGroup by remember { mutableStateOf<LibraryPackGroup?>(null) }
    var pendingBatchReanalyze by remember { mutableStateOf<Pair<String, List<DcConItem>?>?>(null) }

    val semanticallyIndexedCount = remember(icons) { icons.count { it.isSemanticallyIndexed } }
    val vectorEmbeddedCount = remember(icons, embeddingStatus.indexedVectorCount) {
        maxOf(icons.count { it.hasEmbedding }, embeddingStatus.indexedVectorCount)
    }

    LaunchedEffect(useEmbeddingSearch, query, similarSeedTitle) {
        if (similarSeedTitle != null) return@LaunchedEffect
        if (!useEmbeddingSearch || query.isBlank()) {
            onSearchByEmbedding("")
        } else {
            delay(220)
            onSearchByEmbedding(query)
        }
    }

    val showingVectorResults = similarSeedTitle != null || (useEmbeddingSearch && query.isNotBlank())
    val embeddingScoreById = remember(showingVectorResults, embeddingSearchResult) {
        if (!showingVectorResults) {
            emptyMap()
        } else {
            embeddingSearchResult?.recommendations
                ?.associate { it.item.id to it.score }
                .orEmpty()
        }
    }

    val filtered = remember(icons, query, onlyFavorites, showingVectorResults, embeddingSearchResult) {
        if (showingVectorResults) {
            val byId = icons.associateBy { it.id }
            embeddingSearchResult?.recommendations
                ?.mapNotNull { rec -> byId[rec.item.id] ?: rec.item }
                ?.filter { !onlyFavorites || it.favorite }
                .orEmpty()
        } else {
            icons.filter { item ->
                val matchesFav = !onlyFavorites || item.favorite
                val q = query.trim().lowercase()
                val matchesQuery = q.isEmpty() ||
                    item.title.lowercase().contains(q) ||
                    item.packName.lowercase().contains(q) ||
                    item.description.lowercase().contains(q) ||
                    item.ocrCaption.lowercase().contains(q) ||
                    item.tags.any { it.lowercase().contains(q) }
                matchesFav && matchesQuery
            }
        }
    }

    val packGroups = remember(filtered) {
        filtered
            .groupBy { item ->
                item.dcConPackageIdx?.trim()?.takeIf(String::isNotEmpty)?.let { "pkg:$it" }
                    ?: "name:${item.packName.trim().lowercase()}"
            }
            .map { (key, groupItems) ->
                val ordered = groupItems.sortedBy { it.id }
                val first = ordered.first()
                LibraryPackGroup(
                    key = key,
                    packName = first.packName.ifBlank { "기타" },
                    packageIdx = first.dcConPackageIdx?.trim()?.takeIf(String::isNotEmpty),
                    items = ordered,
                    thumbnailUri = ordered.firstNotNullOfOrNull { it.imageUri?.takeIf(String::isNotBlank) },
                    indexedCount = ordered.count { it.isSemanticallyIndexed },
                    embeddedCount = ordered.count { it.hasEmbedding },
                )
            }
            .sortedBy { it.items.minOf { item -> item.id } }
    }

    val activePackView = groupByPack && !showingVectorResults
    val allPacksExpanded = packGroups.isNotEmpty() && packGroups.all { it.key in expandedPackKeys }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    similarSeedTitle = null
                    query = it
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = {
                    Text(
                        if (useEmbeddingSearch) "뜻·상황으로 임베딩 검색 (예: 현타온다, 어이없음)"
                        else "팩 이름, 디시콘 이름, 태그 검색",
                    )
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = useEmbeddingSearch,
                onClick = { useEmbeddingSearch = !useEmbeddingSearch },
                label = { Text("임베딩") },
                leadingIcon = {
                    Icon(
                        Icons.Default.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
            FilterChip(
                selected = onlyFavorites,
                onClick = { onlyFavorites = !onlyFavorites },
                label = { Text("즐겨찾기") },
                leadingIcon = {
                    Icon(
                        if (onlyFavorites) Icons.Default.Star else Icons.Outlined.StarOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
            )
        }
        if (showingVectorResults) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isEmbeddingSearching) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("온디바이스 임베딩 검색 중...", style = MaterialTheme.typography.labelSmall)
                    } else {
                        Text(
                            text = embeddingSearchResult?.retrievalStats
                                ?: "임베딩 검색 결과 ${filtered.size}개",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (similarSeedTitle != null) {
                    TextButton(onClick = {
                        similarSeedTitle = null
                        onSearchByEmbedding("")
                    }) { Text("유사 검색 닫기") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilledTonalButton(
                enabled = descriptionProgress == null,
                onClick = onOpenDcAccountSync,
            ) {
                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("내 디시 계정에서 가져오기")
            }
            OutlinedButton(
                enabled = descriptionProgress == null,
                onClick = onOpenPackUrlImport,
            ) {
                Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("팩 URL/번호로 가져오기")
            }
        }
        if (icons.isNotEmpty() || descriptionProgress != null || embeddingStatus.isDownloading) {
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "총 ${icons.size}개 (${packGroups.size}팩) · 시맨틱 카드 ${semanticallyIndexedCount}개 · 로컬 벡터 ${vectorEmbeddedCount}개",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (embeddingStatus.isDownloading) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "EmbeddingGemma 모델 다운로드 중 (${embeddingStatus.downloadProgressPercent}%)...",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            LinearProgressIndicator(
                                progress = { (embeddingStatus.downloadProgressPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else if (descriptionProgress != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(descriptionProgress, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = onCancelIndexing) { Text("중지") }
                        }
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (semanticallyIndexedCount < icons.size) {
                                FilledTonalButton(onClick = { onGenerateMissingDescriptions(query) }) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        if (query.isNotBlank()) "검색된 팩 4×4 비전 인덱싱"
                                        else "4×4 배치 비전 인덱싱 (16개씩)",
                                    )
                                }
                            }
                            if (icons.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = {
                                        val label = if (query.isNotBlank()) "검색된 항목 (${filtered.size}개)" else "전체 보유 콘 (${icons.size}개)"
                                        pendingBatchReanalyze = label to if (query.isNotBlank()) filtered else null
                                    },
                                ) {
                                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        if (query.isNotBlank()) "검색된 콘 4×4 PNG 재분석"
                                        else "기존 분석 4×4 PNG 일괄 재분석",
                                    )
                                }
                            }
                            if (vectorEmbeddedCount < icons.size) {
                                OutlinedButton(onClick = onBuildLocalEmbeddings) {
                                    Text(
                                        if (embeddingStatus.isDownloaded) "로컬 벡터 일괄 생성"
                                        else "로컬 임베딩 모델 받고 벡터 생성",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!showingVectorResults && filtered.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = groupByPack,
                    onClick = {
                        groupByPack = !groupByPack
                        if (!groupByPack) {
                            packSelectionMode = false
                            selectedPackKeys = emptySet()
                        }
                    },
                    label = { Text("팩별 보기 (${packGroups.size})") },
                )
                if (activePackView) {
                    FilterChip(
                        selected = packSelectionMode,
                        onClick = {
                            packSelectionMode = !packSelectionMode
                            if (!packSelectionMode) selectedPackKeys = emptySet()
                        },
                        label = { Text("팩 선택 삭제") },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Checklist,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                    AssistChip(
                        onClick = {
                            expandedPackKeys = if (allPacksExpanded) {
                                emptySet()
                            } else {
                                packGroups.mapTo(mutableSetOf()) { it.key }
                            }
                        },
                        label = { Text(if (allPacksExpanded) "모두 접기" else "모두 펼치기") },
                    )
                }
            }
        }

        if (activePackView && packSelectionMode) {
            val selectedGroups = packGroups.filter { it.key in selectedPackKeys }
            val selectedIconTotal = selectedGroups.sumOf { it.items.size }
            Spacer(Modifier.height(4.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${selectedGroups.size}팩 (${selectedIconTotal}개) 선택됨",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                selectedPackKeys = if (selectedGroups.size == packGroups.size) {
                                    emptySet()
                                } else {
                                    packGroups.mapTo(mutableSetOf()) { it.key }
                                }
                            },
                        ) {
                            Text(if (selectedGroups.size == packGroups.size) "전체 해제" else "전체 선택")
                        }
                        Button(
                            enabled = selectedGroups.isNotEmpty() && descriptionProgress == null,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            onClick = { pendingDeleteGroups = selectedGroups },
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("삭제")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "표시할 디시콘이 없습니다. 우측 하단 + 버튼으로 추가해 보세요.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (activePackView) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isExpandedWidth) 2 else 1),
                contentPadding = PaddingValues(bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                for (group in packGroups) {
                    val isExpanded = group.key in expandedPackKeys ||
                        (query.isNotBlank() && packGroups.size <= 3)
                    val isSelected = group.key in selectedPackKeys

                    item(
                        key = "pack_header_${group.key}",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        LibraryPackHeaderCard(
                            group = group,
                            isExpanded = isExpanded,
                            selectionMode = packSelectionMode,
                            isSelected = isSelected,
                            isBusy = descriptionProgress != null,
                            onToggleExpand = {
                                expandedPackKeys = if (group.key in expandedPackKeys) {
                                    expandedPackKeys - group.key
                                } else {
                                    expandedPackKeys + group.key
                                }
                            },
                            onToggleSelect = {
                                selectedPackKeys = if (isSelected) {
                                    selectedPackKeys - group.key
                                } else {
                                    selectedPackKeys + group.key
                                }
                            },
                            onDeletePack = { pendingDeleteGroups = listOf(group) },
                        )
                    }

                    if (isExpanded) {
                        val missingInPack = group.items.size - group.indexedCount
                        if (descriptionProgress == null) {
                            item(
                                key = "pack_actions_${group.key}",
                                span = { GridItemSpan(maxLineSpan) },
                            ) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (missingInPack > 0) {
                                        FilledTonalButton(
                                            onClick = { onGenerateMissingDescriptions(group.packName) },
                                        ) {
                                            Icon(
                                                Icons.Default.AutoAwesome,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text("미분석 ${missingInPack}개 인덱싱")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            pendingBatchReanalyze = "'${group.packName}' (${group.items.size}개)" to group.items
                                        },
                                    ) {
                                        Icon(
                                            Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("팩 4×4 PNG 재분석 (${group.items.size}개)")
                                    }
                                    OutlinedButton(
                                        onClick = { pendingReanalyzeGroup = group },
                                    ) {
                                        Icon(
                                            Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("1장씩 정밀 재인식")
                                    }
                                }
                            }
                        }

                        items(group.items, key = { it.id }) { item ->
                            DcConLibraryCard(
                                item = item,
                                similarityScore = embeddingScoreById[item.id],
                                isQueuedForReanalyze = item.id in queuedReanalyzeIds,
                                onToggleFavorite = { onToggleFavorite(item) },
                                onEdit = { onEdit(item) },
                                onDelete = { onDelete(item) },
                                onCopy = { onCopy(item) },
                                onFindSimilar = {
                                    similarSeedTitle = item.title
                                    onFindSimilar(item)
                                },
                                onGenerateDescription = { onGenerateSingleDescription(item) },
                            )
                        }
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isExpandedWidth) 2 else 1),
                contentPadding = PaddingValues(bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(filtered, key = { it.id }) { item ->
                    DcConLibraryCard(
                        item = item,
                        similarityScore = embeddingScoreById[item.id],
                        isQueuedForReanalyze = item.id in queuedReanalyzeIds,
                        onToggleFavorite = { onToggleFavorite(item) },
                        onEdit = { onEdit(item) },
                        onDelete = { onDelete(item) },
                        onCopy = { onCopy(item) },
                        onFindSimilar = {
                            similarSeedTitle = item.title
                            onFindSimilar(item)
                        },
                        onGenerateDescription = { onGenerateSingleDescription(item) },
                    )
                }
            }
        }
    }

    pendingDeleteGroups?.let { groupsToDelete ->
        val totalIcons = groupsToDelete.sumOf { it.items.size }
        val titleText = if (groupsToDelete.size == 1) {
            "'${groupsToDelete.first().packName}' 팩 삭제"
        } else {
            "선택한 ${groupsToDelete.size}개 팩 삭제"
        }
        AlertDialog(
            onDismissRequest = { pendingDeleteGroups = null },
            title = { Text(titleText) },
            text = {
                Text(
                    "총 ${totalIcons}개의 디시콘과 저장된 임베딩 벡터를 보관함에서 삭제합니다. " +
                        "필요하면 디시 계정에서 언제든 다시 가져올 수 있습니다.",
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        val allItems = groupsToDelete.flatMap { it.items }
                        val deletedKeys = groupsToDelete.mapTo(mutableSetOf()) { it.key }
                        onDeletePacks(allItems, groupsToDelete.size)
                        selectedPackKeys = selectedPackKeys - deletedKeys
                        expandedPackKeys = expandedPackKeys - deletedKeys
                        if (selectedPackKeys.isEmpty()) packSelectionMode = false
                        pendingDeleteGroups = null
                    },
                ) { Text("삭제 (${totalIcons}개)") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteGroups = null }) { Text("취소") }
            },
        )
    }

    pendingReanalyzeGroup?.let { group ->
        AlertDialog(
            onDismissRequest = { pendingReanalyzeGroup = null },
            title = { Text("'${group.packName}' 정밀 재인식") },
            text = {
                Text(
                    "총 ${group.items.size}개 콘을 4×4 축소 없이 원본 고해상도 1장씩 " +
                        "${com.dccon.aihelper.ai.DcConContactSheetIndexer.HIGH_PRECISION_MODEL} (추론 high)로 다시 읽어 " +
                        "대사·설명·임베딩 벡터를 덮어씁니다. 진행 중 언제든 [중지]할 수 있습니다.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onReanalyzePack(group.packName, group.items)
                        pendingReanalyzeGroup = null
                    },
                ) { Text("정밀 재인식 시작") }
            },
            dismissButton = {
                TextButton(onClick = { pendingReanalyzeGroup = null }) { Text("취소") }
            },
        )
    }

    pendingBatchReanalyze?.let { (targetLabel, targetItems) ->
        val count = targetItems?.size ?: icons.size
        val batchCount = (count + com.dccon.aihelper.ai.DcConContactSheetIndexer.BATCH_SIZE - 1) /
            com.dccon.aihelper.ai.DcConContactSheetIndexer.BATCH_SIZE
        AlertDialog(
            onDismissRequest = { pendingBatchReanalyze = null },
            title = { Text("4×4 PNG 고화질 일괄 재분석") },
            text = {
                Text(
                    "$targetLabel 을 1200×1200 무손실 PNG 4×4 시트(${batchCount}회 배치)로 다시 분석해 " +
                        "대사·설명·반응축·임베딩 벡터를 덮어씁니다. 진행 중 언제든 [중지]할 수 있고 완료된 배치는 자동 저장됩니다.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onReanalyzeBatch(query, targetItems)
                        pendingBatchReanalyze = null
                    },
                ) { Text("재분석 시작 (${batchCount}배치)") }
            },
            dismissButton = {
                TextButton(onClick = { pendingBatchReanalyze = null }) { Text("취소") }
            },
        )
    }
}

@Composable
private fun LibraryPackHeaderCard(
    group: LibraryPackGroup,
    isExpanded: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    isBusy: Boolean,
    onToggleExpand: () -> Unit,
    onToggleSelect: () -> Unit,
    onDeletePack: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        tonalElevation = if (isExpanded) 3.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { if (selectionMode) onToggleSelect() else onToggleExpand() },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onToggleSelect() },
                )
            }
            if (!group.thumbnailUri.isNullOrBlank()) {
                AsyncImage(
                    model = group.thumbnailUri,
                    contentDescription = group.packName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Collections, contentDescription = null)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.packName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append("${group.items.size}개")
                        append(" · 분석 ${group.indexedCount}/${group.items.size}")
                        if (group.packageIdx != null) append(" · #${group.packageIdx}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!selectionMode) {
                IconButton(
                    enabled = !isBusy,
                    onClick = onDeletePack,
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "팩 삭제",
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            IconButton(onClick = onToggleExpand) {
                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (isExpanded) "접기" else "펼치기",
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DcConLibraryCard(
    item: DcConItem,
    similarityScore: Float? = null,
    isQueuedForReanalyze: Boolean,
    onToggleFavorite: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onCopy: () -> Unit,
    onFindSimilar: () -> Unit,
    onGenerateDescription: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DcConAvatar(item = item)
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (similarityScore != null) {
                            Badge {
                                Text("유사도 ${(similarityScore * 100).toInt()}%")
                            }
                        }
                    }
                    Text(
                        text = "${item.packName} · 사용 ${item.useCount}회",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (item.favorite) Icons.Default.Star else Icons.Outlined.StarOutline,
                        contentDescription = "즐겨찾기",
                        tint = if (item.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (item.ocrCaption.isNotBlank()) {
                Text(
                    text = "대사: \"${item.ocrCaption}\"",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val allBadges = remember(item.reactionAxes, item.tags) {
                (item.reactionAxes.map { "💬$it" } + item.tags.map { "#$it" }).take(6)
            }
            if (allBadges.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    allBadges.forEach { badgeText ->
                        AssistChip(onClick = {}, label = { Text(badgeText, style = MaterialTheme.typography.labelSmall) })
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(enabled = !isQueuedForReanalyze, onClick = onGenerateDescription) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when {
                            isQueuedForReanalyze -> "재인식 대기 중"
                            item.description.isBlank() -> "AI 분석"
                            else -> "정밀 재인식"
                        },
                    )
                }
                TextButton(onClick = onFindSimilar) {
                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("비슷한 콘")
                }
                TextButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("복사")
                }
                TextButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("수정")
                }
                TextButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("삭제")
                }
            }
        }
    }
}

@Composable
private fun DcConAvatar(item: DcConItem, rank: Int? = null) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (!item.imageUri.isNullOrBlank()) {
            AsyncImage(
                model = item.imageUri,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = item.title.take(2),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        if (rank != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "$rank",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab(
    authState: ChatGptAuthState,
    settings: AppSettings,
    embeddingStatus: EmbeddingModelStatus,
    mutedIconCount: Int,
    mutedPackNames: Set<String>,
    extAgentHostId: String,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onDownloadEmbeddingModel: () -> Unit,
    onUnmutePack: (String) -> Unit,
    onClearAllMutes: () -> Unit,
    onClearTrayCaches: () -> Unit,
    onResyncPackPositions: () -> Unit,
    isTrayResyncBusy: Boolean,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
) {
    var modelInput by remember(settings.modelName) { mutableStateOf(settings.modelName) }
    var personaInput by remember(settings.userPersona) { mutableStateOf(settings.userPersona) }
    var clientIdInput by remember(settings.customClientId) { mutableStateOf(settings.customClientId) }
    var fallbackKeyInput by remember(settings.fallbackApiKey) { mutableStateOf(settings.fallbackApiKey) }
    val presetModels = listOf(
        ModelPreset("⚡ gpt-6.2-sol (ultrafast)", "gpt-6.2-sol", "ultrafast"),
        ModelPreset("gpt-6.2-sol", "gpt-6.2-sol"),
        ModelPreset("GPT-6 Sol Instant", "gpt-6-sol", effort = "none"),
        ModelPreset("gpt-6-luna", "gpt-6-luna"),
        ModelPreset("gpt-5-mini", "gpt-5-mini"),
        ModelPreset("gpt-4o-mini", "gpt-4o-mini"),
    )
    val serviceTiers = listOf("" to "기본", "priority" to "priority", "ultrafast" to "⚡ ultrafast")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sign in with ChatGPT", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "OpenAI OAuth 2.0 + PKCE(로컬 루프백 콜백)로 내 ChatGPT 계정에 로그인해 별도 API 키 없이 AI 디시콘 추천을 사용합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (authState.isSignedIn) {
                    Text(
                        text = "계정: ${authState.displayName ?: "-"} (${authState.email ?: "이메일 미제공"})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    authState.expiresAtEpochSec?.let { exp ->
                        val formatted = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA).format(Date(exp * 1000L))
                        Text(
                            text = "토큰 만료: $formatted (자동 갱신 지원)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onSignOut) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("로그아웃")
                    }
                } else {
                    if (authState.isAuthInProgress) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("브라우저에서 ChatGPT 로그인을 완료해 주세요...", style = MaterialTheme.typography.bodyMedium)
                        }
                        TextButton(onClick = onCancelSignIn) { Text("로그인 취소") }
                    } else {
                        Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Continue with ChatGPT")
                        }
                    }
                }

                authState.lastError?.let { err ->
                    Text(text = "오류: $err", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("AI 추천 모델", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                SwitchRow(
                    title = "GPT로 반응 생성, 기기에서 디시콘 선택",
                    checked = settings.rankReactionsLocally,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(rankReactionsLocally = checked) }
                    },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presetModels.forEach { (label, modelId, tier, effort) ->
                        FilterChip(
                            selected = settings.modelName == modelId && settings.serviceTier == tier &&
                                (effort == null || settings.reasoningEffort == effort),
                            onClick = {
                                modelInput = modelId
                                onUpdateSettings { it.copy(modelName = modelId, serviceTier = tier, reasoningEffort = effort ?: it.reasoningEffort) }
                            },
                            label = { Text(label) },
                        )
                    }
                }
                val efforts = ReasoningEffort.choices(settings.modelName)
                if (efforts.isNotEmpty()) {
                    Text("추론 강도 (Thinking effort)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val selected = ReasoningEffort.effective(settings.modelName, settings.reasoningEffort) ?: "auto"
                        efforts.forEach { effort ->
                            FilterChip(
                                selected = selected == effort,
                                onClick = { onUpdateSettings { it.copy(reasoningEffort = effort) } },
                                label = { Text(if (effort == "auto") "모델 기본값" else effort) },
                            )
                        }
                    }
                }
                Text("속도 티어 (Service Tier)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    serviceTiers.forEach { (tierValue, tierLabel) ->
                        FilterChip(
                            selected = settings.serviceTier == tierValue,
                            onClick = {
                                onUpdateSettings { it.copy(serviceTier = tierValue) }
                            },
                            label = { Text(tierLabel) },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = { Text("모델 ID 직접 입력") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = {
                        val trimmed = modelInput.trim()
                        if (trimmed.isNotEmpty()) {
                            onUpdateSettings { it.copy(modelName = trimmed) }
                        }
                    }) { Text("적용") }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("내 성향 / 페르소나 (AI 추천·드립 반영)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "관련 주제의 게시글·댓글에서 내 입장·성향에 맞는 예상 반응과 한 줄 드립을 우선 추천합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = personaInput,
                    onValueChange = { personaInput = it },
                    label = { Text("내 성향 설명") },
                    placeholder = { Text("예: 드립은 짧고 유쾌하게, 기술·AI 소식에는 긍정적 관점") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = {
                        onUpdateSettings { it.copy(userPersona = personaInput.trim()) }
                    }) { Text("성향 저장") }
                    if (personaInput.isNotBlank()) {
                        TextButton(onClick = {
                            personaInput = ""
                            onUpdateSettings { it.copy(userPersona = "") }
                        }) { Text("비우기") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("디시인사이드 오버레이 동작", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                SwitchRow(
                    title = "디시인사이드 실행 시 플로팅 버튼 자동 표시",
                    checked = settings.autoShowOverlayInDcInside,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(autoShowOverlayInDcInside = checked) }
                    },
                )
                SwitchRow(
                    title = "오버레이 패널을 열면 자동으로 추천 시작",
                    checked = settings.autoRecommendOnOpen,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(autoRecommendOnOpen = checked) }
                    },
                )
                SwitchRow(
                    title = "글 읽는 동안 백그라운드 미리 추천 (0초 표시 + 알약 썸네일)",
                    checked = settings.backgroundPrefetchEnabled,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(backgroundPrefetchEnabled = checked) }
                    },
                )
                SwitchRow(
                    title = "온디바이스 로컬 벡터 전용 모드 (ChatGPT 호출 생략)",
                    checked = settings.preferOfflineLocalOnly,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(preferOfflineLocalOnly = checked) }
                    },
                )
                if (mutedIconCount > 0 || mutedPackNames.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = "추천 제외 관리 (제외된 팩 ${mutedPackNames.size}개 · 개별 콘 ${mutedIconCount}개)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    if (mutedPackNames.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            mutedPackNames.sorted().forEach { pack ->
                                AssistChip(
                                    onClick = { onUnmutePack(pack) },
                                    label = { Text("$pack ✕") },
                                )
                            }
                        }
                    }
                    OutlinedButton(onClick = onClearAllMutes) {
                        Text("모든 추천 제외 항목 복구")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("트레이 위치 캐시 & 순서 관리", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "디시 앱에서 팩 순서를 바꿨거나 콘 위치가 어긋나면 학습된 팩 탭·썸네일 캐시를 비우거나 보유 팩 목록을 다시 동기화할 수 있습니다 (기존 AI 설명·벡터는 유지됩니다).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilledTonalButton(onClick = onClearTrayCaches) {
                        Text("트레이 위치 캐시 비우기")
                    }
                    OutlinedButton(
                        enabled = !isTrayResyncBusy,
                        onClick = onResyncPackPositions,
                    ) {
                        Text(if (isTrayResyncBusy) "동기화 중..." else "보유 팩 순서 재동기화")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("온디바이스 임베딩 (EmbeddingGemma 2 Text-Vision 440M)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = "768차원 다국어 임베딩 모델을 기기에 1회 다운로드(약 388MB)하여 1,000+개 디시콘의 이미지와 설명을 로컬 양자화 벡터로 저장하고 검색합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = when {
                        embeddingStatus.isReady -> "✅ 모델 활성화됨 · 저장된 로컬 벡터 ${embeddingStatus.indexedVectorCount}개"
                        embeddingStatus.isDownloading -> "⬇️ 다운로드 중 (${embeddingStatus.downloadProgressPercent}%)"
                        embeddingStatus.isDownloaded -> "📦 다운로드 완료 (초기화 대기)"
                        else -> "미설치 (내 디시콘 탭 또는 아래 버튼으로 다운로드)"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!embeddingStatus.isReady && !embeddingStatus.isDownloading) {
                    FilledTonalButton(onClick = onDownloadEmbeddingModel) {
                        Text(if (embeddingStatus.isDownloaded) "모델 초기화" else "EmbeddingGemma 모델 다운로드")
                    }
                }
                embeddingStatus.errorMessage?.let { err ->
                    Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("고급 설정 (선택)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = clientIdInput,
                    onValueChange = { clientIdInput = it },
                    label = { Text("커스텀 OpenAI Client ID (비우면 동적 등록 사용)") },
                    placeholder = { Text("oaiapp_...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = fallbackKeyInput,
                    onValueChange = { fallbackKeyInput = it },
                    label = { Text("대체 OpenAI API Key (선택)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FilledTonalButton(onClick = {
                    onUpdateSettings {
                        it.copy(
                            customClientId = clientIdInput.trim(),
                            fallbackApiKey = fallbackKeyInput.trim(),
                        )
                    }
                }) { Text("고급 설정 저장") }
                Text(
                    text = "Device Host ID: $extAgentHostId",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DcConEditorDialog(
    initial: DcConItem?,
    onDismiss: () -> Unit,
    onGenerateDescription: (DcConItem, (String?, String?) -> Unit) -> Unit,
    onSave: (DcConItem) -> Unit,
) {
    val context = LocalContext.current
    var packName by remember { mutableStateOf(initial?.packName.orEmpty()) }
    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var tagsText by remember { mutableStateOf(initial?.tags?.joinToString(", ").orEmpty()) }
    var ocrCaption by remember { mutableStateOf(initial?.ocrCaption.orEmpty()) }
    var description by remember { mutableStateOf(initial?.description.orEmpty()) }
    var imageUri by remember { mutableStateOf(initial?.imageUri.orEmpty()) }
    var isGenerating by remember { mutableStateOf(false) }
    var genError by remember { mutableStateOf<String?>(null) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            imageUri = uri.toString()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "내 디시콘 추가" else "디시콘 수정") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = packName,
                    onValueChange = { packName = it },
                    label = { Text("디시콘 팩 이름 *") },
                    placeholder = { Text("예: 케장콘, 개죽이콘") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("아이콘 이름 / 별칭 *") },
                    placeholder = { Text("예: 어이없음, 빵터짐") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("원래 태그 (쉼표로 구분)") },
                    placeholder = { Text("예: 당황, 황당, 어이없음, ㅋㅋㅋ") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = imageUri,
                        onValueChange = { imageUri = it },
                        label = { Text("디시콘 이미지 URL 또는 갤러리") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { imagePicker.launch(arrayOf("image/*")) }) {
                        Icon(Icons.Default.Image, contentDescription = "갤러리에서 선택")
                    }
                }
                FilledTonalButton(
                    enabled = !isGenerating && packName.isNotBlank() && title.isNotBlank(),
                    onClick = {
                        isGenerating = true
                        genError = null
                        val parsedTags = tagsText.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
                        val draft = (initial ?: DcConItem(packName = "", title = "")).copy(
                            packName = packName.trim(),
                            title = title.trim(),
                            tags = parsedTags,
                            imageUri = imageUri.trim().ifBlank { null },
                        )
                        onGenerateDescription(draft) { generated, err ->
                            isGenerating = false
                            if (!generated.isNullOrBlank()) {
                                description = generated
                            } else {
                                genError = err ?: "설명 생성에 실패했습니다."
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isGenerating) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("ChatGPT가 이미지 분석 중...")
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (imageUri.isNotBlank()) "이미지로 AI 설명 자동 생성" else "태그로 AI 설명 자동 생성")
                    }
                }
                genError?.let { err ->
                    Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(
                    value = ocrCaption,
                    onValueChange = { ocrCaption = it },
                    label = { Text("이미지 속 대사 / 텍스트 (선택)") },
                    placeholder = { Text("예: 개추, 어이가 없네") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("캐시된 설명 (수정·재생성 후 저장 시 임베딩 자동 갱신)") },
                    placeholder = { Text("AI가 이미지 표정·대사를 분석해 자동으로 채워줍니다") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = packName.isNotBlank() && title.isNotBlank(),
                onClick = {
                    val tags = tagsText.split(",", "，")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    onSave(
                        (initial ?: DcConItem(packName = "", title = "")).copy(
                            packName = packName.trim(),
                            title = title.trim(),
                            tags = tags,
                            ocrCaption = ocrCaption.trim(),
                            description = description.trim(),
                            imageUri = imageUri.trim().ifBlank { null },
                        ),
                    )
                },
            ) { Text("저장") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        },
    )
}

@Composable
private fun JsonImportExportDialog(
    initialJson: String,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onImport: (String) -> Unit,
) {
    var jsonText by remember { mutableStateOf(initialJson) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("디시콘 리스트 JSON 백업 / 가져오기") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "현재 목록을 복사해 백업하거나, JSON을 붙여넣고 '가져오기'를 누르면 일괄 등록됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = jsonText,
                    onValueChange = { jsonText = it },
                    minLines = 8,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onCopy(jsonText) }) { Text("복사") }
                Button(onClick = { onImport(jsonText) }) { Text("가져오기") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("닫기") }
        },
    )
}

private fun openOverlayPermissionSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun openAccessibilitySettings(context: Context) {
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("dccon", text))
}
