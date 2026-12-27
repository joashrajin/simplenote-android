package com.automattic.simplenote

import kotlinx.coroutines.CoroutineExceptionHandler
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Prints every exception a coroutine leaves uncaught in a unit test. kotlinx-coroutines-test keeps such an exception
 * for the next runTest to fail with, and the build's log names that test but neither the exception nor its source.
 * Loaded through META-INF/services. It only prints: the other handlers get the exception as before.
 */
class PrintingCoroutineExceptionHandler :
    AbstractCoroutineContextElement(CoroutineExceptionHandler),
    CoroutineExceptionHandler {
    override fun handleException(context: CoroutineContext, exception: Throwable) {
        runCatching {
            val trace = StringWriter().also { exception.printStackTrace(PrintWriter(it, true)) }
            // Past System.err, which Gradle files under a test's report and leaves out of the build's log.
            val log = PrintStream(FileOutputStream(FileDescriptor.err), true)
            log.print(
                "Uncaught in a coroutine, on thread ${Thread.currentThread().name}, " +
                    "while running ${runningTest() ?: "an unknown test"}: $trace"
            )
        }
    }

    // The test's own frames are on the stack of one of the threads, unless it is between tests.
    private fun runningTest(): String? = Thread.getAllStackTraces().values.asSequence()
        .flatMap { stack -> stack.reversed().asSequence() }
        .firstOrNull { TEST_CLASS.matches(it.className) }
        ?.let { "${it.className}.${it.methodName}" }

    private companion object {
        val TEST_CLASS = Regex("""com\.automattic\..*Test(\$.*)?""")
    }
}
