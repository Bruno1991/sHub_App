package com.saile.shub.feature.sync

import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.NetKind
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.device.ServerConfig
import com.saile.shub.data.device.SyncTransport
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.ManifestVerifier
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import kotlin.concurrent.thread

class SyncManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Exchange(val path: String) {
        var status = 200
        var body = ByteArray(0)
        var contentType = "application/json"
    }

    private lateinit var server: ServerSocket
    @Volatile private var handler: (Exchange) -> Unit = { it.status = 404 }

    private val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val pubKeyB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)
    private val verifier = ManifestVerifier(pubKeyB64)

    private val netFlow = MutableStateFlow(NetKind.NONE)
    private val transport = object : SyncTransport {
        override fun open(method: String, pathAndQuery: String, body: ByteArray, access: NetAccess): HttpURLConnection {
            if (!usable(access)) throw NoWifiException()
            return (URL("http://127.0.0.1:${server.localPort}$pathAndQuery").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 5_000
                readTimeout = 5_000
            }
        }
        override fun usable(access: NetAccess) = netFlow.value == NetKind.WIFI || (netFlow.value.online && access.mobile.value)
        override fun observeUsable(access: NetAccess): Flow<Boolean> = combine(netFlow, access.mobile) { n, m ->
            n == NetKind.WIFI || (n.online && m)
        }
    }

    private lateinit var scope: CoroutineScope
    private lateinit var updatesDir: File
    private lateinit var store: RegionStore
    private lateinit var prefs: SyncPrefs
    private lateinit var manager: SyncManager

    @Before fun setUp() {
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use(::serveSocket) }
            }
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        updatesDir = tmp.newFolder("updates")
        val cacheDir = tmp.newFolder("catalog")
        val regionsDir = tmp.newFolder("regions")
        store = RegionStore(regionsDir, object : RegionStore.Pref {
            private var v: String? = null
            override fun get() = v
            override fun set(value: String?) { v = value }
        })
        val memPrefs = HashMap<String, Boolean>()
        prefs = SyncPrefs(object : SyncPrefs.Store {
            override fun getBoolean(key: String, default: Boolean) = memPrefs[key] ?: default
            override fun putBoolean(key: String, value: Boolean) { memPrefs[key] = value }
        })
        val config = ServerConfig("https://127.0.0.1", pubKeyB64, "2.9.0", 20900L)
        val packages = PackageSync(transport, store, verifier, cacheDir = cacheDir, channel = { prefs.value.channel })
        val offline = OfflineData(store, verifier)
        val updater = AppUpdater(transport, verifier, config, updatesDir)
        manager = SyncManager(
            context = null,
            transport = transport,
            observeKind = { netFlow },
            packages = packages,
            store = store,
            offline = offline,
            updater = updater,
            scope = scope,
            prefs = prefs,
        )
    }

    @After fun tearDown() {
        scope.cancel()
        server.close()
    }

    private fun serveSocket(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val requestLine = input.readLine() ?: return
        val path = requestLine.split(" ").getOrNull(1) ?: "/"
        while (true) {
            val line = input.readLine() ?: return
            if (line.isEmpty()) break
        }
        val ex = Exchange(path).also(handler)
        val out = socket.getOutputStream()
        val head = "HTTP/1.1 ${ex.status} OK\r\nContent-Type: ${ex.contentType}\r\nContent-Length: ${ex.body.size}\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        out.write(ex.body)
        out.flush()
    }

    private fun sign(raw: ByteArray): String {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(keyPair.private)
        sig.update(raw)
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    private fun signedRegion(uf: String, name: String, version: String): JSONObject {
        val raw = JSONObject()
            .put("schema", 1)
            .put("region", uf)
            .put("name", name)
            .put("version", version)
            .put("bounds", JSONArray("[-66.8,-13.7,-59.8,-8.0]"))
            .put("center", JSONArray("[-63.4,-10.8,6.5]"))
            .put("files", JSONArray())
            .toString()
            .toByteArray(Charsets.UTF_8)
        return JSONObject()
            .put("uf", uf)
            .put("name", name)
            .put("version", version)
            .put("size", 0L)
            .put("manifest", Base64.getEncoder().encodeToString(raw))
            .put("signature", sign(raw))
            .put("links", JSONObject())
    }

    private fun signedApp(versionCode: Long, versionName: String, bytes: ByteArray, link: String = "/download/app_apk"): JSONObject {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val raw = JSONObject()
            .put("package", "com.saile.shub")
            .put("versionCode", versionCode)
            .put("versionName", versionName)
            .put("size", bytes.size.toLong())
            .put("sha256", sha)
            .toString()
            .toByteArray(Charsets.UTF_8)
        return JSONObject()
            .put("manifest", Base64.getEncoder().encodeToString(raw))
            .put("signature", sign(raw))
            .put("link", link)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun `checkCatalog updates apkReady when matching apk exists and clears it when removed or superseded`() = runBlocking {
        val apkBytesV1 = "apk-binary-v1".toByteArray()
        val shaV1 = sha256(apkBytesV1)
        val apkFileV1 = File(updatesDir, "sHub-20901-${shaV1.take(12)}.apk").apply { writeBytes(apkBytesV1) }

        var catalogJson = JSONObject()
            .put("regions", JSONArray().put(signedRegion("RO", "Rondônia", "2026.12.01.0800")))
            .put("app", signedApp(20901L, "2.9.1", apkBytesV1))
            .toString()
            .toByteArray()

        handler = { ex ->
            ex.body = catalogJson
        }
        netFlow.value = NetKind.WIFI

        manager.refresh()
        withTimeout(5_000) { manager.state.first { it.lastCheck != null && !it.working } }
        assertEquals(apkFileV1, manager.state.value.apkReady)
        assertEquals("2.9.1", manager.state.value.appUpdate?.manifest?.versionName)

        // Nova versão no servidor sem APK correspondente em disco: apkReady deve voltar a null
        val apkBytesV2 = "apk-binary-v2".toByteArray()
        catalogJson = JSONObject()
            .put("regions", JSONArray().put(signedRegion("RO", "Rondônia", "2026.12.01.0800")))
            .put("app", signedApp(20902L, "2.9.2", apkBytesV2))
            .toString()
            .toByteArray()

        manager.refresh()
        withTimeout(5_000) { manager.state.first { it.appUpdate?.manifest?.versionName == "2.9.2" && !it.working } }
        assertNull("apkReady antigo não pode permanecer quando appUpdate muda", manager.state.value.apkReady)

        // Sem atualização de app no catálogo: appUpdate e apkReady devem ficar null
        catalogJson = JSONObject()
            .put("regions", JSONArray().put(signedRegion("RO", "Rondônia", "2026.12.01.0800")))
            .put("app", JSONObject.NULL)
            .toString()
            .toByteArray()

        manager.refresh()
        withTimeout(5_000) { manager.state.first { it.appUpdate == null && !it.working } }
        assertNull(manager.state.value.apkReady)
    }

    @Test fun `fetchApp rejects stale apk when appUpdate changes mid-download`() = runBlocking {
        val apkV1 = "apk-v1-payload".toByteArray()
        val apkV2 = "apk-v2-payload".toByteArray()
        val downloadStarted = CompletableDeferred<Unit>()
        val releaseDownload = CompletableDeferred<Unit>()

        val catV1 = JSONObject()
            .put("regions", JSONArray())
            .put("app", signedApp(20901L, "2.9.1", apkV1, "/download/v1"))
            .toString()
            .toByteArray()
        val catV2 = JSONObject()
            .put("regions", JSONArray())
            .put("app", signedApp(20902L, "2.9.2", apkV2, "/download/v2"))
            .toString()
            .toByteArray()

        handler = { ex ->
            when {
                ex.path.startsWith("/catalog") -> ex.body = if (ex.path.contains("canal=teste")) catV2 else catV1
                ex.path == "/download/v1" -> {
                    downloadStarted.complete(Unit)
                    runBlocking { releaseDownload.await() }
                    ex.contentType = "application/octet-stream"
                    ex.body = apkV1
                }
                else -> ex.status = 404
            }
        }
        netFlow.value = NetKind.WIFI

        manager.refresh()
        withTimeout(5_000) { manager.state.first { it.appUpdate?.manifest?.versionName == "2.9.1" && !it.working } }

        manager.request(listOf(DownloadTarget.app("2.9.1", apkV1.size.toLong())))
        withTimeout(5_000) { downloadStarted.await() }

        // Troca o canal para teste enquanto o download do APK v1 ainda está em andamento
        manager.updateSettings { it.copy(testerMode = true, testChannel = true) }
        releaseDownload.complete(Unit)

        withTimeout(5_000) {
            manager.state.first { !it.working && it.appUpdate?.manifest?.versionName == "2.9.2" }
        }
        assertNull("apkReady da versão antiga não pode ser gravado após troca de canal", manager.state.value.apkReady)
        assertFalse(File(updatesDir, "sHub-20901-${sha256(apkV1).take(12)}.apk").exists())
    }

    @Test fun `updateSettings channel switch while busy cancels stale refresh and repopulates regions`() = runBlocking {
        val prodStarted = CompletableDeferred<Unit>()
        val releaseProd = CompletableDeferred<Unit>()

        val prodCatalog = JSONObject()
            .put("regions", JSONArray().put(signedRegion("RO", "Rondônia Prod", "2026.12.01.0800")))
            .toString()
            .toByteArray()
        val testCatalog = JSONObject()
            .put("regions", JSONArray().put(signedRegion("MT", "Mato Grosso Teste", "2026.12.02.0900")))
            .toString()
            .toByteArray()

        handler = { ex ->
            if (ex.path.contains("canal=teste")) {
                ex.body = testCatalog
            } else {
                prodStarted.complete(Unit)
                runBlocking { releaseProd.await() }
                ex.body = prodCatalog
            }
        }
        netFlow.value = NetKind.WIFI

        manager.refresh()
        withTimeout(5_000) { prodStarted.await() }
        assertTrue(manager.state.value.working)

        // Troca de canal enquanto checkCatalog de produção ainda está em curso
        manager.updateSettings { it.copy(testerMode = true, testChannel = true) }
        releaseProd.complete(Unit)

        withTimeout(5_000) {
            manager.state.first { !it.working && it.regions.isNotEmpty() }
        }
        assertEquals(listOf("MT"), manager.state.value.regions.map { it.uf })
        assertNotNull(manager.state.value.lastCheck)
    }
}
