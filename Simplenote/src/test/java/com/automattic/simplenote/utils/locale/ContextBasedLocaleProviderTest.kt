package com.automattic.simplenote.utils.locale

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ContextBasedLocaleProviderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun providesTheLocaleFromTheContextResources() {
        assertEquals(Locale.FRENCH, providerFor(Locale.FRENCH).provideLocale())
    }

    @Test
    fun providesOnlyTheFirstLocaleWhenSeveralAreConfigured() {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList(Locale.JAPAN, Locale.US))

        val provider = ContextBasedLocaleProvider(context.createConfigurationContext(configuration))

        assertEquals(Locale.JAPAN, provider.provideLocale())
    }

    @Test
    fun anEmptyLocaleConfigurationUnexpectedlyFallsBackToTheDefaultLocale() {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.getEmptyLocaleList())

        val provider = ContextBasedLocaleProvider(context.createConfigurationContext(configuration))

        assertEquals(Locale.US, provider.provideLocale())
    }

    private fun providerFor(locale: Locale): ContextBasedLocaleProvider {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(locale)
        return ContextBasedLocaleProvider(context.createConfigurationContext(configuration))
    }
}
