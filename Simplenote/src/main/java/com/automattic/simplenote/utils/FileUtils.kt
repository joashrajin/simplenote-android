package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.BufferedReader
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Locale

object FileUtils {

    private val IMPORTABLE_EXTENSIONS = setOf("json", "md", "markdown", "txt")

    @JvmStatic
    @Throws(IOException::class)
    fun openInputStream(context: Context, uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("Unable to open input stream")

    @JvmStatic
    @Throws(IOException::class)
    fun openReader(context: Context, uri: Uri): BufferedReader =
        BufferedReader(InputStreamReader(openInputStream(context, uri), Charsets.UTF_8))

    @JvmStatic
    @Throws(IOException::class)
    fun readFile(context: Context, uri: Uri): String = readText(openReader(context, uri))

    /** The text of [reader] with every line ending as a newline; closes it. */
    @JvmStatic
    @Throws(IOException::class)
    fun readText(reader: BufferedReader): String = buildString {
        reader.use {
            it.forEachLine { line ->
                append(line)
                append("\n")
            }
        }
    }

    /**
     * The type to import [uri] as. A file name only counts when it ends in a type that can be imported, and never
     * against a provider that calls the file JSON or Markdown: `Meeting v1.2` served as text stays a text file.
     */
    @JvmStatic
    fun getFileExtension(context: Context, uri: Uri): String? {
        val providerType = getProviderExtension(context, uri)
        if (providerType == "json" || providerType == "md" || providerType == "markdown") {
            return providerType
        }
        return getDisplayNameExtension(context, uri)?.takeIf { it in IMPORTABLE_EXTENSIONS }
            ?: extractExtension(uri.lastPathSegment ?: uri.path)?.takeIf { it in IMPORTABLE_EXTENSIONS }
            ?: providerType
    }

    /** The type the provider's MIME type stands for, whatever the file is called. */
    @JvmStatic
    fun getProviderExtension(context: Context, uri: Uri): String? {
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
