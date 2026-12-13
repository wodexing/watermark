package com.lx.simplewatermarkcamera.feature.preview

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

class PhotoGalleryActivity : ComponentActivity() {
    private var images by mutableStateOf<List<Uri>>(emptyList())
    private val picked = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.size == 1) openEditor(uris.first()) else if (uris.isNotEmpty()) openBatch(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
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

    override fun onResume() {
        super.onResume()
        images = ownImages()
    }

    private fun openEditor(uri: Uri) {
        if (intent.getBooleanExtra("pick_for_upload", false)) { openBatch(listOf(uri)); return }
        startActivity(Intent(this, PhotoEditorActivity::class.java).putExtra("photo_uri", uri.toString()))
    }

    private fun openBatch(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (intent.getBooleanExtra("pick_for_upload", false)) {
            setResult(RESULT_OK, Intent().putStringArrayListExtra("photo_uris", ArrayList(uris.map(Uri::toString))))
            finish()
            return
        }
        startActivity(Intent(this, PhotoEditorActivity::class.java)
            .putExtra("photo_uri", uris.first().toString())
            .putStringArrayListExtra("photo_uris", ArrayList(uris.map(Uri::toString))))
    }

    private fun ownImages(): List<Uri> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val result = com.lx.simplewatermarkcamera.data.PrivatePhotoStore(this).list().toMutableList()
        val columns = arrayOf(MediaStore.Images.Media._ID)
        val filter = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        contentResolver.query(collection, columns, filter, arrayOf("Pictures/简易水印相机/%"),
            "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { cursor ->
            val id = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            while (cursor.moveToNext()) result += Uri.withAppendedPath(collection, cursor.getLong(id).toString())
        }
        return result
    }
}

@Composable
private fun Gallery(images: List<Uri>, onPick: () -> Unit, onEdit: (Uri) -> Unit, onBatch: (List<Uri>) -> Unit, picking: Boolean) {
    var previewIndex by remember { mutableStateOf<Int?>(null) }
    var selected by remember { mutableStateOf<Set<Uri>>(emptySet()) }
    Column(Modifier.fillMaxSize()) {
        Text("照片", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))
        if (selected.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Button(onClick = { onBatch(images.filter { it in selected }) }) { Text(if (picking) "确认上传（${selected.size}张）" else "批量加水印（${selected.size}张）") }
            Button(onClick = { selected = emptySet() }) { Text("取消勾选") }
        }
        if (previewIndex == null || images.isEmpty()) {
            Button(onClick = onPick, modifier = Modifier.padding(horizontal = 16.dp)) { Text("从相册选择") }
            if (!picking && selected.size == 1) Button(onClick = { onEdit(selected.first()) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("编辑选中的照片")
            }
            LazyVerticalGrid(columns = GridCells.Fixed(3)) {
                items(images) { uri ->
                    Box(Modifier.size(120.dp)) {
                        AsyncImage(model = uri, contentDescription = "预览照片", contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clickable { previewIndex = images.indexOf(uri) })
                        Checkbox(checked = uri in selected, onCheckedChange = { checked ->
                            selected = if (checked) selected + uri else selected - uri
                        }, modifier = Modifier.align(Alignment.TopEnd))
                    }
                }
            }
        } else {
            val pagerState = rememberPagerState(initialPage = previewIndex!!.coerceIn(0, images.lastIndex),
                pageCount = { images.size })
            val uri = images[pagerState.currentPage]
            Text("${pagerState.currentPage + 1} / ${images.size} · 左右滑动切换照片",
                modifier = Modifier.padding(horizontal = 16.dp))
            Box(Modifier.fillMaxWidth().weight(1f)) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                    AsyncImage(model = images[page], contentDescription = "照片预览", contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize())
                }
                Checkbox(checked = uri in selected, onCheckedChange = { checked ->
                    selected = if (checked) selected + uri else selected - uri
                }, modifier = Modifier.align(Alignment.TopEnd))
            }
            Row(Modifier.fillMaxWidth().padding(8.dp)) {
                Button(onClick = { previewIndex = null }, modifier = Modifier.weight(1f).padding(4.dp)) { Text("返回照片列表") }
                Button(onClick = { onEdit(uri) }, modifier = Modifier.weight(1f).padding(4.dp)) { Text(if (picking) "选择这张照片" else "编辑这张照片") }
            }
        }
    }
}
