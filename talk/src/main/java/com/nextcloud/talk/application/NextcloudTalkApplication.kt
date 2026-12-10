/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2017-2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.nextcloud.talk.application

import android.app.Application
import android.content.ContextWrapper
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.P
import android.util.Log
import androidx.emoji2.text.DefaultEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import androidx.lifecycle.LifecycleObserver
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import autodagger.AutoComponent
import autodagger.AutoInjector
import coil.Coil
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.memory.MemoryCache
import coil.util.DebugLogger
import com.nextcloud.talk.BuildConfig
import com.nextcloud.talk.dagger.modules.BusModule
import com.nextcloud.talk.dagger.modules.ContextModule
import com.nextcloud.talk.dagger.modules.DaosModule
import com.nextcloud.talk.dagger.modules.DatabaseModule
import com.nextcloud.talk.dagger.modules.ManagerModule
import com.nextcloud.talk.dagger.modules.RepositoryModule
import com.nextcloud.talk.dagger.modules.RestModule
import com.nextcloud.talk.dagger.modules.UtilsModule
import com.nextcloud.talk.dagger.modules.ViewModelModule
import com.nextcloud.talk.jobs.CapabilitiesWorker
import com.nextcloud.talk.jobs.SignalingSettingsWorker
import com.nextcloud.talk.logger.LoggerImpl
import com.nextcloud.talk.m9.M9Host
import com.nextcloud.talk.ui.theme.ThemeModule
import com.nextcloud.talk.users.UserManager
import com.nextcloud.talk.utils.NotificationUtils
import com.nextcloud.talk.utils.database.arbitrarystorage.ArbitraryStorageModule
import com.nextcloud.talk.utils.database.user.UserModule
import com.nextcloud.talk.utils.preferences.AppPreferences
import io.reactivex.exceptions.UndeliverableException
import io.reactivex.plugins.RxJavaPlugins
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import org.webrtc.PeerConnectionFactory
import java.io.IOException
import java.net.SocketException
import java.security.Security
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * M9: upstream's `Application` subclass, turned into a context the host app builds on first use.
 *
 * The Talk code reaches for `NextcloudTalkApplication.sharedApplication!!.componentApplication.inject(this)`
 * (162 places), so the name, the Dagger component and the property stay. What changed: it is no longer the
 * process `Application` (the M9 Box app has its own); the app registers itself once, cheaply, in
 * [M9Host.application], and everything here (Dagger graph, Room database, WebRTC, workers) is built the
 * first time the Talk code asks for [sharedApplication] - an opened conversation list, a push, a work
 * request that survived the last process. Nothing is paid by someone who never opens Conversas.
 */
