package com.saile.shub

import android.app.Application
import com.saile.shub.data.device.LegacyIdentity
import com.saile.shub.data.device.ServerConfig
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.ManifestVerifier
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.feature.sync.SyncHost
import com.saile.shub.feature.sync.SyncManager
import com.saile.shub.feature.sync.SyncPrefs
import com.saile.shub.feature.sync.UpdateScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Injeção de dependência manual: um grafo pequeno, explícito e sem reflexão. */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val config = ServerConfig(
        baseUrl = BuildConfig.SYNC_SERVER_URL,
        manifestPublicKey = BuildConfig.MANIFEST_PUBLIC_KEY,
        appVersionName = BuildConfig.VERSION_NAME,
        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
    )
    val http = SyncHttp(app, config)
    private val verifier = ManifestVerifier(config.manifestPublicKey)
    private val store = RegionStore(app)
    val syncPrefs = SyncPrefs(app)
    val offline = OfflineData(store, verifier)

    val sync = SyncManager(
        context = app,
        http = http,
        packages = PackageSync(http, store, verifier, cacheDir = File(app.filesDir, "catalog"), channel = { syncPrefs.value.channel }),
        store = store,
        offline = offline,
        updater = AppUpdater(http, verifier, config, File(app.filesDir, "updates")),
        scope = scope,
        prefs = syncPrefs,
    )

    init {
        // atualização automática: agenda agora e reagenda quando os ajustes mudam
        UpdateScheduler.schedule(app, syncPrefs.value)
        sync.onSettingsChanged = { UpdateScheduler.schedule(app, it) }
        scope.launch(Dispatchers.IO) {
            // 2.9.0: satélite, municípios e mapa da raiz saíram; o que sobrou deles no disco sai antes de abrir os bancos
            runCatching { store.cleanupLegacy() }
            offline.reload()   // abre os bancos da região fora da thread principal
        }
        scope.launch(Dispatchers.IO) { LegacyIdentity.cleanup(app) }   // restos da ativação do 2.1.0
    }
}

class ShubApp : Application(), SyncHost {
    lateinit var container: AppContainer
        private set

    override val syncManager: SyncManager get() = container.sync

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
