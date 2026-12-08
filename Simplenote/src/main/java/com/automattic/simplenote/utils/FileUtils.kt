package com.automattic.simplenote.utils

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import java.io.BufferedReader
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStreamReader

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
        return MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri))
    }
}
