package com.termius.clone.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

data class AttachedFileInfo(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val extension: String,
    val isImage: Boolean = false,
    val base64Data: String? = null
)

internal const val IMAGE_UNDECODABLE_NOTICE =
    "【该图片附件因编码格式不被本机支持，未能完成预览转码；已阻止以纯文本方式展开其二进制内容，避免出现乱码。请换用 PNG/JPEG 截图或另存后重新发送。】"

object AttachmentReader {

    fun getFileInfoFromUri(context: Context, uri: Uri): AttachedFileInfo {
        var name = "unknown_file"
        var size = 0L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIndex != -1) name = cursor.getString(nameIndex) ?: name
                    if (sizeIndex != -1) size = cursor.getLong(sizeIndex)
                }
            }
        } catch (_: Exception) {}

        if (name == "unknown_file" || name.isBlank()) {
            uri.lastPathSegment?.let { segment ->
                val clean = segment.substringAfterLast('/')
                if (clean.isNotBlank()) name = clean
            }
        }

        val isImg = ImageUtils.isImageUri(context, uri, name)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val finalName = if (isImg && !name.contains('.')) {
            "$name.jpg"
        } else {
            name
        }

        val base64 = if (isImg) {
            ImageUtils.compressAndEncodeImageUri(context, uri)
        } else {
            null
        }
        return AttachedFileInfo(uri, finalName, size, ext, isImage = isImg, base64Data = base64)
    }

    fun readFileContentText(context: Context, uri: Uri, maxChars: Int = 8000): String {
        return try {
            if (ImageUtils.isImageUri(context, uri)) {
                return IMAGE_UNDECODABLE_NOTICE
            }

            val mimeType = try { context.contentResolver.getType(uri) } catch (_: Exception) { null }
            if (mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("audio/") || mimeType.startsWith("video/") || mimeType.contains("octet-stream") || mimeType.contains("zip"))) {
                return "【检测到该文件为二进制文件，已阻止以纯文本形式读取以防乱码】"
            }

            context.contentResolver.openInputStream(uri)?.use { rawStream ->
                val buffered = BufferedInputStream(rawStream, 8192)
                buffered.mark(512)
                val head = ByteArray(512)
                var headLen = 0
                while (headLen < head.size) {
                    val n = buffered.read(head, headLen, head.size - headLen)
                    if (n <= 0) break
                    headLen += n
                }
                var nullByteCount = 0
                for (i in 0 until headLen) {
                    if (head[i] == 0.toByte()) nullByteCount++
                }
                if (nullByteCount > 2) {
                    return "【检测到该文件包含底层二进制数据，已阻止以文本形式展开以防乱码】"
                }
                buffered.reset()

                val reader = BufferedReader(InputStreamReader(buffered, Charsets.UTF_8))
                val sb = StringBuilder(minOf(maxChars, 4096))
                val charBuf = CharArray(2048)
                while (sb.length < maxChars) {
                    val toRead = minOf(charBuf.size, maxChars - sb.length)
                    val readChars = reader.read(charBuf, 0, toRead)
                    if (readChars == -1) break
                    sb.append(charBuf, 0, readChars)
                }
                val truncated = sb.length >= maxChars && reader.read() != -1
                if (truncated) {
                    sb.toString() + "\n\n...[文件内容过长，TermX 已截取前 $maxChars 字符]..."
                } else {
                    sb.toString()
                }
            } ?: "无法读取文件流"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "读取文件失败: ${e.message}"
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
