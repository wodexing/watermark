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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import com.lx.simplewatermarkcamera.data.PhotoStorageRepository
import com.lx.simplewatermarkcamera.data.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class GalleryFilter(val label: String) {
    All("全部"),
    Watermarked("带水印"),
    Original("无水印"),
    Edited("已编辑"),
}

class PhotoGalleryActivity : ComponentActivity() {
    private var images by mutableStateOf<List<Uri>>(emptyList())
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
                        onPick = { picked.launch("image/*") },
                        onEdit = ::openEditor,
                        onBatch = ::openBatch,
                        picking = intent.getBooleanExtra("pick_for_upload", false),
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            images = withContext(Dispatchers.IO) {
                val config = SettingsRepository(this@PhotoGalleryActivity).currentConfig()
                PhotoStorageRepository(this@PhotoGalleryActivity).listAllPhotos(config)
            }
        }
    }

    private fun openEditor(uri: Uri) {
        if (intent.getBooleanExtra("pick_for_upload", false)) {
            openBatch(listOf(uri))
            return
        }
        startActivity(Intent(this, PhotoEditorActivity::class.java).putExtra("photo_uri", uri.toString()))
    }

    private fun openBatch(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (intent.getBooleanExtra("pick_for_upload", false)) {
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
    onPick: () -> Unit,
    onEdit: (Uri) -> Unit,
    onBatch: (List<Uri>) -> Unit,
    picking: Boolean,
) {
    var filter by remember { mutableStateOf(GalleryFilter.All) }
    var previewIndex by remember { mutableStateOf<Int?>(null) }
    var selected by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    val filteredImages = remember(images, filter) {
        images.filter { matchesFilter(it, filter) }
    }

    Column(Modifier.fillMaxSize()) {
        Text("照片", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))
        FilterBar(
            current = filter,
            onSelect = {
                filter = it
                previewIndex = null
            },
        )
        if (selected.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = { onBatch(images.filter { it in selected }) }) {
                    Text(if (picking) "确认上传（${selected.size}张）" else "批量加水印（${selected.size}张）")
                }
                OutlinedButton(onClick = { selected = emptySet() }) { Text("取消勾选") }
            }
        }
        if (previewIndex == null || filteredImages.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onPick) { Text("从系统相册选择") }
                if (!picking && selected.size == 1) {
                    Button(onClick = { onEdit(selected.first()) }) { Text("编辑选中照片") }
                }
            }
            LazyVerticalGrid(columns = GridCells.Fixed(3)) {
                items(filteredImages, key = { it.toString() }) { uri ->
                    Box(Modifier.size(120.dp)) {
                        AsyncImage(
                            model = uri,
                            contentDescription = "预览照片",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clickable {
                                previewIndex = filteredImages.indexOf(uri).takeIf { it >= 0 }
                            },
                        )
                        Checkbox(
                            checked = uri in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + uri else selected - uri
                            },
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                    }
                }
            }
        } else {
            val pagerState = rememberPagerState(
                initialPage = previewIndex!!.coerceIn(0, filteredImages.lastIndex),
                pageCount = { filteredImages.size },
            )
            val uri = filteredImages[pagerState.currentPage]
            Text(
                "${pagerState.currentPage + 1} / ${filteredImages.size} · 左右滑动切换照片",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                    AsyncImage(
                        model = filteredImages[page],
                        contentDescription = "照片预览",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Checkbox(
                    checked = uri in selected,
                    onCheckedChange = { checked ->
                        selected = if (checked) selected + uri else selected - uri
                    },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
            Row(Modifier.fillMaxWidth().padding(8.dp)) {
                Button(onClick = { previewIndex = null }, modifier = Modifier.weight(1f).padding(4.dp)) {
                    Text("返回照片列表")
                }
                Button(onClick = { onEdit(uri) }, modifier = Modifier.weight(1f).padding(4.dp)) {
                    Text(if (picking) "选择这张照片" else "编辑这张照片")
                }
            }
        }
    }
}

@Composable
private fun FilterBar(current: GalleryFilter, onSelect: (GalleryFilter) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        GalleryFilter.entries.forEach { item ->
            val pad = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            if (item == current) {
                Button(onClick = { onSelect(item) }, contentPadding = pad) {
                    Text(item.label, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                OutlinedButton(onClick = { onSelect(item) }, contentPadding = pad) {
                    Text(item.label, style = MaterialTheme.typography.bodySmall)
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
