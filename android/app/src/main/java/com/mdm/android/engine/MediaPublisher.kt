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
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "ts" -> "video/mp2t"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "apk", "apks", "xapk" -> "application/vnd.android.package-archive"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "tar" -> "application/x-tar"
            "gz", "tgz" -> "application/gzip"
            "xz" -> "application/x-xz"
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            "iso", "img", "bin", "exe", "dmg" -> "application/octet-stream"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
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
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, desiredFileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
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
                    return PublishedFile(
                        uri = uri.toString(),
                        displayPath = "Downloads/Bailoader/$desiredFileName",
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
        val stem = desiredFileName.substringBeforeLast('.', desiredFileName)
        val ext = desiredFileName.substringAfterLast('.', "")
        while (target.exists()) {
            val suffix = if (ext.isNotEmpty()) " ($counter).$ext" else " ($counter)"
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
            displayPath = "Downloads/Bailoader/${target.name}",
            mimeType = mime
        )
    }
}
