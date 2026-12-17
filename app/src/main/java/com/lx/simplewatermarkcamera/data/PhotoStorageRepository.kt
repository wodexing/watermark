package com.lx.simplewatermarkcamera.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.lx.simplewatermarkcamera.domain.LocationSnapshot
import com.lx.simplewatermarkcamera.domain.PhotoFileNameGenerator
import com.lx.simplewatermarkcamera.domain.StorageMode
import com.lx.simplewatermarkcamera.domain.StoragePathNormalizer
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.OutputStream
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

data class SavedPhotoResult(
    val watermarkedUri: Uri,
    val originalUri: Uri?,
    val watermarkedPathLabel: String = "",
    val originalPathLabel: String? = null,
    val fellBackToPrivate: Boolean = false,
)

data class DeleteOutcome(
    val deleted: Int,
    val failed: Int,
    val needsConsent: List<Uri>,
    val consentIntent: android.app.PendingIntent? = null,
)

data class StorageTarget(
    val mode: StorageMode,
    val customTreeUri: String?,
    val publicRelativePath: String,
    val privateFolder: String,
)

data class SaveOutcome(
    val uri: Uri,
    val pathLabel: String,
    val fellBackToPrivate: Boolean = false,
)

fun WatermarkConfig.watermarkedTarget(): StorageTarget = StorageTarget(
    mode = watermarkedStorageMode,
    customTreeUri = watermarkedCustomTreeUri,
    publicRelativePath = watermarkedPublicRelativePath,
    privateFolder = "Watermarked",
)

fun WatermarkConfig.originalTarget(): StorageTarget = StorageTarget(
    mode = originalStorageMode,
    customTreeUri = originalCustomTreeUri,
    publicRelativePath = originalPublicRelativePath,
    privateFolder = "Original",
)

fun WatermarkConfig.editedTarget(): StorageTarget = StorageTarget(
    mode = watermarkedStorageMode,
    customTreeUri = watermarkedCustomTreeUri,
    publicRelativePath = watermarkedPublicRelativePath,
    privateFolder = "Edited",
)

class PhotoStorageRepository(private val context: Context) {
    private val privateStore = PrivatePhotoStore(context)

    fun createTempCaptureFile(): File {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        return File(dir, PhotoFileNameGenerator.generate(Instant.now(), "TEMP"))
    }

    fun cleanupOldTempFiles(maxAgeMs: Long = 24 * 60 * 60 * 1000L) {
        val dir = File(context.cacheDir, "captures")
        if (!dir.isDirectory) return
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { file ->
            if (now - file.lastModified() > maxAgeMs) file.delete()
        }
    }

    fun saveJpeg(
        bytes: ByteArray,
        fileName: String,
        subFolder: String,
        locationForExif: LocationSnapshot? = null,
    ): Uri = saveToPrivate(fileName, subFolder, locationForExif, null) { it.write(bytes) }

    fun saveFileCopy(
        source: File,
        fileName: String,
        target: StorageTarget,
        locationForExif: LocationSnapshot? = null,
        photoId: String? = null,
    ): SaveOutcome = saveStream(fileName, target, locationForExif, photoId) { output ->
        source.inputStream().buffered(IO_BUFFER_SIZE).use { input ->
            input.copyTo(output, IO_BUFFER_SIZE)
        }
    }

