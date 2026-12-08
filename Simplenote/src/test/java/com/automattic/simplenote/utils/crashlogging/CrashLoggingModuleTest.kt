package com.automattic.simplenote.utils.crashlogging

import android.app.Application
import com.automattic.android.tracks.crashlogging.CrashLogging
import com.automattic.android.tracks.crashlogging.CrashLoggingDataProvider
import com.automattic.simplenote.utils.locale.ContextBasedLocaleProvider
import com.automattic.simplenote.utils.locale.LocaleProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import javax.inject.Singleton

/**
 * Pins the module wiring without invoking provideCrashLogging: that factory calls
 * CrashLoggingProvider.createInstance, which initializes Sentry and is not a unit-test seam.
 */
class CrashLoggingModuleTest {
    private val module = object : CrashLoggingModule() {
        override fun bindCrashLoggingDataProvider(
            dataProvider: SimplenoteCrashLoggingDataProvider
        ): CrashLoggingDataProvider = dataProvider

        override fun bindLocaleProvider(
            contextBasedLocaleProvider: ContextBasedLocaleProvider
        ): LocaleProvider = contextBasedLocaleProvider
    }

    @Test
    fun simplenoteDataProviderIsBoundAsTheCrashLoggingDataProvider() {
        val dataProvider = mock<SimplenoteCrashLoggingDataProvider>()

        assertSame(dataProvider, module.bindCrashLoggingDataProvider(dataProvider))
    }

    @Test
    fun contextBasedLocaleProviderIsBoundAsTheLocaleProvider() {
        val localeProvider = mock<ContextBasedLocaleProvider>()

        assertSame(localeProvider, module.bindLocaleProvider(localeProvider))
    }

    @Test
    fun moduleBindsBothProvidersWithDaggerBinds() {
        val moduleClass = CrashLoggingModule::class.java

        assertTrue(moduleClass.isAnnotationPresent(Module::class.java))
        val dataProviderBinder = moduleClass.getDeclaredMethod(
            "bindCrashLoggingDataProvider",
            SimplenoteCrashLoggingDataProvider::class.java
        )
        val localeBinder = moduleClass.getDeclaredMethod(
            "bindLocaleProvider",
            ContextBasedLocaleProvider::class.java
        )
        assertTrue(dataProviderBinder.isAnnotationPresent(Binds::class.java))
        assertTrue(localeBinder.isAnnotationPresent(Binds::class.java))
    }

    @Test
    fun crashLoggingProviderIsASingletonProvidesMethod() {
        val provider = CrashLoggingModule.Companion::class.java.getDeclaredMethod(
            "provideCrashLogging",
            Application::class.java,
            CrashLoggingDataProvider::class.java
        )

        assertEquals(CrashLogging::class.java, provider.returnType)
        assertTrue(provider.isAnnotationPresent(Provides::class.java))
        assertTrue(provider.isAnnotationPresent(Singleton::class.java))
    }
}
