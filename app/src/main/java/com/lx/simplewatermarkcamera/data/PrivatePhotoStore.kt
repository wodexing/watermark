package com.lx.simplewatermarkcamera.data

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.util.UUID

class PrivatePhotoStore(private val context: Context) {
    private val root get() = File(context.filesDir, "photos")
    private val authority get() = "${context.packageName}.photos"

    fun save(fileName: String, folder: String, write: (OutputStream) -> Unit): Uri {
        require(folder in listOf("Original", "Watermarked", "Edited"))
        require(File(fileName).name == fileName && fileName.endsWith(".jpg"))
        val directory = File(root, folder)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建照片目录" }
        val target = File(directory, fileName)
        check(!target.exists()) { "照片文件已存在" }
        val pending = File(directory, "${UUID.randomUUID()}.pending")
        try {
            pending.outputStream().use(write)
            check(pending.renameTo(target)) { "无法保存照片" }
            return uriFor(target)
        } finally { pending.delete() }
    }

    fun list(): List<Uri> = root.walkTopDown()
        .filter { it.isFile && it.extension.equals("jpg", true) }
        .sortedByDescending { it.lastModified() }
        .map(::uriFor).toList()

    fun fileFor(uri: Uri): File? {
        if (uri.authority != authority || uri.pathSegments.firstOrNull() != "photos") return null
        val file = File(root, uri.pathSegments.drop(1).joinToString("/")).canonicalFile
        require(file.path.startsWith(root.canonicalPath + File.separator))
        return file
    }

    fun originalFor(uri: Uri): Uri? {
        val file = fileFor(uri) ?: return null
        if (!file.name.endsWith("_WM.jpg")) return null
        val original = File(root, "Original/${file.name.removeSuffix("_WM.jpg")}_ORIGINAL.jpg")
        return original.takeIf { it.isFile }?.let(::uriFor)
    }

    private fun uriFor(file: File) = FileProvider.getUriForFile(context, authority, file)
}
