package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.BufferedReader
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStreamReader
import java.util.Locale

object FileUtils {

    @JvmStatic
    @Throws(IOException::class)
    fun readFile(context: Context, uri: Uri): String = buildString {
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("Unable to open input stream")

        BufferedReader(InputStreamReader(inputStream)).use { reader ->
            reader.forEachLine { line ->
                append(line)
                append("\n")
            }
        }
    }

    @JvmStatic
    fun getFileExtension(context: Context, uri: Uri): String? {
        getDisplayNameExtension(context, uri)?.let { return it }
        extractExtension(uri.lastPathSegment ?: uri.path)?.let { return it }

        val mimeType = context.contentResolver.getType(uri) ?: return null
        return MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.lowercase(Locale.ROOT)
    }

    private fun getDisplayNameExtension(context: Context, uri: Uri): String? {
        val cursor = try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )
        } catch (_: Exception) {
            null
        } ?: return null

        return cursor.use {
            if (!it.moveToFirst()) {
                return@use null
            }
            val columnIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (columnIndex < 0 || it.isNull(columnIndex)) {
                return@use null
            }
            extractExtension(it.getString(columnIndex))
        }
    }

    private fun extractExtension(name: String?): String? {
        if (name.isNullOrBlank()) {
            return null
        }
        val fileName = name.substringAfterLast('/').substringAfterLast('\\')
        val dotIndex = fileName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex == fileName.lastIndex) {
            return null
        }
        return fileName.substring(dotIndex + 1)
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.lowercase(Locale.ROOT)
    }
}
