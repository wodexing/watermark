package com.lx.simplewatermarkcamera.feature.preview

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.lx.simplewatermarkcamera.data.PhotoStorageRepository
import com.lx.simplewatermarkcamera.data.SettingsRepository
import com.lx.simplewatermarkcamera.data.watermarkedTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class TimeFilter(val label: String) {
    Any("全部时间"),
    Today("今天"),
    Week("近7天"),
    OlderWeek("7天前"),
    OlderMonth("30天前"),
}

private const val DAY_MS = 24L * 60 * 60 * 1000

private fun matchesTime(time: Long?, filter: TimeFilter, now: Long): Boolean {
    if (filter == TimeFilter.Any) return true
    val t = time ?: return false
    val startOfToday = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    return when (filter) {
        TimeFilter.Any -> true
        TimeFilter.Today -> t >= startOfToday
        TimeFilter.Week -> t >= now - 7 * DAY_MS
        TimeFilter.OlderWeek -> t < now - 7 * DAY_MS
        TimeFilter.OlderMonth -> t < now - 30 * DAY_MS
    }
}

private enum class GalleryFilter(val label: String) {
    All("全部"),
    Watermarked("带水印"),
    Original("无水印"),
    Edited("已编辑"),
}

class PhotoGalleryActivity : ComponentActivity() {
    private var images by mutableStateOf<List<Uri>>(emptyList())
    private var times by mutableStateOf<Map<Uri, Long>>(emptyMap())
    private var deleting by mutableStateOf(false)
    private var pendingConsent: List<Uri> = emptyList()
    private var deletedBeforeConsent = 0
    private val deleteConsent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val remaining = pendingConsent
        pendingConsent = emptyList()
        when {
            result.resultCode != RESULT_OK -> {
                toast("已删除 $deletedBeforeConsent 张，${remaining.size} 张未获授权，未删除")
                reloadPhotos()
            }
            android.os.Build.VERSION.SDK_INT >= 30 -> {
                toast("已删除 ${deletedBeforeConsent + remaining.size} 张照片")
                reloadPhotos()
            }
            else -> deletePhotos(remaining, deletedBeforeConsent)
        }
    }
    private var loadVersion by mutableStateOf(0)
    private var watermarkedPathLabel by mutableStateOf("")
    private var showAllUploadPaths by mutableStateOf(false)
    private val isPickingForUpload: Boolean
        get() = intent.getBooleanExtra("pick_for_upload", false)
    private val pickLimit: Int
        get() = intent.getIntExtra("pick_max", Int.MAX_VALUE).coerceAtLeast(1)

    private val picked = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.size == 1) openEditor(uris.first()) else if (uris.isNotEmpty()) openBatch(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Gallery(
                        images = images,
                        loadVersion = loadVersion,
                        picking = isPickingForUpload,
                        pickLimit = pickLimit,
                        watermarkedPathLabel = watermarkedPathLabel,
                        showAllUploadPaths = showAllUploadPaths,
                        onToggleShowAllUploadPaths = { checked ->
                            showAllUploadPaths = checked
                            reloadPhotos()
                        },
                        onPick = { picked.launch("image/*") },
                        onEdit = ::openEditor,
                        onBatch = ::openBatch,
                        times = times,
                        deleting = deleting,
                        onDelete = { deletePhotos(it) },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reloadPhotos()
    }

    private fun reloadPhotos() {
        val picking = isPickingForUpload
        val includeAllPaths = !picking || showAllUploadPaths
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val config = SettingsRepository(this@PhotoGalleryActivity).currentConfig()
                val repo = PhotoStorageRepository(this@PhotoGalleryActivity)
                val label = repo.describeTarget(config.watermarkedTarget())
                val list = if (includeAllPaths) {
                    repo.listAllPhotoEntries(config)
                } else {
                    repo.listWatermarkedPathPhotoEntries(config)
                }
                label to list
            }
            watermarkedPathLabel = loaded.first
            images = loaded.second.map { it.first }
            times = loaded.second.toMap()
            loadVersion++
        }
    }

    private fun deletePhotos(uris: List<Uri>, alreadyDeleted: Int = 0) {
        if (uris.isEmpty() || deleting) return
        deleting = true
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { PhotoStorageRepository(this@PhotoGalleryActivity).deletePhotos(uris) }
            deleting = false
            val deleted = alreadyDeleted + outcome.deleted
            if (outcome.needsConsent.isNotEmpty() && requestDeleteConsent(outcome.needsConsent, outcome.consentIntent, deleted)) return@launch
            val failedText = if (outcome.failed > 0) "，${outcome.failed} 张删除失败" else ""
            toast("已删除 $deleted 张照片$failedText")
            reloadPhotos()
        }
    }

    private fun requestDeleteConsent(uris: List<Uri>, recoverable: android.app.PendingIntent?, deleted: Int): Boolean {
        val sender = if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.provider.MediaStore.createDeleteRequest(contentResolver, uris).intentSender
        } else {
            recoverable?.intentSender
        } ?: return false
        pendingConsent = uris
        deletedBeforeConsent = deleted
        deleteConsent.launch(androidx.activity.result.IntentSenderRequest.Builder(sender).build())
        return true
    }

    private fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    private fun openEditor(uri: Uri) {
        if (isPickingForUpload) {
            openBatch(listOf(uri))
            return
        }
        startActivity(Intent(this, PhotoEditorActivity::class.java).putExtra("photo_uri", uri.toString()))
    }

    private fun openBatch(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (isPickingForUpload) {
            setResult(RESULT_OK, Intent().putStringArrayListExtra("photo_uris", ArrayList(uris.map(Uri::toString))))
            finish()
            return
        }
        startActivity(
            Intent(this, PhotoEditorActivity::class.java)
                .putExtra("photo_uri", uris.first().toString())
                .putStringArrayListExtra("photo_uris", ArrayList(uris.map(Uri::toString)))
        )
    }
}