@AutoComponent(
    modules = [
        BusModule::class,
        ContextModule::class,
        DatabaseModule::class,
        RestModule::class,
        UserModule::class,
        ArbitraryStorageModule::class,
        ViewModelModule::class,
        RepositoryModule::class,
        UtilsModule::class,
        ThemeModule::class,
        ManagerModule::class,
        DaosModule::class
    ]
)
@Singleton
@AutoInjector(NextcloudTalkApplication::class)
class NextcloudTalkApplication private constructor(host: Application) :
    ContextWrapper(host),
    LifecycleObserver {
    //region Fields (components)
    lateinit var componentApplication: NextcloudTalkApplicationComponent
        private set
    //endregion

    //region Getters

    @Inject
    lateinit var appPreferences: AppPreferences

    @Inject
    lateinit var okHttpClient: OkHttpClient

    @Inject
    lateinit var userManager: UserManager

    @Inject
    lateinit var logger: LoggerImpl
    //endregion

    private fun initializeWebRtc() {
        try {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(this)
                    .createInitializationOptions()
            )
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, e)
        }
    }

    // M9: was Application.onCreate; called once, by [sharedApplication], with [instance] already set
    private fun initialize() {
        Log.d(TAG, "initialize")

        RxJavaPlugins.setErrorHandler { e ->
            var throwable: Throwable = if (e is UndeliverableException) e.cause ?: e else e
            if (throwable is IOException || throwable is SocketException) {
                Log.w(TAG, "Undeliverable network exception ignored", throwable)
                return@setErrorHandler
            }
            Thread.currentThread().uncaughtExceptionHandler
                ?.uncaughtException(Thread.currentThread(), throwable)
        }

        initializeWebRtc()
        buildComponent()

        Security.insertProviderAt(Conscrypt.newProvider(), 1)

        componentApplication.inject(this)

        // The Talk screens load avatars and previews through Coil's process-wide loader (context.imageLoader),
        // which needs the SVG/GIF decoders and the Talk's OkHttp client, so it is set here, as upstream does.
        // M9: the app uses Coil in a single place (the document scan list, local files), so sharing it is safe.
        Coil.setImageLoader(imageLoader())
        initWorkers()

        // M9: the emoji font is the one Google Play services downloads, not the bundled one (9.4 MB in the app
        // download). Without Play services create() returns null: no EmojiCompat, and the system draws the emoji.
        // The load is asynchronous and may fail; every use goes through SafeEmoji.
        DefaultEmojiCompatConfig.create(this)?.let { config ->
            config.setReplaceAll(true)
            EmojiCompat.init(config)
        }

        NotificationUtils.registerNotificationChannels(applicationContext, appPreferences)
    }

    private fun initWorkers() {
        // M9: no AccountRemovalWorker (the app removes the account and the Talk data with it)
        val capabilitiesUpdateWork = OneTimeWorkRequest.Builder(CapabilitiesWorker::class.java).build()
        val signalingSettingsWork = OneTimeWorkRequest.Builder(SignalingSettingsWorker::class.java).build()
        // M9: no WebsocketConnectionsWorker. It opened a signaling websocket per account as soon as the Talk was
        // mounted and kept reconnecting in the background; the app has the push for that, and a chat or a call opens
        // its own websocket when it needs one.
        WorkManager.getInstance(applicationContext)
            .beginWith(capabilitiesUpdateWork)
            .then(signalingSettingsWork)
            .enqueue()

        val periodicCapabilitiesUpdateWork = PeriodicWorkRequest.Builder(
            CapabilitiesWorker::class.java,
            HALF_DAY,
            TimeUnit.HOURS
        ).build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            "DailyCapabilitiesUpdateWork",
            ExistingPeriodicWorkPolicy.REPLACE,
            periodicCapabilitiesUpdateWork
        )
    }

    //region Protected methods
    protected fun buildComponent() {
        componentApplication = DaggerNextcloudTalkApplicationComponent.builder()
            .busModule(BusModule())
            .contextModule(ContextModule(applicationContext))
            .databaseModule(DatabaseModule())
            .restModule(RestModule(applicationContext))
            .arbitraryStorageModule(ArbitraryStorageModule())
            .build()
    }

    /** The image loader for the Talk screens: its OkHttp client (authenticated avatars and previews), SVG and GIF. */
    fun imageLoader(): ImageLoader {
        val imageLoaderBuilder = ImageLoader.Builder(applicationContext)
            .memoryCache {
                // Use 50% of the application's available memory.
                MemoryCache.Builder(applicationContext).maxSizePercent(FIFTY_PERCENT).build()
            }
            // M9: disk cache in a known folder (Coil's default is image_cache in the app's cache dir) so it goes with the account
            .diskCache {
                coil.disk.DiskCache.Builder().directory(com.nextcloud.talk.m9.TalkCaches.imageDir(applicationContext)).build()
            }
            .crossfade(true) // Show a short crossfade when loading images from network or disk into an ImageView.
            .components {
                if (SDK_INT >= P) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(SvgDecoder.Factory())
            }

        if (BuildConfig.DEBUG) {
            imageLoaderBuilder.logger(DebugLogger())
        }

        imageLoaderBuilder.okHttpClient(okHttpClient)

        return imageLoaderBuilder.build()
    }

    companion object {
        private val TAG = NextcloudTalkApplication::class.java.simpleName
        const val FIFTY_PERCENT = 0.5
        const val HALF_DAY: Long = 12
        const val CIPHER_V4_MIGRATION: Int = 7

        @Volatile
        private var instance: NextcloudTalkApplication? = null

        /**
         * M9: the Talk context, built on first use from the host app registered in [M9Host.application].
         * Null only when the host never registered (a bug in the host, not a state to handle).
         */
        val sharedApplication: NextcloudTalkApplication?
            get() = instance ?: synchronized(this) {
                instance ?: M9Host.application?.let { host ->
                    NextcloudTalkApplication(host).also {
                        instance = it // before initialize(): the graph being built asks for sharedApplication
                        it.initialize()
                    }
                }
            }

        @Volatile
        var pendingLockCheck = true
    }
}