    fun saveStream(
        fileName: String,
        target: StorageTarget,
        locationForExif: LocationSnapshot? = null,
        photoId: String? = null,
        write: (OutputStream) -> Unit,
    ): SaveOutcome {
        return when (target.mode) {
            StorageMode.AppPrivate -> SaveOutcome(
                uri = saveToPrivate(fileName, target.privateFolder, locationForExif, photoId, write),
                pathLabel = describePrivate(target.privateFolder),
            )
            StorageMode.PublicGallery -> try {
                val normalized = normalizedPublicPath(target)
                val uri = saveToMediaStore(fileName, normalized, locationForExif, photoId, write)
                SaveOutcome(uri = uri, pathLabel = "系统相册 / $normalized")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                SaveOutcome(
                    uri = saveToPrivate(fileName, target.privateFolder, locationForExif, photoId, write),
                    pathLabel = describePrivate(target.privateFolder),
                    fellBackToPrivate = true,
                )
            }
            StorageMode.CustomFolder -> try {
                val treeUriString = requireNotNull(target.customTreeUri?.takeIf { it.isNotBlank() })
                val uri = saveToDocumentTree(fileName, Uri.parse(treeUriString), locationForExif, photoId, write)
                SaveOutcome(uri = uri, pathLabel = describeCustomTree(treeUriString))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                SaveOutcome(
                    uri = saveToPrivate(fileName, target.privateFolder, locationForExif, photoId, write),
                    pathLabel = describePrivate(target.privateFolder),
                    fellBackToPrivate = true,
                )
            }
        }
    }

    fun overwriteStream(
        targetUri: Uri,
        locationForExif: LocationSnapshot? = null,
        photoId: String? = null,
        write: (OutputStream) -> Unit,
    ): Boolean {
        val privateFile = runCatching { privateStore.fileFor(targetUri) }.getOrNull()
        if (privateFile != null && privateFile.parentFile != null) {
            val pending = File(privateFile.parentFile, "${java.util.UUID.randomUUID()}.pending")
            return try {
                pending.outputStream().buffered(IO_BUFFER_SIZE).use(write)
                if (!pending.renameTo(privateFile)) {
                    privateFile.outputStream().buffered(IO_BUFFER_SIZE).use { out ->
                        pending.inputStream().buffered(IO_BUFFER_SIZE).use { it.copyTo(out, IO_BUFFER_SIZE) }
                    }
                }
                writeExifToFile(privateFile, locationForExif, photoId)
                true
            } catch (_: Exception) {
                false
            } finally {
                pending.delete()
            }
        }
        return runCatching {
            val stream = requireNotNull(context.contentResolver.openOutputStream(targetUri, "wt"))
            stream.buffered(IO_BUFFER_SIZE).use(write)
            writeExifToUri(targetUri, locationForExif, photoId)
            true
        }.getOrDefault(false)
    }

    fun readPhotoId(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val unique = ExifInterface(stream).getAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID)?.trim()
            if (unique != null && unique.startsWith(PHOTO_ID_PREFIX)) {
                unique.removePrefix(PHOTO_ID_PREFIX).takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
    }.getOrNull()

    fun describeTarget(target: StorageTarget): String = when (target.mode) {
        StorageMode.AppPrivate -> describePrivate(target.privateFolder)
        StorageMode.PublicGallery -> "系统相册 / ${normalizedPublicPath(target)}"
        StorageMode.CustomFolder -> describeCustomTree(target.customTreeUri)
    }

    fun hasPersistedTreePermission(treeUriString: String?): Boolean {
        val uri = treeUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
    }

    fun deletePhotos(uris: List<Uri>): DeleteOutcome {
        var deleted = 0
        var failed = 0
        val needsConsent = mutableListOf<Uri>()
        var consentIntent: android.app.PendingIntent? = null
        val metadata = PhotoEditMetadataStore(context)
        uris.distinct().forEach { uri ->
            val result = runCatching { deleteOne(uri) }
            val error = result.exceptionOrNull()
            when {
                result.getOrDefault(false) -> { deleted++; metadata.forget(uri) }
                error is SecurityException && uri.authority == MediaStore.AUTHORITY -> {
                    needsConsent += uri
                    if (consentIntent == null && error is android.app.RecoverableSecurityException) {
                        consentIntent = error.userAction.actionIntent
                    }
                }
                else -> failed++
            }
        }
        return DeleteOutcome(deleted, failed, needsConsent, consentIntent)
    }

    private fun deleteOne(uri: Uri): Boolean {
        privateStore.fileFor(uri)?.let { return it.delete() || !it.exists() }
        if (DocumentsContract.isDocumentUri(context, uri)) {
            return DocumentsContract.deleteDocument(context.contentResolver, uri)
        }
        return context.contentResolver.delete(uri, null, null) > 0
    }

