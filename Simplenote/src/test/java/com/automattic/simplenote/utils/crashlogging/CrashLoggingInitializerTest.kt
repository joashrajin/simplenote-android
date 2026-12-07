package com.automattic.simplenote.utils.crashlogging

import com.automattic.android.tracks.crashlogging.CrashLogging
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.times
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import javax.inject.Singleton

class CrashLoggingInitializerTest {
    @Test
    fun constructingTheInitializerInitializesCrashLoggingImmediately() {
        val crashLogging = mock<CrashLogging>()

        CrashLoggingInitializer(crashLogging)

        verify(crashLogging).initialize()
        verifyNoMoreInteractions(crashLogging)
    }

    @Test
    fun everyNewInstanceInitializesAgainSingletonScopeIsAppliedByTheGraph() {
        val crashLogging = mock<CrashLogging>()

        CrashLoggingInitializer(crashLogging)
        CrashLoggingInitializer(crashLogging)

        verify(crashLogging, times(2)).initialize()
        verifyNoMoreInteractions(crashLogging)
    }

    @Test
    fun initializerIsScopedAsASingleton() {
        assertTrue(CrashLoggingInitializer::class.java.isAnnotationPresent(Singleton::class.java))
    }
}
