package com.dccon.aihelper.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

private const val DC_MY_BUY_LIST_URL = "https://dccon.dcinside.com/my/buy_list"
private const val DC_MY_SETTING_URL = "https://dccon.dcinside.com/my/setting"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DcInsideWebViewSyncDialog(
    onDismiss: () -> Unit,
    onSelectPacksRequested: (cookieHeader: String) -> Unit,
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "디시인사이드 로그인 & 디시콘 가져오기",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "로그인 후 [팩 선택하기]를 누르면 서비스 중인 팩에서 원하는 팩만 골라 가져옵니다.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "닫기")
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = { webViewRef?.loadUrl(DC_MY_SETTING_URL) }) {
                        Text("사용 설정 콘")
                    }
                    FilledTonalButton(onClick = { webViewRef?.loadUrl(DC_MY_BUY_LIST_URL) }) {
                        Text("내 보유 콘")
                    }
                    TextButton(
                        onClick = {
                            val cm = CookieManager.getInstance()
                            cm.removeAllCookies {
                                cm.flush()
                            }
                            WebStorage.getInstance().deleteAllData()
                            webViewRef?.clearCache(true)
                            webViewRef?.loadUrl(DC_MY_BUY_LIST_URL)
                            Toast.makeText(context, "디시 로그인 쿠키를 삭제했습니다.", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text("쿠키 삭제")
                    }
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = {
                            val cm = CookieManager.getInstance()
                            cm.flush()
                            val cookies = cm.getCookie(DC_MY_BUY_LIST_URL).orEmpty()
                            onSelectPacksRequested(cookies)
                        },
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("팩 선택하기")
                    }
                }

                HorizontalDivider()

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { context ->
                        WebView(context).apply {
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            webChromeClient = WebChromeClient()
                            webViewClient = WebViewClient()
                            loadUrl(DC_MY_BUY_LIST_URL)
                            webViewRef = this
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun DcConPackPickerDialog(
    state: AccountPackPickerState,
    onDismiss: () -> Unit,
    onConfirm: (selectedIds: List<String>, replaceExisting: Boolean, autoIndexNew: Boolean) -> Unit,
) {
    var query by remember(state) { mutableStateOf("") }
    var onlyUnowned by remember(state) { mutableStateOf(false) }
    var selectedIds by remember(state) { mutableStateOf(emptySet<String>()) }
    var autoIndexNew by remember(state) { mutableStateOf(false) }
    var replaceExisting by remember(state) { mutableStateOf(false) }

    val unownedCount = remember(state) {
        state.packs.count { it.packageIdx !in state.ownedPackageIds }
    }
    val filteredPacks = remember(state, query, onlyUnowned) {
        val q = query.trim().lowercase()
        state.packs.filter { pack ->
            val matchesOwned = !onlyUnowned || pack.packageIdx !in state.ownedPackageIds
            val matchesQuery = q.isEmpty() ||
                pack.title.lowercase().contains(q) ||
                pack.packageIdx.contains(q)
            matchesOwned && matchesQuery
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.90f),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 4.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "가져올 디시콘 팩 선택",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = buildString {
                                append("사용 가능 ${state.packs.size}팩")
                                if (state.unavailablePackageCount > 0) {
                                    append(" · 반려·중지 ${state.unavailablePackageCount}팩 제외")
                                }
                                append(" · ${selectedIds.size}팩 선택됨")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "닫기")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("팩 이름 또는 번호 검색") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "검색어 지우기")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = onlyUnowned,
                        onClick = { onlyUnowned = !onlyUnowned },
                        label = { Text("미보유만 보기 ($unownedCount)") },
                    )
                    AssistChip(
                        onClick = {
                            val unownedVisible = filteredPacks
                                .filter { it.packageIdx !in state.ownedPackageIds }
                                .map { it.packageIdx }
                            selectedIds = selectedIds + unownedVisible
                        },
                        label = { Text("미보유 선택") },
                    )
                    AssistChip(
                        onClick = {
                            selectedIds = selectedIds + filteredPacks.map { it.packageIdx }
                        },
                        label = { Text("표시 항목 전체 선택") },
                    )
                    AssistChip(
                        onClick = { selectedIds = emptySet() },
                        label = { Text("선택 해제") },
                    )
                }

                HorizontalDivider()

                if (filteredPacks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "조건에 맞는 디시콘 팩이 없습니다.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(vertical = 4.dp),
                    ) {
                        items(filteredPacks, key = { it.packageIdx }) { pack ->
                            val isSelected = pack.packageIdx in selectedIds
                            val isOwned = pack.packageIdx in state.ownedPackageIds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedIds = if (isSelected) {
                                            selectedIds - pack.packageIdx
                                        } else {
                                            selectedIds + pack.packageIdx
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selectedIds = if (checked) {
                                            selectedIds + pack.packageIdx
                                        } else {
                                            selectedIds - pack.packageIdx
                                        }
                                    },
                                )
                                if (!pack.thumbnailUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = pack.thumbnailUrl,
                                        contentDescription = pack.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(8.dp)),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pack.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "#${pack.packageIdx}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isOwned) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(999.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                modifier = Modifier.size(13.dp),
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                            Text(
                                                text = "보유 중",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                thickness = 0.5.dp,
                            )
                        }
                    }
                }

                HorizontalDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { autoIndexNew = !autoIndexNew },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = autoIndexNew, onCheckedChange = { autoIndexNew = it })
                        Text(
                            text = "새로 추가된 콘만 자동 비전 분석 + 임베딩 생성",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { replaceExisting = !replaceExisting },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = replaceExisting, onCheckedChange = { replaceExisting = it })
                        Text(
                            text = "기존 목록을 비우고 선택한 팩만 저장 (체크 해제 시 기존 유지)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text("닫기")
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            enabled = selectedIds.isNotEmpty(),
                            onClick = {
                                val orderedSelection = state.packs
                                    .map { it.packageIdx }
                                    .filter { it in selectedIds }
                                onConfirm(orderedSelection, replaceExisting, autoIndexNew)
                            },
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("선택한 ${selectedIds.size}팩 가져오기")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DcConPackUrlImportDialog(
    onDismiss: () -> Unit,
    onImport: (raw: String, autoIndexNew: Boolean) -> Unit,
) {
    var inputText by remember { mutableStateOf("") }
    var autoIndexNew by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("디시콘 팩 URL / 번호로 가져오기") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "디시콘 주소나 팩 번호를 입력하면 로그인 없이 해당 팩의 모든 아이콘(이미지 + 원래 태그)을 한 번에 가져옵니다. 여러 개를 줄바꿈/쉼표로 입력할 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    label = { Text("디시콘 URL 또는 번호") },
                    placeholder = { Text("예: https://dccon.dcinside.com/#123456") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = autoIndexNew, onCheckedChange = { autoIndexNew = it })
                    Text(
                        text = "가져온 콘 자동 비전 분석 + 임베딩 생성",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = inputText.isNotBlank(),
                onClick = { onImport(inputText, autoIndexNew) },
            ) { Text("불러오기") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        },
    )
}


