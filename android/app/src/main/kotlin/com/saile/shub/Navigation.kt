package com.saile.shub

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.data.packages.InstalledRegion
import com.saile.shub.feature.camera.CameraScreen
import com.saile.shub.feature.camera.OfflinePlace
import com.saile.shub.feature.gis.GisScreen
import com.saile.shub.feature.home.AppSettingsInfo
import com.saile.shub.feature.home.AppSettingsScreen
import com.saile.shub.feature.home.HomeScreen
import com.saile.shub.feature.home.HomeStatus
import com.saile.shub.feature.home.Tool
import com.saile.shub.feature.sync.SyncScreen
import com.saile.shub.feature.sync.UpdateSummary
import com.saile.shub.feature.sync.UpdatesModel

sealed interface Screen {
    /** Nome guardado no estado salvo (a pilha sobrevive à recriação da tela e à morte do processo). */
    val id: String

    data object Home : Screen { override val id = "home" }
    data object Sync : Screen { override val id = "sync" }
    data object Settings : Screen { override val id = "settings" }
    data object Gis : Screen { override val id = "gis" }
    data object Camera : Screen { override val id = "camera" }

    companion object {
        private val all = listOf(Home, Sync, Settings, Gis, Camera)
        fun of(id: String): Screen? = all.firstOrNull { it.id == id }
    }
}

/** Navegação simples por pilha (poucas telas, sem dependência extra). */
class Navigator(initial: List<Screen> = listOf(Screen.Home)) {
    val stack = mutableStateListOf<Screen>().apply { addAll(initial.ifEmpty { listOf(Screen.Home) }) }
    val current: Screen get() = stack.last()
    fun push(s: Screen) { if (current != s) stack.add(s) }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false

    companion object {
        /** Pilha salva como os nomes das telas: o Android recria a tela (ou o processo) e o usuário volta onde estava. */
        val Saver = listSaver<Navigator, String>(
            save = { nav -> nav.stack.map { it.id } },
            restore = { ids -> Navigator(ids.mapNotNull(Screen::of)) },
        )
    }
}

@Composable
fun ShubNavHost(container: AppContainer) {
    val nav = rememberSaveable(saver = Navigator.Saver) { Navigator() }
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    val region by container.offline.active.collectAsStateWithLifecycle()
    val dataReady by container.offline.ready.collectAsStateWithLifecycle()
    val sync by container.sync.state.collectAsStateWithLifecycle()
    val syncSettings by container.sync.settings.collectAsStateWithLifecycle()
    val version = BuildConfig.VERSION_NAME
    // uma regra só para "há atualização" (ponto na engrenagem, aviso da Home e Configurações): o modelo da tela
    val updates = remember(sync.regions, sync.map, sync.appUpdate, sync.apkReady, sync.lastCheck, region?.uf) {
        UpdatesModel.from(sync, region?.uf, version)
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(nav.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "nav") { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    region = region,
                    status = HomeStatus(
                        online = sync.online, network = sync.net.label, busyTask = sync.activity, lastCheck = sync.lastCheck,
                        message = sync.message, isError = sync.isError,
                        updatesAvailable = updates.hasUpdates,
                        newAppVersion = sync.appUpdate?.manifest?.versionName,
                        // só versão realmente mais nova (de qualquer base ou município baixado); arquivo faltando não entra
                        newDataVersion = sync.regions.filter { it.installedVersion != null }
                            .mapNotNull(UpdateSummary::newDataLabel).joinToString(", ").ifEmpty { null },
                        installedAreas = sync.installedAreas,
                        storageUsed = sync.storageUsed,
                    ),
                    appVersion = version,
                    onOpen = {
                        nav.push(
                            when (it) {
                                Tool.GIS -> Screen.Gis
                                Tool.CAMERA -> Screen.Camera
                            }
                        )
                    },
                    onSync = { nav.push(Screen.Sync) },
                    onSettings = { nav.push(Screen.Settings) },
                    // baixa direto o que o aviso anunciou e mostra o progresso em Atualizações
                    onDownloadUpdate = {
                        // tudo o que está baixado e o app, na fila; fora do Wi-Fi e acima de 1 GB a pergunta aparece
                        // em Atualizações
                        container.sync.updateAll()
                        nav.push(Screen.Sync)
                    },
                )
                Screen.Sync -> SyncScreen(container.sync, version, activeUf = region?.uf) { nav.pop() }
                Screen.Settings -> {
                    AppSettingsScreen(
                        info = AppSettingsInfo(
                            appVersion = version,
                            regionName = region?.manifest?.name,
                            dataVersion = region?.manifest?.version,
                            updatesStatus = sync.activity ?: updates.headline,
                            updatesAvailable = updates.hasUpdates,
                            storageUsed = sync.storageUsed,
                            storageFree = sync.storageFree,
                            attribution = region?.manifest?.attribution.orEmpty() +
                                region?.areas.orEmpty().flatMap { it.manifest.attribution }.distinct(),
                            testerMode = syncSettings.testerMode,
                            testChannel = syncSettings.testChannel,
                        ),
                        onBack = { nav.pop() },
                        onOpenUpdates = { nav.push(Screen.Sync) },
                        onTesterMode = { on -> container.sync.updateSettings { it.copy(testerMode = on) } },
                        onTestChannel = { on -> container.sync.updateSettings { it.copy(testChannel = on) } },
                    )
                }
                Screen.Gis -> {
                    val r = region
                    val regions by rememberLoaded(emptyList<InstalledRegion>(), r) {
                        withContext(Dispatchers.IO) { container.offline.installedRegions() }
                    }
                    // pilha restaurada depois de o Android matar o processo: espera a leitura do disco antes de
                    // concluir que não há região (sem isso o sGis saía da pilha no primeiro quadro)
                    if (r == null) { if (dataReady) LaunchedEffect(Unit) { nav.pop() } } else GisScreen(
                        region = r, regions = regions,
                        onSelectRegion = { uf -> container.sync.setActiveRegion(uf) },
                        onBack = { nav.pop() },
                    )
                }
                // município do carimbo pelo pacote offline da região ativa (lido na hora: segue as atualizações); rua e
                // bairro pelo banco de endereços do município baixado (2.4.0) ou, em pacote antigo, o da região
                Screen.Camera -> CameraScreen(
                    onBack = { nav.pop() },
                    place = { p ->
                        region?.let { r ->
                            val city = r.municipalities?.find(p.lat, p.lon) ?: return@let null   // fora da região: nada
                            // falha no banco de endereços não pode apagar a cidade já encontrada
                            val a = runCatching { r.addressesFor(city.code, p.lat, p.lon)?.lookup(p.lat, p.lon) }.getOrNull()
                            OfflinePlace(city.name, r.uf, a?.street, a?.district, a?.urban)
                        }
                    },
                )
            }
        }
    }
}
