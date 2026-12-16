package com.mdm.android.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream

data class PublishedFile(
    val uri: String,
    val fileName: String,
    val displayPath: String,
    val mimeType: String
)

/**
 * Atomically publishes completed files from Rust staging storage into Android's
 * public `Downloads/MDM/` folder via MediaStore (API 29+) or public Downloads (API 26-28).
 */
object MediaPublisher {

    fun stagingDir(context: Context): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "staging")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun guessMimeType(fileName: String): String {
        val ext = FileNameResolver.extractValidExtension(fileName)
            ?: fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "apk", "apks", "xapk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "tar" -> "application/x-tar"
            "gz", "tgz", "tar.gz" -> "application/gzip"
            "xz", "tar.xz" -> "application/x-xz"
            "bz2", "tar.bz2" -> "application/x-bzip2"
            "zst", "tar.zst" -> "application/zstd"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls" -> "application/vnd.ms-excel"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt" -> "application/vnd.ms-powerpoint"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "txt" -> "text/plain"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "torrent" -> "application/x-bittorrent"
            "iso", "img", "bin", "exe", "dmg" -> "application/octet-stream"
            else -> runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
                ?: "application/octet-stream"
        }
    }

    fun publishToDownloads(
        context: Context,
        sourceFile: File,
        desiredFileName: String
    ): PublishedFile {
        val mime = guessMimeType(desiredFileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val ext = FileNameResolver.extractValidExtension(desiredFileName)
                ?: desiredFileName.substringAfterLast('.', "").lowercase()
            val platformMime = if (ext.isNotEmpty() && desiredFileName.contains('.')) {
                runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
            } else null

            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, desiredFileName)
                // Only pass MIME_TYPE when Android natively recognizes the extension; passing
                // application/octet-stream or unmapped types makes MediaProvider append `.bin`.
                if (!platformMime.isNullOrBlank() && platformMime != "application/octet-stream") {
                    put(MediaStore.Downloads.MIME_TYPE, platformMime)
                }
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Bailoader")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri: Uri? = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(sourceFile).use { input ->
                            input.copyTo(out, bufferSize = 256 * 1024)
                        }
                    }
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, doneValues, null, null)
                    sourceFile.delete()
                    val actualName = runCatching {
                        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
                        }
                    }.getOrNull() ?: desiredFileName
                    return PublishedFile(
                        uri = uri.toString(),
                        fileName = actualName,
                        displayPath = "Downloads/Bailoader/$actualName",
                        mimeType = mime
                    )
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            }
        }

        // Fallback for API 26-28 or if MediaStore insert returned null
        val destDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Bailoader"
        )
        if (!destDir.exists()) destDir.mkdirs()
        var target = File(destDir, desiredFileName)
        var counter = 1
        val (stem, ext) = FileNameResolver.splitStemAndExtension(desiredFileName)
        while (target.exists()) {
            val suffix = if (!ext.isNullOrEmpty()) " ($counter).$ext" else " ($counter)"
            target = File(destDir, "$stem$suffix")
            counter++
        }
        if (!sourceFile.renameTo(target)) {
            sourceFile.copyTo(target, overwrite = true)
            sourceFile.delete()
        }
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            target
        )
        return PublishedFile(
            uri = contentUri.toString(),
            fileName = target.name,
            displayPath = "Downloads/Bailoader/${target.name}",
            mimeType = mime
        )
    }
}
