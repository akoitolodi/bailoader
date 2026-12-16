package com.mdm.android.engine

import android.webkit.MimeTypeMap
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

data class ResolvedFileName(
    val fileName: String,
    val ext: String?,
    val isAuthoritative: Boolean,
    val fromByteSniff: Boolean = false
)

data class HttpFileProbe(
    val finalUrl: String,
    val contentDisposition: String?,
    val contentType: String?,
    val contentLength: Long?,
    val headBytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpFileProbe) return false
        return finalUrl == other.finalUrl &&
            contentDisposition == other.contentDisposition &&
            contentType == other.contentType &&
            contentLength == other.contentLength &&
            headBytes.contentEquals(other.headBytes)
    }

    override fun hashCode(): Int {
        var result = finalUrl.hashCode()
        result = 31 * result + (contentDisposition?.hashCode() ?: 0)
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + (contentLength?.hashCode() ?: 0)
        result = 31 * result + headBytes.contentHashCode()
        return result
    }
}

/**
 * Resolves real filenames and extensions across Content-Disposition (RFC 6266 / 8187 / 2047),
 * URL paths & query parameters, Content-Type MIME mappings, HTTP 4 KB range magic-byte probes,
 * and on-disk container sniffing so files never default to `.bin`.
 */
object FileNameResolver {

    private val COMPOUND_EXTS = listOf("tar.gz", "tar.xz", "tar.bz2", "tar.zst", "tar.lz4")

    private val SCRIPT_OR_PAGE_EXTS = setOf(
        "php", "php3", "php4", "php5", "phtml",
        "asp", "aspx", "ashx", "axd",
        "jsp", "jspx", "do", "action", "cgi", "pl", "cfm",
        "htm", "html", "xhtml", "shtml", "dhtml"
    )

    private val PLACEHOLDER_EXTS = SCRIPT_OR_PAGE_EXTS + setOf(
        "bin", "tmp", "part", "download", "crdownload"
    )

    private val GENERIC_STEMS = setOf(
        "download", "downloadfile", "dl", "get", "file", "uc",
        "blob", "raw", "videoplayback", "index", "attachment", "stream"
    )

    private val GENERIC_TITLES = setOf(
        "incognito tab", "new tab", "video page", "detected video",
        "detected stream", "about:blank", "download", "downloadfile"
    )

    private val OPAQUE_OR_PAGE_MIME_TYPES = setOf(
        "application/octet-stream",
        "binary/octet-stream",
        "application/binary",
        "application/force-download",
        "application/download",
        "application/x-download",
        "application/unknown",
        "*/*",
        "text/html",
        "application/xhtml+xml"
    )

    private val MIME_TO_EXT: Map<String, String> = mapOf(
        // Archives
        "application/zip" to "zip",
        "application/x-zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "multipart/x-zip" to "zip",
        "application/vnd.rar" to "rar",
        "application/x-rar" to "rar",
        "application/x-rar-compressed" to "rar",
        "application/x-7z-compressed" to "7z",
        "application/gzip" to "gz",
        "application/x-gzip" to "gz",
        "application/x-tar" to "tar",
        "application/x-bzip2" to "bz2",
        "application/bzip2" to "bz2",
        "application/x-xz" to "xz",
        "application/xz" to "xz",
        "application/zstd" to "zst",
        "application/x-zstd" to "zst",
        "application/vnd.ms-cab-compressed" to "cab",

        // Packages, Installers & Disk Images
        "application/vnd.android.package-archive" to "apk",
        "application/x-iso9660-image" to "iso",
        "application/x-apple-diskimage" to "dmg",
        "application/vnd.debian.binary-package" to "deb",
        "application/x-debian-package" to "deb",
        "application/x-rpm" to "rpm",
        "application/x-msi" to "msi",
        "application/x-msdownload" to "exe",
        "application/x-msdos-program" to "exe",
        "application/vnd.microsoft.portable-executable" to "exe",
        "application/java-archive" to "jar",
        "application/x-bittorrent" to "torrent",

        // Documents & Text
        "application/pdf" to "pdf",
        "application/epub+zip" to "epub",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/vnd.oasis.opendocument.text" to "odt",
        "application/vnd.oasis.opendocument.spreadsheet" to "ods",
        "application/vnd.oasis.opendocument.presentation" to "odp",
        "application/rtf" to "rtf",
        "text/rtf" to "rtf",
        "text/plain" to "txt",
        "text/csv" to "csv",
        "application/json" to "json",
        "application/xml" to "xml",
        "text/xml" to "xml",
        "text/markdown" to "md",

        // Images
        "image/jpeg" to "jpg",
        "image/jpg" to "jpg",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/webp" to "webp",
        "image/avif" to "avif",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "image/svg+xml" to "svg",
        "image/bmp" to "bmp",
        "image/x-ms-bmp" to "bmp",
        "image/x-icon" to "ico",
        "image/vnd.microsoft.icon" to "ico",
        "image/tiff" to "tiff",

        // Audio
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/aacp" to "aac",
        "audio/ogg" to "ogg",
        "application/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/flac" to "flac",
        "audio/x-flac" to "flac",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/wave" to "wav",
        "audio/webm" to "weba",
        "audio/x-ms-wma" to "wma",

        // Video
        "video/mp4" to "mp4",
        "video/x-m4v" to "m4v",
        "video/webm" to "webm",
        "video/x-matroska" to "mkv",
        "video/quicktime" to "mov",
        "video/x-msvideo" to "avi",
        "video/avi" to "avi",
        "video/x-flv" to "flv",
        "video/mp2t" to "ts",
        "video/3gpp" to "3gp",
        "video/3gpp2" to "3g2",
        "video/ogg" to "ogv",
        "video/mpeg" to "mpg",
        "video/x-ms-wmv" to "wmv"
    )