@Composable
private fun Gallery(
    images: List<Uri>,
    loadVersion: Int,
    picking: Boolean,
    pickLimit: Int,
    watermarkedPathLabel: String,
    showAllUploadPaths: Boolean,
    onToggleShowAllUploadPaths: (Boolean) -> Unit,
    onPick: () -> Unit,
    onEdit: (Uri) -> Unit,
    onBatch: (List<Uri>) -> Unit,
    times: Map<Uri, Long>,
    deleting: Boolean,
    onDelete: (List<Uri>) -> Unit,
) {
    var filter by remember { mutableStateOf(GalleryFilter.All) }
    var timeFilter by remember { mutableStateOf(TimeFilter.Any) }
    var confirmDelete by remember { mutableStateOf<List<Uri>?>(null) }
    var previewIndex by remember { mutableStateOf<Int?>(null) }
    var selected by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    val toastContext = androidx.compose.ui.platform.LocalContext.current
    val toggle: (Uri, Boolean) -> Unit = { uri, checked ->
        selected = when {
            !checked -> selected - uri
            !picking -> selected + uri
            pickLimit == 1 -> setOf(uri)
            selected.size >= pickLimit -> {
                android.widget.Toast.makeText(toastContext, "该二维码最多还能上传 $pickLimit 张", android.widget.Toast.LENGTH_SHORT).show()
                selected
            }
            else -> selected + uri
        }
    }

    val filteredImages = remember(images, times, filter, timeFilter, picking, showAllUploadPaths) {
        if (picking && !showAllUploadPaths) {
            images
        } else {
            val now = System.currentTimeMillis()
            images.filter { matchesFilter(it, filter) && matchesTime(times[it], timeFilter, now) }
        }
    }

    confirmDelete?.let { targets ->
        DeleteConfirmDialog(
            targets = targets,
            onConfirm = {
                confirmDelete = null
                selected = selected - targets.toSet()
                onDelete(targets)
            },
            onDismiss = { confirmDelete = null },
        )
    }

    LaunchedEffect(images) {
        val allowed = images.toSet()
        selected = selected.filterTo( linkedSetOf() ) { it in allowed }
        if (previewIndex != null && filteredImages.isEmpty()) {
            previewIndex = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        Text(
            if (picking) "选择上传照片" else "照片",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        )

        if (picking) {
            UploadPathScopeHeader(
                watermarkedPathLabel = watermarkedPathLabel,
                showAllUploadPaths = showAllUploadPaths,
                onToggleShowAll = { checked ->
                    previewIndex = null
                    filter = GalleryFilter.All
                    onToggleShowAllUploadPaths(checked)
                },
            )
        }

        if (!picking || showAllUploadPaths) {
            FilterBar(
                current = filter,
                onSelect = {
                    filter = it
                    previewIndex = null
                },
            )
            ChipRow(
                items = TimeFilter.entries,
                current = timeFilter,
                label = { it.label },
                onSelect = {
                    timeFilter = it
                    previewIndex = null
                },
            )
        }

        if (!picking && previewIndex == null && filteredImages.isNotEmpty()) {
            val allSelected = filteredImages.all { it in selected }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = {
                    selected = if (allSelected) selected - filteredImages.toSet() else selected + filteredImages
                }) {
                    Text(if (allSelected) "取消全选" else "全选当前（${filteredImages.size}张）")
                }
                if (deleting) Text("正在删除…", color = Color(0xFFB7C8BF))
            }
        }

        if (selected.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { onBatch(filteredImages.filter { it in selected }.ifEmpty { images.filter { it in selected } }) }) {
                    Text(if (picking) "确认上传（${selected.size}张）" else "批量加水印（${selected.size}张）")
                }
                if (!picking) {
                    Button(
                        onClick = { confirmDelete = images.filter { it in selected } },
                        enabled = !deleting,
                        colors = ButtonDefaults.buttonColors(containerColor = DeleteRed),
                    ) { Text("删除（${selected.size}张）") }
                }
                OutlinedButton(onClick = { selected = emptySet() }) { Text("取消勾选") }
            }
        }

        if (previewIndex == null || filteredImages.isEmpty()) {
            if (!picking || showAllUploadPaths) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = onPick) { Text("从系统相册选择") }
                    if (!picking && selected.size == 1) {
                        Button(onClick = { onEdit(selected.first()) }) { Text("编辑选中照片") }
                    }
                }
            }
            if (filteredImages.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (picking && !showAllUploadPaths) {
                            "有水印图片路径下暂无照片，可勾选上方“全部图片”查看其他路径"
                        } else {
                            "暂无照片"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFB7C8BF),
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                val context = androidx.compose.ui.platform.LocalContext.current
                LazyVerticalGrid(columns = GridCells.Fixed(3)) {
                    items(filteredImages, key = { it.toString() }) { uri ->
                        Box(Modifier.size(120.dp)) {
                            AsyncImage(
                                model = remember(uri, loadVersion) {
                                    ImageRequest.Builder(context)
                                        .data(uri)
                                        .memoryCacheKey("${uri}#${loadVersion}")
                                        .diskCachePolicy(CachePolicy.DISABLED)
                                        .build()
                                },
                                contentDescription = "预览照片",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clickable {
                                    previewIndex = filteredImages.indexOf(uri).takeIf { it >= 0 }
                                },
                            )
                            Checkbox(
                                checked = uri in selected,
                                onCheckedChange = { checked ->
                                    toggle(uri, checked)
                                },
                                modifier = Modifier.align(Alignment.TopEnd),
                            )
                        }
                    }
                }
            }
        } else {
            val pagerState = rememberPagerState(
                initialPage = previewIndex!!.coerceIn(0, filteredImages.lastIndex),
                pageCount = { filteredImages.size },
            )
            val uri = filteredImages[pagerState.currentPage.coerceIn(0, filteredImages.lastIndex)]
            val context = androidx.compose.ui.platform.LocalContext.current
            Text(
                "${pagerState.currentPage.coerceIn(0, filteredImages.lastIndex) + 1} / ${filteredImages.size} · 左右滑动切换照片",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                    val pageUri = filteredImages[page]
                    AsyncImage(
                        model = remember(pageUri, loadVersion) {
                            ImageRequest.Builder(context)
                                .data(pageUri)
                                .memoryCacheKey("${pageUri}#${loadVersion}")
                                .diskCachePolicy(CachePolicy.DISABLED)
                                .build()
                        },
                        contentDescription = "照片预览",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Checkbox(
                    checked = uri in selected,
                    onCheckedChange = { checked ->
                        toggle(uri, checked)
                    },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
            Row(Modifier.fillMaxWidth().padding(8.dp)) {
                Button(onClick = { previewIndex = null }, modifier = Modifier.weight(1f).padding(4.dp)) {
                    Text(if (picking) "返回照片列表" else "返回列表")
                }
                if (!picking) {
                    Button(
                        onClick = { confirmDelete = listOf(uri) },
                        enabled = !deleting,
                        colors = ButtonDefaults.buttonColors(containerColor = DeleteRed),
                        modifier = Modifier.weight(1f).padding(4.dp),
                    ) { Text("删除") }
                }
                val pickSelected = picking && selected.isNotEmpty()
                Button(
                    onClick = {
                        if (pickSelected) {
                            onBatch(filteredImages.filter { it in selected }.ifEmpty { images.filter { it in selected } })
                        } else {
                            onEdit(uri)
                        }
                    },
                    modifier = Modifier.weight(1f).padding(4.dp),
                ) {
                    Text(
                        when {
                            pickSelected -> "上传已勾选（${selected.size}张）"
                            picking -> "上传这张照片"
                            else -> "编辑这张照片"
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun UploadPathScopeHeader(
    watermarkedPathLabel: String,
    showAllUploadPaths: Boolean,
    onToggleShowAll: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
        Text(
            text = if (showAllUploadPaths) {
                "当前范围：全部路径图片（含无水印原图与其他目录）"
            } else {
                "当前范围：仅显示有水印图片路径（${watermarkedPathLabel.ifBlank { "默认水印目录" }}）"
            },
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFB7C8BF),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleShowAll(!showAllUploadPaths) },
        ) {
            Checkbox(
                checked = showAllUploadPaths,
                onCheckedChange = onToggleShowAll,
            )
            Text(
                text = "全部图片（显示无水印原图及其他路径图片）",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private val DeleteRed = Color(0xFFC62828)

@Composable
private fun DeleteConfirmDialog(targets: List<Uri>, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val originals = targets.count { matchesFilter(it, GalleryFilter.Original) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除照片") },
        text = {
            Text(
                buildString {
                    append("确定删除 ${targets.size} 张照片？删除后无法恢复。")
                    if (originals > 0) append("\n\n其中 $originals 张是无水印原图，删除后对应的带水印照片将不能再“去水印”。")
                }
            )
        },
        confirmButton = {
            Button(onClick = onConfirm, colors = ButtonDefaults.buttonColors(containerColor = DeleteRed)) { Text("删除") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun FilterBar(current: GalleryFilter, onSelect: (GalleryFilter) -> Unit) {
    ChipRow(items = GalleryFilter.entries, current = current, label = { it.label }, onSelect = onSelect)
}

@Composable
private fun <T> ChipRow(items: List<T>, current: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { item ->
            val pad = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            if (item == current) {
                Button(onClick = { onSelect(item) }, contentPadding = pad) {
                    Text(label(item), style = MaterialTheme.typography.bodySmall)
                }
            } else {
                OutlinedButton(onClick = { onSelect(item) }, contentPadding = pad) {
                    Text(label(item), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun matchesFilter(uri: Uri, filter: GalleryFilter): Boolean {
    if (filter == GalleryFilter.All) return true
    val decoded = Uri.decode(uri.toString()).uppercase()
    return when (filter) {
        GalleryFilter.All -> true
        GalleryFilter.Watermarked -> decoded.contains("_WM")
        GalleryFilter.Original -> decoded.contains("_ORIGINAL")
        GalleryFilter.Edited -> decoded.contains("EDIT_") || decoded.contains("/EDITED/")
    }
}
