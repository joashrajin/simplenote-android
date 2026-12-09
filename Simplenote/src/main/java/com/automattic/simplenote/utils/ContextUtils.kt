package com.automattic.simplenote.utils

import android.content.Context
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

object ContextUtils {
    @JvmStatic
    fun readCssFile(context: Context, css: String): String? {
        var stream: InputStream? = null
        var reader: BufferedReader? = null
        val builder = StringBuilder()

        return try {
            stream = context.resources.assets.open(css)
            reader = BufferedReader(InputStreamReader(stream))

            var line: String?
            while (reader.readLine().also { line = it } != null) {
                builder.append(line)
                builder.append('\n')
            }

            builder.toString()
        } catch (_: IOException) {
            null
        } finally {
            // Preserve successful reads when cleanup fails.
            try {
                if (reader != null) {
                    reader.close()
                } else {
                    stream?.close()
                }
            } catch (_: IOException) {
            }
        }
    }
}