    fun listAllPhotos(config: WatermarkConfig): List<Uri> = listAllPhotoEntries(config).map { it.first }

    fun listAllPhotoEntries(config: WatermarkConfig): List<Pair<Uri, Long>> {
        val entries = mutableListOf<Pair<Uri, Long>>()
        entries += privateStore.listWithTimestamp()
        entries += queryMediaStorePhotos(
            prefixes = listOf(
                "Pictures/简易水印相机/",
                "${StoragePathNormalizer.normalizePublicRelativePath(config.watermarkedPublicRelativePath, WatermarkConfig.DEFAULT_WATERMARKED_PUBLIC_PATH)}/",
                "${StoragePathNormalizer.normalizePublicRelativePath(config.originalPublicRelativePath, WatermarkConfig.DEFAULT_ORIGINAL_PUBLIC_PATH)}/",
            ).distinct(),
            excludeOriginals = false,
        )
        listOfNotNull(config.watermarkedCustomTreeUri, config.originalCustomTreeUri)
            .filter { it.isNotBlank() }
            .distinct()
            .forEach { treeStr -> entries += queryTreePhotos(Uri.parse(treeStr), excludeOriginals = false) }
        return deduplicateEntries(entries)
    }

    fun listWatermarkedPathPhotos(config: WatermarkConfig): List<Uri> =
        listWatermarkedPathPhotoEntries(config).map { it.first }

    fun listWatermarkedPathPhotoEntries(config: WatermarkConfig): List<Pair<Uri, Long>> {
        val entries: List<Pair<Uri, Long>> = when (config.watermarkedStorageMode) {
            StorageMode.AppPrivate -> privateStore.listFoldersWithTimestamp(setOf("Watermarked", "Edited"))
            StorageMode.PublicGallery -> {
                val wmPrefix = "${normalizedPublicPath(config.watermarkedTarget())}/"
                queryMediaStorePhotos(prefixes = listOf(wmPrefix), excludeOriginals = true)
            }
            StorageMode.CustomFolder -> {
                val treeStr = config.watermarkedCustomTreeUri?.takeIf {
                    it.isNotBlank() && hasPersistedTreePermission(it)
                }
                if (treeStr != null) {
                    queryTreePhotos(Uri.parse(treeStr), excludeOriginals = true)
                } else {
                    privateStore.listFoldersWithTimestamp(setOf("Watermarked", "Edited"))
                }
            }
        }
        return deduplicateEntries(entries)
    }

    private fun deduplicateEntries(entries: List<Pair<Uri, Long>>): List<Pair<Uri, Long>> {
        val seen = HashSet<String>(entries.size)
        return entries
            .sortedByDescending { it.second }
            .filter { seen.add(it.first.toString()) }
    }

    fun findOriginal(uri: Uri, config: WatermarkConfig, record: PhotoEditRecord? = null): Uri? {
        record?.originalUri
            ?.let(Uri::parse)
            ?.takeIf(::isReadableUri)
            ?.let { return it }

        PhotoEditMetadataStore(context).read(uri)?.originalUri
            ?.let(Uri::parse)
            ?.takeIf(::isReadableUri)
            ?.let { return it }

        val displayName = resolveDisplayName(uri)
        val candidates = buildList {
            record?.originalFileName?.takeIf { it.isNotBlank() }?.let(::add)
            displayName?.let(PrivatePhotoStore::toOriginalName)?.let(::add)
        }.distinct()

        for (originalName in candidates) {
            findOriginalByFileName(originalName, config)?.let { return it }
        }
        return null
    }

    private fun findOriginalByFileName(originalName: String, config: WatermarkConfig): Uri? {
        privateStore.findByName("Original", originalName)?.let { return it }
        val treeUris = buildList {
            config.originalCustomTreeUri?.takeIf { it.isNotBlank() }?.let(::add)
            config.watermarkedCustomTreeUri?.takeIf { it.isNotBlank() }?.let(::add)
            context.contentResolver.persistedUriPermissions
                .filter { it.isReadPermission }
                .forEach { add(it.uri.toString()) }
        }.distinct()
        for (treeStr in treeUris) {
            findInDocumentTree(Uri.parse(treeStr), originalName)?.let { return it }
        }
        return findInMediaStoreByName(originalName)
    }

