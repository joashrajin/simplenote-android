package com.automattic.simplenote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Pins the Java-facing method shapes of [Simplenote] that a Kotlin conversion could change: analyticsIsEnabled stays
 * a static method, and the instance queries keep their Java names. SimplenoteCharacterizationTest pins the constants.
 */
class SimplenoteStaticApiTest {
    @Test
    fun analyticsIsEnabledIsStaticAndDefaultsToEnabledWithoutAnApplication() {
        val method = Simplenote::class.java.getMethod("analyticsIsEnabled")

        assertTrue(Modifier.isStatic(method.modifiers))
        assertEquals(Boolean::class.javaPrimitiveType, method.returnType)
        assertEquals(true, method.invoke(null))
    }

    @Test
    fun instanceQueriesKeepTheirJavaNames() {
        listOf("isInBackground", "bucketsAreInitialized").forEach { name ->
            val method = Simplenote::class.java.getMethod(name)
            assertEquals(name, Boolean::class.javaPrimitiveType, method.returnType)
            assertTrue(name, !Modifier.isStatic(method.modifiers))
        }
    }
}
