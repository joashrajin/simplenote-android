package com.automattic.simplenote.di

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.automattic.simplenote.BackgroundWrites
import com.automattic.simplenote.BuildConfig
import com.automattic.simplenote.R
import com.automattic.simplenote.SimperiumBuckets
import com.automattic.simplenote.SyncTimes
import com.automattic.simplenote.authentication.magiclink.OkHttpMagicLinkRepository
import com.automattic.simplenote.models.Account
import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Preferences
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.repositories.AccountRepository
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.MagicLinkRepository
import com.automattic.simplenote.repositories.NoteSearchDatabase
import com.automattic.simplenote.repositories.NotesRepository
import com.automattic.simplenote.repositories.PreferencesRepository
import com.automattic.simplenote.repositories.SimperiumAccountRepository
import com.automattic.simplenote.repositories.SimperiumCollaboratorsRepository
import com.automattic.simplenote.repositories.SimperiumNotesRepository
import com.automattic.simplenote.repositories.SimperiumPreferencesRepository
import com.automattic.simplenote.repositories.SimperiumSyncStatusRepository
import com.automattic.simplenote.repositories.SimperiumTagsRepository
import com.automattic.simplenote.repositories.SyncStatusRepository
import com.automattic.simplenote.repositories.TagsRepository
import com.automattic.simplenote.utils.crashlogging.CrashLoggingInitializer
import com.simperium.Simperium
import com.simperium.android.GuardedAndroidClient
import com.simperium.android.SearchStatements
import com.simperium.client.Bucket
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DataModule {
    companion object {
        private const val SIMPERIUM_AUTH_PROVIDER = "simplenote.com"

        // The client construction and the static auth provider moved here from Simplenote.onCreate;
        // the heartbeat watchdog stays in Simplenote, which registers itself as the listener. The
        // initializer parameter is ordering-only: Sentry must be live before the client and the
        // buckets are constructed, as it was when onCreate initialized it before all bucket work.
        @Provides
        @Singleton
        fun providesSimperiumClient(
            @ApplicationContext context: Context,
            backgroundWrites: BackgroundWrites,
        ) = GuardedAndroidClient(context, backgroundWrites::guardQueue, backgroundWrites::guardSockets)

        @Provides
        @Singleton
        fun providesNoteSearchDatabase(client: GuardedAndroidClient): NoteSearchDatabase {
            val statements by lazy { SearchStatements(client.database, Note.BUCKET_NAME, Note.Schema()) }
            return NoteSearchDatabase { statements }
        }

        @Provides
        @Singleton
        fun providesSimperium(
            @ApplicationContext context: Context,
            crashLoggingInitializer: CrashLoggingInitializer,
            backgroundWrites: BackgroundWrites,
            client: GuardedAndroidClient,
        ): Simperium = Simperium.newClient(
            BuildConfig.SIMPERIUM_APP_ID,
            BuildConfig.SIMPERIUM_APP_KEY,
            backgroundWrites.guard(client, client.database) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(context, R.string.not_saved_change, Toast.LENGTH_LONG).show()
                }
            },
        ).apply {
            setAuthProvider(SIMPERIUM_AUTH_PROVIDER)
        }

        @Provides
        @Singleton
        fun providesSimperiumBuckets(
            @ApplicationContext context: Context,
            simperium: Simperium,
            client: GuardedAndroidClient,
            backgroundWrites: BackgroundWrites,
        ): SimperiumBuckets = SimperiumBuckets(context, simperium, client::restoredKeys, backgroundWrites)

        @Provides
        @Singleton
        fun providesTagsBucket(buckets: SimperiumBuckets): Bucket<Tag> = buckets.tags

        @Provides
        @Singleton
        fun providesNotesBucket(buckets: SimperiumBuckets): Bucket<Note> = buckets.notes

        @Provides
        @Singleton
        fun providesPreferencesBucket(buckets: SimperiumBuckets): Bucket<Preferences> = buckets.preferences

        @Provides
        @Singleton
        fun providesAccountBucket(buckets: SimperiumBuckets): Bucket<Account> = buckets.account

        @Provides
        @Singleton
        fun providesNoteSyncTimes(buckets: SimperiumBuckets): SyncTimes<Note> = buckets.noteSyncTimes
    }

    // The buckets are constructed once in [SimperiumBuckets] and are never replaced for the life
    // of the process — logout resets and stops them in place (SimperiumAccountRepository.logout) —
    // so singleton repositories hold valid bucket references forever.
    @Binds
    @Singleton
    abstract fun bindsTagsRepository(repository: SimperiumTagsRepository): TagsRepository

    @Binds
    @Singleton
    abstract fun bindsCollaboratorsRepository(repository: SimperiumCollaboratorsRepository): CollaboratorsRepository

    @Binds
    @Singleton
    abstract fun bindsMagicLinkRepository(repository: OkHttpMagicLinkRepository): MagicLinkRepository

    @Binds
    @Singleton
    abstract fun bindsNotesRepository(repository: SimperiumNotesRepository): NotesRepository

    // Singleton with a process-lifetime bucket listener that keeps analyticsSnapshot fresh across
    // local saves, remote syncs, deletions, and logout resets.
    @Binds
    @Singleton
    abstract fun bindsPreferencesRepository(repository: SimperiumPreferencesRepository): PreferencesRepository

    @Binds
    @Singleton
    abstract fun bindsAccountRepository(repository: SimperiumAccountRepository): AccountRepository

    @Binds
    @Singleton
    abstract fun bindsSyncStatusRepository(repository: SimperiumSyncStatusRepository): SyncStatusRepository
}