    /**
     * Parses `Content-Disposition` (RFC 6266 / RFC 8187 `filename*` / RFC 2047 `=?UTF-8?...?=`)
     * into a single safe filename component, or returns `null` if absent/blank.
     */
    fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val params = parseDispositionParams(header)
        if (params.isEmpty()) return null

        val extendedRaw = params.firstOrNull { it.first.equals("filename*", ignoreCase = true) }?.second
        val decodedExtended = extendedRaw?.let(::decodeExtendedParam)?.trim()
        if (!decodedExtended.isNullOrBlank()) {
            val leaf = lastPathComponent(decodedExtended)
            if (leaf.isNotEmpty() && leaf != "." && leaf != "..") return leaf
        }

        val plainRaw = params.firstOrNull { it.first.equals("filename", ignoreCase = true) }?.second
        val decodedPlain = plainRaw?.let(::decodePlainParam)?.trim()
        if (!decodedPlain.isNullOrBlank()) {
            val leaf = lastPathComponent(decodedPlain)
            if (leaf.isNotEmpty() && leaf != "." && leaf != "..") return leaf
        }
        return null
    }

    /**
     * Extracts a candidate filename from query parameters (`response-content-disposition`,
     * `rscd`, `filename`, `file`, `name`, `download`, `attname`) or the last URL path segment.
     */
    fun extractFileNameFromUrl(url: String): String? {
        if (url.isBlank()) return null
        val uri = parseUriLenient(url) ?: return null

        val queryPairs = parseRawQueryPairs(uri.rawQuery)
        for (dispKey in listOf("response-content-disposition", "rscd")) {
            val rawVal = queryPairs.firstOrNull { it.first.equals(dispKey, ignoreCase = true) }?.second
            if (!rawVal.isNullOrBlank()) {
                val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrNull() ?: rawVal
                val fromDisp = parseContentDisposition(decoded)
                if (!fromDisp.isNullOrBlank()) return fromDisp
            }
        }

        for (fileKey in listOf("filename", "file", "name", "download", "attname")) {
            val rawVal = queryPairs.firstOrNull { it.first.equals(fileKey, ignoreCase = true) }?.second
            if (!rawVal.isNullOrBlank()) {
                val decoded = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrNull() ?: rawVal
                val candidate = lastPathComponent(decoded.trim())
                val ext = extractValidExtension(candidate)
                if (ext != null && !isGenericOrPlaceholderExtension(ext)) {
                    return candidate
                }
            }
        }

        val rawPath = uri.rawPath.orEmpty()
        val rawSeg = rawPath.substringAfterLast('/').trim()
        if (rawSeg.isEmpty()) return null
        val lastSeg = (percentDecodeUtf8Strict(rawSeg, replaceEscapedSlashes = true) ?: rawSeg).trim()
        if (lastSeg.isEmpty() || lastSeg == "." || lastSeg == "..") return null

        val ext = extractValidExtension(lastSeg)
        if (ext != null && !isGenericOrPlaceholderExtension(ext)) {
            return lastSeg
        }
        if (ext in SCRIPT_OR_PAGE_EXTS) return null

        val (stem, _) = splitStemAndExtension(lastSeg)
        if (stem.lowercase() in GENERIC_STEMS) return null
        return lastSeg
    }

    /**
     * Maps a `Content-Type` header to a concrete extension, returning `null` for generic/opaque
     * (`application/octet-stream`, etc.) and web-page (`text/html`) MIME types. Never returns `bin`.
     */
    fun extensionFromMimeType(mimeType: String?): String? {
        if (mimeType.isNullOrBlank()) return null
        val mime = mimeType.substringBefore(';').trim().lowercase()
        if (mime.isEmpty() || mime in OPAQUE_OR_PAGE_MIME_TYPES) return null

        MIME_TO_EXT[mime]?.let { return it }

        val platformExt = runCatching {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.trim()?.lowercase()
        }.getOrNull()
        if (!platformExt.isNullOrBlank() && platformExt !in setOf("bin", "html", "htm", "php")) {
            return platformExt
        }
        return null
    }

    /**
     * Extracts a valid lowercase extension (including compound archive types like `.tar.gz`),
     * rejecting version dots (`App v1.2`) that contain no letters.
     */
    fun extractValidExtension(fileName: String): String? {
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        for (compound in COMPOUND_EXTS) {
            val suffix = ".$compound"
            if (lower.endsWith(suffix) && trimmed.length > suffix.length) {
                return compound
            }
        }
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot >= trimmed.length - 1) return null
        val ext = trimmed.substring(dot + 1)
        if (ext.length !in 1..10) return null
        if (!ext.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) return null
        if (!ext.any { it in 'a'..'z' || it in 'A'..'Z' }) return null
        return ext.lowercase()
    }

    fun splitStemAndExtension(fileName: String): Pair<String, String?> {
        val trimmed = fileName.trim()
        val ext = extractValidExtension(trimmed) ?: return trimmed to null
        val stem = trimmed.substring(0, trimmed.length - ext.length - 1)
        return stem to ext
    }

    fun isGenericOrPlaceholderExtension(ext: String?): Boolean {
        if (ext.isNullOrBlank()) return true
        return ext.lowercase() in PLACEHOLDER_EXTS
    }

    fun needsTypeResolution(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) return true
        val (stem, ext) = splitStemAndExtension(fileName)
        if (isGenericOrPlaceholderExtension(ext)) return true
        return stem.trim().lowercase() in GENERIC_STEMS
    }

    /**
     * Identifies the true file extension from magic bytes and (when [file] is present)
     * ZIP/GZIP/PE/ISO container structure. Returns `null` for HTML error pages or unknown raw bytes.
     */
    fun sniffExtensionFromBytes(head: ByteArray, file: File? = null): String? {
        if (head.isEmpty()) return null

        // Guard against HTML error/login pages masquerading as downloads
        val prefixLen = head.size.coerceAtMost(512)
        val asciiPrefix = String(head, 0, prefixLen, Charsets.ISO_8859_1).trimStart().lowercase()
        if (asciiPrefix.startsWith("<!doctype html") || asciiPrefix.startsWith("<html")) {
            return null
        }

        // 1. ZIP container family (ZIP / APK / XAPK / EPUB / DOCX / XLSX / PPTX / ODT / JAR)
        if (startsWithBytes(head, 0, 0x50, 0x4B, 0x03, 0x04) ||
            startsWithBytes(head, 0, 0x50, 0x4B, 0x05, 0x06) ||
            startsWithBytes(head, 0, 0x50, 0x4B, 0x07, 0x08)
        ) {
            if (file != null && file.exists()) {
                inspectZipContainer(file)?.let { return it }
            }
            return inspectZipHeaderBytes(head)
        }

        // 2. RAR (v4 and v5)
        if (startsWithBytes(head, 0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00) ||
            startsWithBytes(head, 0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
        ) {
            return "rar"
        }

        // 3. 7-Zip
        if (startsWithBytes(head, 0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) {
            return "7z"
        }

        // 4. GZIP / TAR.GZ
        if (startsWithBytes(head, 0, 0x1F, 0x8B, 0x08)) {
            return detectGzipOrTarGz(head, file)
        }

        // 5. XZ
        if (startsWithBytes(head, 0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) {
            return "xz"
        }

        // 6. BZIP2
        if (startsWithBytes(head, 0, 0x42, 0x5A, 0x68)) {
            return "bz2"
        }

        // 7. Zstandard
        if (startsWithBytes(head, 0, 0x28, 0xB5, 0x2F, 0xFD)) {
            return "zst"
        }

        // 8. Uncompressed POSIX TAR (`ustar` at offset 257)
        if (startsWithAscii(head, 257, "ustar")) {
            return "tar"
        }

        // 9. PDF
        if (startsWithAscii(head, 0, "%PDF-")) {
            return "pdf"
        }

        // 10. Images
        if (startsWithBytes(head, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return "png"
        if (startsWithBytes(head, 0, 0xFF, 0xD8, 0xFF)) return "jpg"
        if (startsWithAscii(head, 0, "GIF87a") || startsWithAscii(head, 0, "GIF89a")) return "gif"
        if (startsWithAscii(head, 0, "RIFF") && startsWithAscii(head, 8, "WEBP")) return "webp"
        if (head.size >= 14 && startsWithAscii(head, 0, "BM") &&
            head[6] == 0.toByte() && head[7] == 0.toByte() && head[8] == 0.toByte() && head[9] == 0.toByte()
        ) {
            return "bmp"
        }
        if (startsWithAscii(head, 0, "8BPS")) return "psd"
        if (startsWithBytes(head, 0, 0x49, 0x49, 0x2A, 0x00) ||
            startsWithBytes(head, 0, 0x4D, 0x4D, 0x00, 0x2A)
        ) {
            return "tiff"
        }

        // 11. ISO Base Media (`ftyp` at offset 4)
        if (startsWithAscii(head, 4, "ftyp") && head.size >= 12) {
            val brand = String(head, 8, 4, Charsets.ISO_8859_1)
            return when {
                brand == "M4A " || brand == "M4B " -> "m4a"
                brand == "qt  " -> "mov"
                brand == "avif" || brand == "avis" -> "avif"
                brand == "heic" || brand == "heix" || brand == "mif1" -> "heic"
                brand.startsWith("3g") -> "3gp"
                else -> "mp4"
            }
        }

        // 12. EBML (WebM / Matroska)
        if (startsWithBytes(head, 0, 0x1A, 0x45, 0xDF, 0xA3)) {
            val text = String(head, 0, head.size.coerceAtMost(256), Charsets.ISO_8859_1)
            return if (text.contains("webm")) "webm" else "mkv"
        }

        // 13. Audio / Video containers
        if (startsWithAscii(head, 0, "OggS")) return "ogg"
        if (startsWithAscii(head, 0, "fLaC")) return "flac"
        if (startsWithAscii(head, 0, "ID3")) return "mp3"
        if (startsWithAscii(head, 0, "RIFF") && startsWithAscii(head, 8, "WAVE")) return "wav"
        if (startsWithAscii(head, 0, "RIFF") && startsWithAscii(head, 8, "AVI ")) return "avi"
        if (startsWithBytes(head, 0, 0x46, 0x4C, 0x56, 0x01)) return "flv"
        if (head.size >= 3 && (head[0].toInt() and 0xFF) == 0xFF) {
            val b = head[1].toInt() and 0xFF
            val c = head[2].toInt() and 0xFF
            if ((b and 0xF6) == 0xF0) return "aac"
            val version = (b ushr 3) and 3
            val layer = (b ushr 1) and 3
            if ((b and 0xE0) == 0xE0 && version != 1 && layer == 1 && (c ushr 4) != 0xF && ((c ushr 2) and 3) != 3) {
                return "mp3"
            }
        }

        // 14. Packages, Installers & Disk Images
        if (startsWithAscii(head, 0, "MZ")) {
            detectPeExtension(head, file)?.let { return it }
        }
        if (startsWithAscii(head, 0, "!<arch>\n") &&
            String(head, 0, head.size.coerceAtMost(128), Charsets.ISO_8859_1).contains("debian-binary")
        ) {
            return "deb"
        }
        if (startsWithBytes(head, 0, 0xED, 0xAB, 0xEE, 0xDB)) return "rpm"
        if (startsWithAscii(head, 0, "MSCF")) return "cab"
        if (startsWithAscii(head, 0, "SQLite format 3\u0000")) return "sqlite"
        if (startsWithAscii(head, 0, "d8:announce") || startsWithAscii(head, 0, "d13:announce-list")) {
            return "torrent"
        }
        if (file != null && file.exists() && isIso9660(file)) return "iso"
        if (asciiPrefix.startsWith("<svg") || (asciiPrefix.startsWith("<?xml") && asciiPrefix.contains("<svg"))) {
            return "svg"
        }

        return null
    }

    fun sniffExtensionFromFile(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val head = runCatching {
            FileInputStream(file).use { input ->
                val buf = ByteArray(4096)
                var readTotal = 0
                while (readTotal < buf.size) {
                    val n = input.read(buf, readTotal, buf.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                buf.copyOf(readTotal)
            }
        }.getOrNull() ?: return null
        return sniffExtensionFromBytes(head, file)
    }

    /**
     * Resolves the best filename and extension from server headers, URL, fallback title,
     * and sniffed bytes. Never invents `.bin` when the type is unknown.
     */
    fun resolveBestFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        fallbackTitle: String? = null,
        sniffedExt: String? = null
    ): ResolvedFileName {
        val mimeExt = extensionFromMimeType(mimeType)
        val cleanSniff = sniffedExt?.lowercase()?.takeIf { it.isNotBlank() && it != "bin" }
        val detectedExt = mimeExt ?: cleanSniff
        val extFromSniff = mimeExt == null && cleanSniff != null

        // 1. Server Content-Disposition always wins
        val cdName = parseContentDisposition(contentDisposition)
        if (!cdName.isNullOrBlank()) {
            val (cdStem, cdExt) = splitStemAndExtension(cdName)
            if (cdExt != null && !isGenericOrPlaceholderExtension(cdExt)) {
                return ResolvedFileName(cleanFileNameChars(cdName), cdExt, isAuthoritative = true)
            }
            if (detectedExt != null) {
                val baseStem = cleanStem(cdStem).ifBlank { "download" }
                return ResolvedFileName(
                    "$baseStem.$detectedExt",
                    detectedExt,
                    isAuthoritative = true,
                    fromByteSniff = extFromSniff
                )
            }
            if (cdExt == "bin") {
                val baseStem = cleanStem(cdStem).ifBlank { "download" }
                return ResolvedFileName("$baseStem.bin", "bin", isAuthoritative = false)
            }
            val baseStem = cleanStem(cdStem).ifBlank { "download" }
            return ResolvedFileName(baseStem, null, isAuthoritative = false)
        }

        // 2. URL filename (query parameters or last path segment)
        val urlName = extractFileNameFromUrl(url)
        if (!urlName.isNullOrBlank()) {
            val (urlStem, urlExt) = splitStemAndExtension(urlName)
            if (urlExt != null && !isGenericOrPlaceholderExtension(urlExt)) {
                return ResolvedFileName(cleanFileNameChars(urlName), urlExt, isAuthoritative = true)
            }
            val cleanedTitle = cleanFallbackTitle(fallbackTitle)
            val chosenStem = if (urlStem.lowercase() in GENERIC_STEMS && !cleanedTitle.isNullOrBlank()) {
                cleanedTitle
            } else {
                cleanStem(urlStem).ifBlank { cleanedTitle ?: "download" }
            }
            if (detectedExt != null) {
                return ResolvedFileName(
                    "$chosenStem.$detectedExt",
                    detectedExt,
                    isAuthoritative = true,
                    fromByteSniff = extFromSniff
                )
            }
            if (urlExt == "bin") {
                return ResolvedFileName("$chosenStem.bin", "bin", isAuthoritative = false)
            }
            return ResolvedFileName(chosenStem, null, isAuthoritative = false)
        }

        // 3. Fallback title or generic stem + MIME/sniffed extension (never invent `.bin`)
        val chosenStem = cleanFallbackTitle(fallbackTitle) ?: "download"
        return if (detectedExt != null) {
            ResolvedFileName(
                "$chosenStem.$detectedExt",
                detectedExt,
                isAuthoritative = true,
                fromByteSniff = extFromSniff
            )
        } else {
            ResolvedFileName(chosenStem, null, isAuthoritative = false)
        }
    }

    /**
     * Upgrades a placeholder/missing/script extension (or a byte-sniffed `.zip`/`.gz` container)
     * on a completed staging file using magic-byte & full container inspection.
     * Genuine raw `.bin` files stay `.bin`.
     */
    fun finalizeDirectFileName(
        currentName: String,
        stagedFile: File,
        recheckSniffedContainer: Boolean = false
    ): String {
        val (stem, ext) = splitStemAndExtension(currentName)
        val shouldSniff = isGenericOrPlaceholderExtension(ext) ||
            (recheckSniffedContainer && ext in setOf("zip", "gz"))
        if (!shouldSniff) {
            return currentName
        }
        val detected = sniffExtensionFromFile(stagedFile) ?: return currentName
        val safeStem = cleanStem(stem).ifBlank { "download" }
        return "$safeStem.$detected"
    }

    /**
     * Fetches up to 4 KB via an HTTP `Range: bytes=0-4095` GET request (following redirects across
     * HTTP/HTTPS) to inspect `Content-Disposition`, `Content-Type`, total size, and magic bytes.
     */
    fun probeHttpFile(url: String, headers: Map<String, String>): HttpFileProbe? = runCatching {
        var currentUrl = url
        val skipHeaders = setOf("range", "if-range", "host", "connection", "accept-encoding")
        var conn: HttpURLConnection? = null

        try {
            var redirects = 0
            while (redirects < 6) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 5000
                    readTimeout = 5000
                    requestMethod = "GET"
                    for ((k, v) in headers) {
                        if (k.lowercase() !in skipHeaders && v.isNotBlank()) {
                            setRequestProperty(k, v)
                        }
                    }
                    setRequestProperty("Range", "bytes=0-4095")
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) return@runCatching null
                    currentUrl = URI(currentUrl).resolve(loc).toString()
                    redirects++
                    continue
                }
                conn = c
                break
            }

            val activeConn = conn ?: return@runCatching null
            val code = activeConn.responseCode
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                return@runCatching null
            }

            val cd = activeConn.getHeaderField("Content-Disposition")
            val ct = activeConn.getHeaderField("Content-Type")
            val totalLen = parseTotalLength(
                code = code,
                contentRange = activeConn.getHeaderField("Content-Range"),
                contentLengthHeader = activeConn.getHeaderField("Content-Length")
            )

            val headBytes = activeConn.inputStream.use { stream ->
                val buf = ByteArray(4096)
                var totalRead = 0
                while (totalRead < buf.size) {
                    val n = stream.read(buf, totalRead, buf.size - totalRead)
                    if (n <= 0) break
                    totalRead += n
                }
                buf.copyOf(totalRead)
            }

            HttpFileProbe(
                finalUrl = currentUrl,
                contentDisposition = cd,
                contentType = ct,
                contentLength = totalLen,
                headBytes = headBytes
            )
        } finally {
            conn?.disconnect()
        }
    }.getOrNull()

    private fun parseTotalLength(code: Int, contentRange: String?, contentLengthHeader: String?): Long? {
        if (code == HttpURLConnection.HTTP_PARTIAL && !contentRange.isNullOrBlank()) {
            val slash = contentRange.lastIndexOf('/')
            if (slash >= 0) {
                val totalStr = contentRange.substring(slash + 1).trim()
                totalStr.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
            }
        }
        if (code == HttpURLConnection.HTTP_OK) {
            return contentLengthHeader?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        }
        return null
    }

    private fun parseDispositionParams(header: String): List<Pair<String, String>> {
        val semi = header.indexOf(';')
        val eq = header.indexOf('=')
        val rest = when {
            semi >= 0 && (eq < 0 || eq > semi) -> header.substring(semi + 1)
            eq >= 0 -> header
            else -> ""
        }
        if (rest.isEmpty()) return emptyList()

        val out = mutableListOf<Pair<String, String>>()
        var i = 0
        while (i < rest.length) {
            val nameSb = StringBuilder()
            while (i < rest.length) {
                val c = rest[i++]
                if (c == '=') break
                if (c == ';') {
                    nameSb.setLength(0)
                } else {
                    nameSb.append(c)
                }
            }
            while (i < rest.length && rest[i].isWhitespace()) i++
            val valSb = StringBuilder()
            if (i < rest.length && rest[i] == '"') {
                i++
                while (i < rest.length) {
                    val c = rest[i++]
                    if (c == '\\' && i < rest.length) {
                        valSb.append(rest[i++])
                    } else if (c == '"') {
                        break
                    } else {
                        valSb.append(c)
                    }
                }
                while (i < rest.length && rest[i++] != ';') {
                    // skip trailing chars after closing quote
                }
            } else {
                while (i < rest.length) {
                    val c = rest[i++]
                    if (c == ';') break
                    valSb.append(c)
                }
            }
            val key = nameSb.toString().trim()
            val value = valSb.toString().trimEnd()
            if (key.isNotEmpty()) {
                out += key to value
            }
        }
        return out
    }

    private fun decodeExtendedParam(raw: String): String? {
        val parts = raw.split('\'', limit = 3)
        if (parts.size < 3) return null
        val charsetName = parts[0].trim().lowercase()
        val encoded = parts[2].trim()
        return when (charsetName) {
            "utf-8", "utf8" -> percentDecodeUtf8Strict(encoded, replaceEscapedSlashes = true)
            "iso-8859-1", "iso_8859-1", "latin1", "us-ascii" ->
                percentDecodeLatin1(encoded, replaceEscapedSlashes = true)
            else -> null
        }
    }

    private fun decodePlainParam(raw: String): String {
        decodeRfc2047(raw)?.let { return it }
        if (raw.contains('%')) {
            percentDecodeUtf8Strict(raw, replaceEscapedSlashes = true)?.let { return it }
        }
        return raw
    }

    private fun decodeRfc2047(v: String): String? {
        val sb = StringBuilder()
        var rest = v
        var any = false
        while (true) {
            val start = rest.indexOf("=?")
            if (start < 0) break
            val word = parseEncodedWord(rest.substring(start))
            if (word == null) {
                sb.append(rest, 0, start + 2)
                rest = rest.substring(start + 2)
                continue
            }
            val between = rest.substring(0, start)
            if (!(any && between.all(Char::isWhitespace))) {
                sb.append(between)
            }
            val decodedText = word.first ?: return null
            sb.append(decodedText)
            rest = rest.substring(start + word.second)
            any = true
        }
        if (!any) return null
        sb.append(rest)
        return sb.toString()
    }

    private fun parseEncodedWord(s: String): Pair<String?, Int>? {
        if (!s.startsWith("=?")) return null
        val body = s.substring(2)
        val q1 = body.indexOf('?')
        if (q1 <= 0) return null
        val q2 = body.indexOf('?', q1 + 1)
        if (q2 <= q1 + 1) return null
        val end = body.indexOf("?=", q2 + 1)
        if (end < 0) return null

        val charsetFull = body.substring(0, q1)
        val kind = body.substring(q1 + 1, q2)
        val text = body.substring(q2 + 1, end)
        if (charsetFull.any(Char::isWhitespace) || text.any(Char::isWhitespace)) return null
        if (!kind.equals("B", true) && !kind.equals("Q", true)) return null

        val totalLen = 2 + end + 2
        val bytes = if (kind.equals("B", true)) {
            runCatching { Base64.getDecoder().decode(text.trimEnd('=')) }.getOrNull()
        } else {
            decodeRfc2047QBytes(text)
        }
        val charset = charsetFull.substringBefore('*').lowercase()
        val decoded = bytes?.let { b ->
            when (charset) {
                "utf-8", "utf8" -> decodeStrictBytes(b, Charsets.UTF_8)
                "iso-8859-1", "iso_8859-1", "latin1", "us-ascii" ->
                    String(b, Charsets.ISO_8859_1)
                else -> null
            }
        }
        return decoded to totalLen
    }

    private fun decodeRfc2047QBytes(text: String): ByteArray? {
        val out = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            when {
                c == '_' -> out.add(' '.code.toByte())
                c == '=' -> {
                    if (i + 2 > text.length) return null
                    val hex = text.substring(i, i + 2)
                    val byteVal = hex.toIntOrNull(16) ?: return null
                    out.add(byteVal.toByte())
                    i += 2
                }
                c.code < 128 -> out.add(c.code.toByte())
                else -> return null
            }
        }
        return out.toByteArray()
    }

    private fun percentDecodeUtf8Strict(raw: String, replaceEscapedSlashes: Boolean): String? {
        val bytes = decodePercentToBytes(raw, replaceEscapedSlashes)
        return decodeStrictBytes(bytes, Charsets.UTF_8)
    }

    private fun percentDecodeLatin1(raw: String, replaceEscapedSlashes: Boolean): String {
        val bytes = decodePercentToBytes(raw, replaceEscapedSlashes)
        return String(bytes, Charsets.ISO_8859_1)
    }

    private fun decodePercentToBytes(raw: String, replaceEscapedSlashes: Boolean): ByteArray {
        val out = ArrayList<Byte>(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length) {
                val hex = raw.substring(i + 1, i + 3)
                val v = hex.toIntOrNull(16)
                if (v != null) {
                    if (replaceEscapedSlashes && (v == 0x2F || v == 0x5C)) {
                        out.add('_'.code.toByte())
                    } else {
                        out.add(v.toByte())
                    }
                    i += 3
                    continue
                }
            }
            val ch = raw[i]
            if (ch.code < 128) {
                out.add(ch.code.toByte())
            } else {
                for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                    out.add(b)
                }
            }
            i++
        }
        return out.toByteArray()
    }

    private fun decodeStrictBytes(bytes: ByteArray, charset: Charset): String? {
        return runCatching {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()
    }

    private fun parseUriLenient(url: String): URI? {
        return runCatching { URI(url) }.getOrNull()
            ?: runCatching { URI(url.replace(" ", "%20")) }.getOrNull()
    }

    private fun parseRawQueryPairs(rawQuery: String?): List<Pair<String, String>> {
        if (rawQuery.isNullOrBlank()) return emptyList()
        return rawQuery.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrNull()
                ?: pair.substring(0, eq)
            k to pair.substring(eq + 1)
        }
    }

    private fun lastPathComponent(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').trim()

    private fun cleanFileNameChars(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun cleanStem(raw: String): String =
        cleanFileNameChars(raw).trimEnd('.', ' ')

    private fun cleanFallbackTitle(title: String?): String? {
        if (title.isNullOrBlank()) return null
        val cleaned = cleanStem(title)
        if (cleaned.isEmpty() || cleaned.lowercase() in GENERIC_TITLES) return null
        return cleaned.take(100).trimEnd('.', ' ').ifEmpty { null }
    }

    private fun inspectZipContainer(file: File): String? = runCatching {
        ZipFile(file).use { zip ->
            if (zip.getEntry("AndroidManifest.xml") != null) return@use "apk"
            if (zip.getEntry("manifest.json") != null) {
                val entries = zip.entries()
                var checked = 0
                while (entries.hasMoreElements() && checked < 256) {
                    if (entries.nextElement().name.endsWith(".apk", ignoreCase = true)) {
                        return@use "xapk"
                    }
                    checked++
                }
            }
            zip.getEntry("mimetype")?.let { mimeEntry ->
                val mimeText = zip.getInputStream(mimeEntry).use { s ->
                    val buf = ByteArray(128)
                    val n = s.read(buf).coerceAtLeast(0)
                    String(buf, 0, n, Charsets.UTF_8).trim().lowercase()
                }
                when {
                    mimeText.contains("application/epub+zip") -> return@use "epub"
                    mimeText.contains("oasis.opendocument.text") -> return@use "odt"
                    mimeText.contains("oasis.opendocument.spreadsheet") -> return@use "ods"
                    mimeText.contains("oasis.opendocument.presentation") -> return@use "odp"
                }
            }
            if (zip.getEntry("word/document.xml") != null) return@use "docx"
            if (zip.getEntry("xl/workbook.xml") != null) return@use "xlsx"
            if (zip.getEntry("ppt/presentation.xml") != null) return@use "pptx"
            if (zip.getEntry("META-INF/MANIFEST.MF") != null) return@use "jar"
            "zip"
        }
    }.getOrNull()

    private fun inspectZipHeaderBytes(head: ByteArray): String {
        val text = String(head, 0, head.size.coerceAtMost(4096), Charsets.ISO_8859_1)
        return when {
            text.contains("mimetypeapplication/epub+zip") -> "epub"
            text.contains("AndroidManifest.xml") -> "apk"
            text.contains("word/") -> "docx"
            text.contains("xl/") -> "xlsx"
            text.contains("ppt/") -> "pptx"
            else -> "zip"
        }
    }

    private fun detectGzipOrTarGz(head: ByteArray, file: File?): String {
        val uncompressed = runCatching {
            val stream = if (file != null && file.exists()) FileInputStream(file).buffered() else ByteArrayInputStream(head)
            GZIPInputStream(stream).use { gz ->
                val buf = ByteArray(512)
                var readTotal = 0
                while (readTotal < buf.size) {
                    val n = gz.read(buf, readTotal, buf.size - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                buf.copyOf(readTotal)
            }
        }.getOrNull()
        return if (uncompressed != null && startsWithAscii(uncompressed, 257, "ustar")) "tar.gz" else "gz"
    }

    private fun detectPeExtension(head: ByteArray, file: File?): String? {
        if (head.size < 0x40) return null
        val peOffset = ((head[0x3C].toInt() and 0xFF)) or
            ((head[0x3D].toInt() and 0xFF) shl 8) or
            ((head[0x3E].toInt() and 0xFF) shl 16) or
            ((head[0x3F].toInt() and 0xFF) shl 24)

        val peHeader: ByteArray? = when {
            peOffset in 0x40..(head.size - 24) -> head.copyOfRange(peOffset, peOffset + 24)
            file != null && file.exists() && peOffset >= 0x40 && peOffset.toLong() + 24L <= file.length() ->
                runCatching {
                    RandomAccessFile(file, "r").use { raf ->
                        raf.seek(peOffset.toLong())
                        ByteArray(24).also { raf.readFully(it) }
                    }
                }.getOrNull()
            else -> null
        }

        if (peHeader != null && startsWithBytes(peHeader, 0, 0x50, 0x45, 0x00, 0x00)) {
            val chars = (peHeader[22].toInt() and 0xFF) or ((peHeader[23].toInt() and 0xFF) shl 8)
            return if ((chars and 0x2000) != 0) "dll" else "exe"
        }

        val text = String(head, 0, head.size.coerceAtMost(256), Charsets.ISO_8859_1)
        return if (text.contains("DOS mode")) "exe" else null
    }

    private fun isIso9660(file: File): Boolean = runCatching {
        if (file.length() <= 0x8006L) return@runCatching false
        RandomAccessFile(file, "r").use { raf ->
            val buf = ByteArray(5)
            for (offset in longArrayOf(0x8001L, 0x8801L, 0x9001L)) {
                if (offset + 5L <= file.length()) {
                    raf.seek(offset)
                    raf.readFully(buf)
                    if (String(buf, Charsets.ISO_8859_1) == "CD001") return@runCatching true
                }
            }
            false
        }
    }.getOrDefault(false)

    private fun startsWithBytes(buf: ByteArray, offset: Int, vararg expected: Int): Boolean {
        if (offset < 0 || buf.size < offset + expected.size) return false
        for (i in expected.indices) {
            if ((buf[offset + i].toInt() and 0xFF) != expected[i]) return false
        }
        return true
    }

    private fun startsWithAscii(buf: ByteArray, offset: Int, ascii: String): Boolean {
        if (offset < 0 || buf.size < offset + ascii.length) return false
        for (i in ascii.indices) {
            if ((buf[offset + i].toInt() and 0xFF) != ascii[i].code) return false
        }
        return true
    }
}
