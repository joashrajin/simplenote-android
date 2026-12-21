package com.automattic.simplenote.heapprobe

import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import javax.management.ObjectName

// Temporary: writes what the unit test JVM still holds when it exits. The next commits revert it.
class HeapProbeTest {
    @Test
    fun registerExitReport() {
        synchronized(HeapProbeTest::class.java) {
            if (registered) return
            registered = true
        }
        Runtime.getRuntime().addShutdownHook(Thread { writeReport() })
    }

    private fun writeReport() {
        val dir = File("build/heap-probe").apply { mkdirs() }
        val server = ManagementFactory.getPlatformMBeanServer()
        val command = ObjectName("com.sun.management:type=DiagnosticCommand")
        val histogram = server.invoke(
            command,
            "gcClassHistogram",
            arrayOf<Any>(arrayOf<String>()),
            arrayOf("[Ljava.lang.String;")
        ) as String
        val lines = histogram.lines()
        val report = StringBuilder()
        report.appendLine("== top classes")
        lines.take(60).forEach { report.appendLine(it) }
        report.appendLine("== app classes")
        lines.filter { it.contains("com.automattic") || it.contains("com.simperium") }.take(80)
            .forEach { report.appendLine(it) }
        report.appendLine("== threads")
        Thread.getAllStackTraces().entries
            .groupBy { (thread, frames) ->
                val top = frames.take(6).joinToString(" < ") { "${it.className}.${it.methodName}" }
                "${thread.name.replace(Regex("\\d+"), "#")} daemon=${thread.isDaemon} | $top"
            }
            .entries.sortedByDescending { it.value.size }
            .forEach { report.appendLine("${it.value.size}x ${it.key}") }
        File(dir, "report.txt").writeText(report.toString())
        server.invoke(
            ObjectName("com.sun.management:type=HotSpotDiagnostic"),
            "dumpHeap",
            arrayOf<Any>(File(dir, "heap.hprof").absolutePath, true),
            arrayOf("java.lang.String", "boolean")
        )
    }

    private companion object {
        var registered = false
    }
}
