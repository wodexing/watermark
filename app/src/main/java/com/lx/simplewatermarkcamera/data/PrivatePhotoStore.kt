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

    fun save(
        fileName: String,
        folder: String,
        afterFileSaved: ((File) -> Unit)? = null,
        write: (OutputStream) -> Unit,
    ): Uri {
        require(folder in ALLOWED_FOLDERS)
        require(File(fileName).name == fileName && fileName.endsWith(".jpg", ignoreCase = true))
        val directory = File(root, folder)
        check(directory.isDirectory || directory.mkdirs()) { "无法创建照片目录" }
        val target = uniqueTarget(directory, fileName)
        val pending = File(directory, "${UUID.randomUUID()}.pending")
        try {
            pending.outputStream().buffered(IO_BUFFER_SIZE).use(write)
            check(pending.renameTo(target)) { "无法保存照片" }
            afterFileSaved?.invoke(target)
            return uriFor(target)
        } finally {
            pending.delete()
        }
    }

    fun list(): List<Uri> = listWithTimestamp().map { it.first }

    fun listWithTimestamp(): List<Pair<Uri, Long>> = listFoldersWithTimestamp(ALLOWED_FOLDERS)

    fun listFoldersWithTimestamp(folders: Set<String>): List<Pair<Uri, Long>> {
        if (!root.isDirectory) return emptyList()
        return folders
            .filter { it in ALLOWED_FOLDERS }
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir ->
                dir.walkTopDown()
                    .filter { it.isFile && it.extension.equals("jpg", ignoreCase = true) }
                    .map { uriFor(it) to it.lastModified() }
                    .toList()
            }
            .sortedByDescending { it.second }
    }

    fun fileFor(uri: Uri): File? {
        if (uri.authority != authority || uri.pathSegments.firstOrNull() != "photos") return null
        val file = File(root, uri.pathSegments.drop(1).joinToString("/")).canonicalFile
        require(file.path.startsWith(root.canonicalPath + File.separator))
        return file
    }

    fun findByName(folder: String, fileName: String): Uri? {
        if (folder !in ALLOWED_FOLDERS) return null
        val target = File(File(root, folder), fileName)
        return target.takeIf { it.isFile }?.let(::uriFor)
    }

    fun originalFor(uri: Uri): Uri? {
        val file = fileFor(uri) ?: return null
        val originalName = toOriginalName(file.name) ?: return null
        return findByName("Original", originalName)
    }

    private fun uniqueTarget(directory: File, fileName: String): File {
        val initial = File(directory, fileName)
        if (!initial.exists()) return initial
        val stem = fileName.removeSuffix(".jpg").removeSuffix(".JPG")
        var index = 1
        while (true) {
            val candidate = File(directory, "${stem}_$index.jpg")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    private fun uriFor(file: File): Uri = FileProvider.getUriForFile(context, authority, file)

    companion object {
        private const val IO_BUFFER_SIZE = 64 * 1024
        private val ALLOWED_FOLDERS = setOf("Original", "Watermarked", "Edited")

        internal fun toOriginalName(watermarkedName: String): String? {
            val match = Regex("^(.+)_WM(?:\\s*\\(\\d+\\)|_\\d+)?\\.jpg$", RegexOption.IGNORE_CASE)
                .matchEntire(watermarkedName) ?: return null
            return "${match.groupValues[1]}_ORIGINAL.jpg"
        }
    }
}