    private fun saveToPrivate(
        fileName: String,
        folder: String,
        locationForExif: LocationSnapshot?,
        photoId: String?,
        write: (OutputStream) -> Unit,
    ): Uri = privateStore.save(
        fileName = fileName,
        folder = folder,
        afterFileSaved = { file -> writeExifToFile(file, locationForExif, photoId) },
        write = write,
    )

    private fun saveToMediaStore(
        fileName: String,
        relativePath: String,
        locationForExif: LocationSnapshot?,
        photoId: String?,
        write: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) {
            "无法创建系统相册文件"
        }
        try {
            val stream = requireNotNull(resolver.openOutputStream(uri)) { "无法写入系统相册文件" }
            stream.buffered(IO_BUFFER_SIZE).use(write)
            writeExifToUri(uri, locationForExif, photoId)
            val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, publish, null, null)
            return uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    private fun saveToDocumentTree(
        fileName: String,
        treeUri: Uri,
        locationForExif: LocationSnapshot?,
        photoId: String?,
        write: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val docUri = requireNotNull(
            DocumentsContract.createDocument(resolver, parentDoc, "image/jpeg", fileName)
        ) { "无法在所选目录创建照片" }
        try {
            val stream = requireNotNull(resolver.openOutputStream(docUri, "w")) { "无法写入所选目录" }
            stream.buffered(IO_BUFFER_SIZE).use(write)
            writeExifToUri(docUri, locationForExif, photoId)
            return docUri
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, docUri) }
            throw error
        }
    }

    private fun writeExifToFile(file: File, location: LocationSnapshot?, photoId: String?) {
        if (location == null && photoId.isNullOrBlank()) return
        runCatching {
            ExifInterface(file.absolutePath).apply {
                location?.let { setGpsInfo(it) }
                photoId?.takeIf { it.isNotBlank() }?.let {
                    setAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID, "$PHOTO_ID_PREFIX$it")
                }
                saveAttributes()
            }
        }
    }

    private fun writeExifToUri(uri: Uri, location: LocationSnapshot?, photoId: String?) {
        if (location == null && photoId.isNullOrBlank()) return
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                ExifInterface(pfd.fileDescriptor).apply {
                    location?.let { setGpsInfo(it) }
                    photoId?.takeIf { it.isNotBlank() }?.let {
                        setAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID, "$PHOTO_ID_PREFIX$it")
                    }
                    saveAttributes()
                }
            }
        }
    }

    private fun queryMediaStorePhotos(
        prefixes: List<String>,
        excludeOriginals: Boolean,
    ): List<Pair<Uri, Long>> = runCatching {
        if (prefixes.isEmpty()) return@runCatching emptyList()
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val where = prefixes.joinToString(" OR ") { "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?" }
        val args = prefixes.map { "$it%" }.toTypedArray()
        val columns = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DISPLAY_NAME,
        )
        val items = mutableListOf<Pair<Uri, Long>>()
        context.contentResolver.query(
            collection,
            columns,
            where,
            args,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val name = cursor.getString(nameIdx).orEmpty()
                if (excludeOriginals && StoragePathNormalizer.isOriginalPhotoName(name)) continue
                val itemUri = Uri.withAppendedPath(collection, cursor.getLong(idIdx).toString())
                items += itemUri to (cursor.getLong(dateIdx) * 1000L)
            }
        }
        items
    }.getOrDefault(emptyList())

    private fun queryTreePhotos(
        treeUri: Uri,
        excludeOriginals: Boolean,
    ): List<Pair<Uri, Long>> = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val items = mutableListOf<Pair<Uri, Long>>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0) ?: continue
                val name = cursor.getString(1).orEmpty()
                if (excludeOriginals && StoragePathNormalizer.isOriginalPhotoName(name)) continue
                val mime = cursor.getString(2).orEmpty()
                if (mime == "image/jpeg" || name.endsWith(".jpg", ignoreCase = true) || name.endsWith(".jpeg", ignoreCase = true)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val modified = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    items += docUri to modified
                }
            }
        }
        items
    }.getOrDefault(emptyList())

    private fun findInDocumentTree(treeUri: Uri, targetName: String): Uri? = runCatching {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0) ?: continue
                val name = cursor.getString(1).orEmpty()
                if (name.equals(targetName, ignoreCase = true)) {
                    return@runCatching DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
            }
        }
        null
    }.getOrNull()

    private fun findInMediaStoreByName(targetName: String): Uri? = runCatching {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DISPLAY_NAME}=?",
            arrayOf(targetName),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) Uri.withAppendedPath(collection, cursor.getLong(0).toString()) else null
        }
    }.getOrNull()

    fun resolveDisplayName(uri: Uri): String? {
        runCatching { privateStore.fileFor(uri)?.name }.getOrNull()?.let { return it }
        val direct = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        if (direct != null && StoragePathNormalizer.isOriginalPhotoName(direct)) return direct
        if (direct != null && PrivatePhotoStore.toOriginalName(direct) != null) return direct
        val idCandidate = uri.lastPathSegment?.toLongOrNull()
        if (idCandidate != null) {
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val mediaName = runCatching {
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
                    "${MediaStore.Images.Media._ID}=?",
                    arrayOf(idCandidate.toString()),
                    null,
                )?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            if (!mediaName.isNullOrBlank()) return mediaName
        }
        return direct
    }

    private fun isReadableUri(uri: Uri): Boolean = runCatching {
        val privateFile = privateStore.fileFor(uri)
        if (privateFile != null) return@runCatching privateFile.isFile
        context.contentResolver.openInputStream(uri)?.use { true } ?: false
    }.getOrDefault(false)

    private fun normalizedPublicPath(target: StorageTarget): String {
        val fallback = if (target.privateFolder == "Original") {
            WatermarkConfig.DEFAULT_ORIGINAL_PUBLIC_PATH
        } else {
            WatermarkConfig.DEFAULT_WATERMARKED_PUBLIC_PATH
        }
        return StoragePathNormalizer.normalizePublicRelativePath(target.publicRelativePath, fallback)
    }

    private fun describePrivate(folder: String): String = "APP 私有目录 / $folder（相册隐藏）"

    private fun describeCustomTree(treeUriString: String?): String {
        if (treeUriString.isNullOrBlank()) return "未选择文件夹（自动回退私有目录）"
        val formatted = runCatching {
            val uri = Uri.parse(treeUriString)
            StoragePathNormalizer.formatTreeDocumentId(DocumentsContract.getTreeDocumentId(uri))
        }.getOrNull()
        val label = formatted ?: treeUriString
        return if (hasPersistedTreePermission(treeUriString)) {
            "自定义目录 / $label"
        } else {
            "自定义目录（授权失效，需重选） / $label"
        }
    }

    companion object {
        private const val IO_BUFFER_SIZE = 64 * 1024
        private const val PHOTO_ID_PREFIX = "SWC:"

        fun ExifInterface.setGpsInfo(location: LocationSnapshot) {
            val lat = location.latitude
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, decToDms(abs(lat)))
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (lat >= 0) "N" else "S")

            val lon = location.longitude
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, decToDms(abs(lon)))
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (lon >= 0) "E" else "W")

            location.altitudeMeters?.let { altitude ->
                val altRef = if (altitude >= 0) "0" else "1"
                val altRatio = "${(abs(altitude) * 1000).toInt()}/1000"
                setAttribute(ExifInterface.TAG_GPS_ALTITUDE, altRatio)
                setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, altRef)
            }
        }

        fun decToDms(decimal: Double): String {
            val deg = decimal.toInt()
            val minFull = (decimal - deg) * 60
            val min = minFull.toInt()
            val sec = ((minFull - min) * 60 * 1000).roundToInt()
            return "$deg/1,$min/1,$sec/1000"
        }
    }
}
