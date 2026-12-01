package com.airlink.transfer.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class StoredFileItem(
    val id: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val dateModifiedSec: Long,
    val contentUri: Uri? = null,
    val localFile: File? = null
)

data class MediaItem(
    val id: Long,
    val name: String,
    val size: Long,
    val mimeType: String,
    val dateModifiedSec: Long
)

data class InstalledAppItem(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val apkSizeBytes: Long,
    val isSystemApp: Boolean
)

object MediaStorageHelper {

    private const val FOLDER_NAME = "AirLink"

    fun saveUploadedFile(
        context: Context,
        originalName: String,
        mimeType: String?,
        input: InputStream
    ): Long {
        val safeName = sanitizeFileName(originalName.ifBlank { "upload_${System.currentTimeMillis()}.bin" })
        val resolvedMime = mimeType ?: "application/octet-stream"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER_NAME"
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }.getOrNull()
            if (uri != null) {
                try {
                    val outStream = resolver.openOutputStream(uri)
                        ?: throw java.io.IOException("Failed to open MediaStore output stream")
                    val total = outStream.use { out -> input.copyTo(out) }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    return total
                } catch (err: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw err
                }
            }
        }

        val dir = getFallbackFolder(context)
        val target = uniqueFile(dir, safeName)
        return try {
            target.outputStream().buffered().use { out ->
                input.copyTo(out)
            }
        } catch (err: Throwable) {
            runCatching { if (target.exists()) target.delete() }
            throw err
        }
    }

    fun listAirLinkFiles(context: Context): List<StoredFileItem> {
        val items = mutableListOf<StoredFileItem>()
        val seenNames = mutableSetOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.MIME_TYPE,
                MediaStore.Downloads.DATE_MODIFIED,
                MediaStore.Downloads.RELATIVE_PATH
            )
            val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
            val selectionArgs = arrayOf("%$FOLDER_NAME%")
            val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"

            try {
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.MIME_TYPE)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DATE_MODIFIED)

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: continue
                        val size = cursor.getLong(sizeCol)
                        val mime = cursor.getString(mimeCol) ?: "application/octet-stream"
                        val date = cursor.getLong(dateCol)
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            id
                        )
                        seenNames.add(name)
                        items.add(
                            StoredFileItem(
                                id = "ms:$id",
                                name = name,
                                size = size,
                                mimeType = mime,
                                dateModifiedSec = date,
                                contentUri = uri
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                // Ignore query restrictions on unsupported devices
            }
        }

        val fallbackDir = getFallbackFolder(context)
        fallbackDir.listFiles()
            ?.filter { it.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { file ->
                if (!seenNames.contains(file.name)) {
                    items.add(
                        StoredFileItem(
                            id = "file:${file.name}",
                            name = file.name,
                            size = file.length(),
                            mimeType = "application/octet-stream",
                            dateModifiedSec = file.lastModified() / 1000L,
                            localFile = file
                        )
                    )
                }
            }

        return items.sortedByDescending { it.dateModifiedSec }
    }

    fun listByCategory(context: Context, category: String): List<StoredFileItem> {
        return when (category.lowercase()) {
            "airlink", "downloads" -> listAirLinkFiles(context)
            "images", "image", "photos" -> listMedia(context, "image").map {
                StoredFileItem(
                    id = "media:image:${it.id}",
                    name = it.name,
                    size = it.size,
                    mimeType = it.mimeType,
                    dateModifiedSec = it.dateModifiedSec,
                    contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.id)
                )
            }
            "videos", "video" -> listMedia(context, "video").map {
                StoredFileItem(
                    id = "media:video:${it.id}",
                    name = it.name,
                    size = it.size,
                    mimeType = it.mimeType,
                    dateModifiedSec = it.dateModifiedSec,
                    contentUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it.id)
                )
            }
            "audio", "music" -> listMedia(context, "audio").map {
                StoredFileItem(
                    id = "media:audio:${it.id}",
                    name = it.name,
                    size = it.size,
                    mimeType = it.mimeType,
                    dateModifiedSec = it.dateModifiedSec,
                    contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, it.id)
                )
            }
            "documents", "docs" -> listDocuments(context)
            else -> listAirLinkFiles(context)
        }
    }

    fun listDocuments(context: Context, limit: Int = 100): List<StoredFileItem> {
        val docs = mutableListOf<StoredFileItem>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return listAirLinkFiles(context).filter {
                val n = it.name.lowercase()
                n.endsWith(".pdf") || n.endsWith(".txt") || n.endsWith(".doc") ||
                    n.endsWith(".docx") || n.endsWith(".csv") || n.endsWith(".xlsx")
            }
        }
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        val selection = "${MediaStore.Files.FileColumns.MIME_TYPE} IN (?, ?, ?, ?, ?)"
        val selectionArgs = arrayOf(
            "application/pdf",
            "text/plain",
            "text/csv",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"

        try {
            context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)

                while (cursor.moveToNext() && docs.size < limit) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    docs.add(
                        StoredFileItem(
                            id = "doc:$id",
                            name = name,
                            size = cursor.getLong(sizeCol),
                            mimeType = cursor.getString(mimeCol) ?: "application/octet-stream",
                            dateModifiedSec = cursor.getLong(dateCol),
                            contentUri = ContentUris.withAppendedId(uri, id)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            // Respect scoped storage boundaries cleanly
        }
        return docs
    }

    fun openAnyFileStream(context: Context, idOrName: String): Pair<StoredFileItem, InputStream>? {
        if (idOrName.startsWith("media:")) {
            val parts = idOrName.split(":")
            if (parts.size == 3) {
                val type = parts[1]
                val mediaId = parts[2].toLongOrNull() ?: return null
                val opened = openMediaStream(context, type, mediaId) ?: return null
                val (name, mime, stream) = opened
                val item = StoredFileItem(
                    id = idOrName,
                    name = name,
                    size = 0L,
                    mimeType = mime,
                    dateModifiedSec = System.currentTimeMillis() / 1000L
                )
                return item to stream
            }
        }
        if (idOrName.startsWith("doc:") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val docId = idOrName.removePrefix("doc:").toLongOrNull() ?: return null
            val uri = ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), docId)
            val stream = context.contentResolver.openInputStream(uri) ?: return null
            val item = StoredFileItem(
                id = idOrName,
                name = "document_$docId",
                size = 0L,
                mimeType = "application/octet-stream",
                dateModifiedSec = System.currentTimeMillis() / 1000L,
                contentUri = uri
            )
            return item to stream
        }
        return openAirLinkFileStream(context, idOrName)
    }

    fun openAirLinkFileStream(context: Context, idOrName: String): Pair<StoredFileItem, InputStream>? {
        val all = listAirLinkFiles(context)
        val item = all.firstOrNull { it.id == idOrName || it.name == idOrName } ?: return null
        val stream = when {
            item.contentUri != null -> context.contentResolver.openInputStream(item.contentUri)
            item.localFile != null && item.localFile.exists() -> item.localFile.inputStream()
            else -> null
        } ?: return null
        return item to stream
    }

    fun renameAirLinkFile(context: Context, idOrName: String, requestedNewName: String): Boolean {
        val safeNew = sanitizeFileName(requestedNewName)
        if (safeNew.isBlank()) return false
        val all = listAirLinkFiles(context)
        val item = all.firstOrNull { it.id == idOrName || it.name == idOrName } ?: return false

        return try {
            when {
                item.contentUri != null -> {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeNew)
                    }
                    context.contentResolver.update(item.contentUri, values, null, null) > 0
                }
                item.localFile != null && item.localFile.exists() -> {
                    val target = uniqueFile(item.localFile.parentFile ?: getFallbackFolder(context), safeNew)
                    item.localFile.renameTo(target)
                }
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun deleteAirLinkFile(context: Context, idOrName: String): Boolean {
        val all = listAirLinkFiles(context)
        val item = all.firstOrNull { it.id == idOrName || it.name == idOrName } ?: return false
        return try {
            when {
                item.contentUri != null -> context.contentResolver.delete(item.contentUri, null, null) > 0
                item.localFile != null -> item.localFile.delete()
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun writeZipOfAllFiles(context: Context, outStream: java.io.OutputStream) {
        val files = listAirLinkFiles(context)
        ZipOutputStream(outStream).use { zip ->
            val usedNames = mutableSetOf<String>()
            for (item in files) {
                val stream = when {
                    item.contentUri != null -> context.contentResolver.openInputStream(item.contentUri)
                    item.localFile != null -> item.localFile.inputStream()
                    else -> null
                } ?: continue

                var entryName = item.name
                var idx = 1
                while (!usedNames.add(entryName)) {
                    entryName = "${idx}_$entryName"
                    idx++
                }

                zip.putNextEntry(ZipEntry(entryName))
                stream.use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun listMedia(context: Context, type: String, limit: Int = 120): List<MediaItem> {
        val uri = mediaCollectionUri(type) ?: return emptyList()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        val results = mutableListOf<MediaItem>()

        try {
            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)

                while (cursor.moveToNext() && results.size < limit) {
                    results.add(
                        MediaItem(
                            id = cursor.getLong(idCol),
                            name = cursor.getString(nameCol) ?: "media_${cursor.getLong(idCol)}",
                            size = cursor.getLong(sizeCol),
                            mimeType = cursor.getString(mimeCol) ?: "application/octet-stream",
                            dateModifiedSec = cursor.getLong(dateCol)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return results
    }

    fun getMediaThumbnailBytes(context: Context, type: String, id: Long): ByteArray? {
        val collection = mediaCollectionUri(type) ?: return null
        val itemUri = ContentUris.withAppendedId(collection, id)
        val bitmap: Bitmap? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(itemUri, Size(320, 320), null)
            } else {
                @Suppress("DEPRECATION")
                when (type) {
                    "image" -> MediaStore.Images.Thumbnails.getThumbnail(
                        context.contentResolver,
                        id,
                        MediaStore.Images.Thumbnails.MINI_KIND,
                        null
                    )
                    "video" -> MediaStore.Video.Thumbnails.getThumbnail(
                        context.contentResolver,
                        id,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null
                    )
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
        if (bitmap == null) return null
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    fun openMediaStream(context: Context, type: String, id: Long): Triple<String, String, InputStream>? {
        val collection = mediaCollectionUri(type) ?: return null
        val itemUri = ContentUris.withAppendedId(collection, id)
        var displayName = "${type}_$id"
        var mime = "application/octet-stream"
        context.contentResolver.query(
            itemUri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
            null,
            null,
            null
        )?.use { c ->
            if (c.moveToFirst()) {
                displayName = c.getString(0) ?: displayName
                mime = c.getString(1) ?: mime
            }
        }
        val stream = context.contentResolver.openInputStream(itemUri) ?: return null
        return Triple(displayName, mime, stream)
    }

    fun listInstalledApps(context: Context): List<InstalledAppItem> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }

        val seen = mutableSetOf<String>()
        val items = mutableListOf<InstalledAppItem>()
        for (ri in resolved) {
            val appInfo = ri.activityInfo?.applicationInfo ?: continue
            val pkg = appInfo.packageName
            if (!seen.add(pkg)) continue

            val appName = pm.getApplicationLabel(appInfo).toString()
            val pkgInfo = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
            } catch (_: Exception) {
                null
            }
            val version = pkgInfo?.versionName ?: "1.0"
            val apkSize = File(appInfo.sourceDir).length()
            val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

            items.add(
                InstalledAppItem(
                    appName = appName,
                    packageName = pkg,
                    versionName = version,
                    apkSizeBytes = apkSize,
                    isSystemApp = isSys
                )
            )
        }
        return items.sortedBy { it.appName.lowercase() }
    }

    fun getApkFile(context: Context, packageName: String): Pair<String, File>? {
        return try {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            val file = File(appInfo.sourceDir)
            if (!file.exists()) return null
            val label = pm.getApplicationLabel(appInfo).toString().replace(Regex("[^a-zA-Z0-9._-]"), "_")
            "${label}_${packageName}.apk" to file
        } catch (_: Exception) {
            null
        }
    }

    fun sanitizeFileName(raw: String): String {
        val base = File(raw.replace('\\', '/')).name
        return base.replace(Regex("[\\r\\n\\t\\u0000]"), "").trim()
    }

    private fun mediaCollectionUri(type: String): Uri? = when (type) {
        "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> null
    }

    fun getFallbackFolder(context: Context): File {
        val base = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        } else {
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        }
        val dir = File(base, FOLDER_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${base}_$counter$ext")
            counter++
        }
        return candidate
    }
}
