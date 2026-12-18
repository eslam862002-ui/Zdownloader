package com.zdownloader.app

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

data class SavedMedia(
    val uri: Uri,
    val displayPath: String,
    val mimeType: String,
    val fileName: String
)

object MediaStoreHelper {

    fun saveMediaToPublicStorage(
        context: Context,
        sourceFile: File,
        isAudio: Boolean
    ): SavedMedia {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw IOException("الملف المحمّل غير موجود أو فارغ")
        }

        val ext = sourceFile.extension.lowercase().ifBlank { if (isAudio) "mp3" else "mp4" }
        val mimeType = resolveMimeType(ext, isAudio)
        val safeName = sanitizeFileName(sourceFile.nameWithoutExtension, ext)

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, sourceFile, safeName, mimeType, isAudio)
        } else {
            saveViaLegacyStorage(context, sourceFile, safeName, mimeType, isAudio)
        }
    }

    private fun saveViaMediaStore(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        isAudio: Boolean
    ): SavedMedia {
        val resolver = context.contentResolver
        val baseDir = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        val relativePath = "$baseDir/ZDownloader"

        val collection = if (isAudio) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }

        val nowSec = System.currentTimeMillis() / 1000L
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.DATE_ADDED, nowSec)
            put(MediaStore.MediaColumns.DATE_MODIFIED, nowSec)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(collection, values)
            ?: throw IOException("تعذر إنشاء سجل الملف في المعرض")

        try {
            val outStream = resolver.openOutputStream(itemUri)
                ?: throw IOException("تعذر فتح مسار الكتابة في المعرض")

            outStream.use { output ->
                sourceFile.inputStream().use { input ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
                output.flush()
            }

            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)

            return SavedMedia(
                uri = itemUri,
                displayPath = "$relativePath/$fileName",
                mimeType = mimeType,
                fileName = fileName
            )
        } catch (t: Throwable) {
            try {
                resolver.delete(itemUri, null, null)
            } catch (_: Throwable) {
            }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaLegacyStorage(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String,
        isAudio: Boolean
    ): SavedMedia {
        val baseDirName = if (isAudio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        val publicBase = Environment.getExternalStoragePublicDirectory(baseDirName)
        val targetDir = File(publicBase, "ZDownloader")
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IOException("تعذر إنشاء مجلد الحفظ: ${targetDir.absolutePath}")
        }

        val destFile = resolveUniqueFile(targetDir, fileName)
        sourceFile.inputStream().use { input ->
            destFile.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }

        MediaScannerConnection.scanFile(
            context.applicationContext,
            arrayOf(destFile.absolutePath),
            arrayOf(mimeType),
            null
        )

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            destFile
        )

        return SavedMedia(
            uri = uri,
            displayPath = "$baseDirName/ZDownloader/${destFile.name}",
            mimeType = mimeType,
            fileName = destFile.name
        )
    }

    private fun resolveUniqueFile(dir: File, desiredName: String): File {
        var candidate = File(dir, desiredName)
        if (!candidate.exists()) return candidate

        val dotIdx = desiredName.lastIndexOf('.')
        val stem = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
        val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""

        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$index$ext")
            index++
        }
        return candidate
    }

    private fun sanitizeFileName(rawStem: String, ext: String): String {
        val cleaned = rawStem
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .take(80)
            .ifBlank { "ZDownloader_${System.currentTimeMillis()}" }
        return "$cleaned.$ext"
    }

    private fun resolveMimeType(ext: String, isAudio: Boolean): String {
        return when (ext) {
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "opus", "ogg" -> "audio/ogg"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            else -> if (isAudio) "audio/mpeg" else "video/mp4"
        }
    }
}
