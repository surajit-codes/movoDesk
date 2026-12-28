package com.movodesk.domain

/**
 * Shared file-category sorting and relative-path safety validation.
 */
object FileOrganizer {
    val CATEGORIES = listOf("Photos", "Videos", "APKs", "Docs", "Audio", "Archives", "Other")

    fun categorize(fileName: String): String {
        val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        return when (ext) {
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "raw", "dng" -> "Photos"
            "mp4", "mkv", "mov", "avi", "webm", "wmv", "flv", "m4v", "3gp" -> "Videos"
            "apk", "xapk", "apks", "aab" -> "APKs"
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "json", "xml", "rtf" -> "Docs"
            "mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma" -> "Audio"
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz" -> "Archives"
            else -> "Other"
        }
    }

    fun isSafeRelativePath(path: String?): Boolean {
        if (path.isNullOrBlank() || path == "/") return true
        if (path.contains('\u0000') || path.startsWith("/") || path.startsWith("\\")) return false
        if (path.contains(":")) return false
        val segments = path.replace('\\', '/').split('/')
        return segments.none { it == ".." }
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= (1L shl 30) -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= (1L shl 20) -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
        bytes >= (1L shl 10) -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
        else -> "$bytes B"
    }
}
