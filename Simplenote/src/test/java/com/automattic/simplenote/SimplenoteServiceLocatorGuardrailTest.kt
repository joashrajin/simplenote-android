package com.automattic.simplenote

import com.simperium.Simperium
import com.simperium.client.Bucket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Guardrail test ensuring service-locator getters (getSimperium, getNotesBucket, getTagsBucket,
 * getPreferencesBucket, getAccountBucket, isLoggedIn) are not re-added to [Simplenote].
 * Dependencies must be provided via Hilt dependency injection or EntryPoints.
 */
class SimplenoteServiceLocatorGuardrailTest {

    @Test
    fun simplenoteApplicationClassHasNoServiceLocatorGetters() {
        val methodNames = Simplenote::class.java.declaredMethods.map { it.name }.toSet()

        val forbiddenGetters = listOf(
            "getSimperium",
            "getNotesBucket",
            "getTagsBucket",
            "getPreferencesBucket",
            "getAccountBucket",
            "getNoteSyncTimes",
            "isLoggedIn",
            "getUserEmail",
        )

        for (forbidden in forbiddenGetters) {
            assertFalse(
                "Simplenote must not declare service locator method '$forbidden()'. Use Hilt DI instead.",
                methodNames.contains(forbidden)
            )
        }
    }

    // Kotlin turns injected properties into public getters; only internal (name-mangled) ones are allowed.
    @Test
    fun simplenoteApplicationClassExposesNoSyncGraphToJavaCallers() {
        val syncTypes = setOf(Simperium::class.java, SimperiumBuckets::class.java, Bucket::class.java)

        val exposed = Simplenote::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }
            .filter { it.returnType in syncTypes }
            .map { it.name }

        assertEquals(emptyList<String>(), exposed)
    }
}
