package com.saile.shub

import android.app.Application
import com.saile.shub.data.device.DeviceIdentity
import com.saile.shub.data.device.Enrollment
import com.saile.shub.data.device.ServerConfig
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.field.FieldDatabase
import com.saile.shub.data.field.FieldHost
import com.saile.shub.data.field.FieldRepository
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.ManifestVerifier
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.feature.sync.SyncHost
import com.saile.shub.feature.sync.SyncManager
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
    val identity = DeviceIdentity(app)
    val http = SyncHttp(app, config, identity)
    private val verifier = ManifestVerifier(config.manifestPublicKey)
    private val store = RegionStore(app)
    val offline = OfflineData(store, verifier)
    val field = FieldRepository(FieldDatabase.create(app).dao(), http)

    val sync = SyncManager(
        context = app,
        identity = identity,
        http = http,
        enrollment = Enrollment(identity, http, config),
        packages = PackageSync(http, store, verifier),
        store = store,
        offline = offline,
        updater = AppUpdater(http, verifier, config, File(app.filesDir, "updates")),
        field = field,
        scope = scope,
    )

    init {
        scope.launch(Dispatchers.IO) { offline.reload() }   // abre os bancos da região fora da thread principal
    }
}

class ShubApp : Application(), SyncHost, FieldHost {
    lateinit var container: AppContainer
        private set

    override val syncManager: SyncManager get() = container.sync
    override val fieldRepository: FieldRepository get() = container.field

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
