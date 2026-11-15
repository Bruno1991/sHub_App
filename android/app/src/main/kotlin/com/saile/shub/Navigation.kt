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
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.data.packages.InstalledRegion
import com.saile.shub.feature.camera.CameraScreen
import com.saile.shub.feature.camera.OfflinePlace
import com.saile.shub.feature.gis.GisFocus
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
    data object Home : Screen
    data object Sync : Screen
    data object Settings : Screen
    data class Gis(val focus: GisFocus? = null) : Screen
    data object Camera : Screen
}

/** Navegação simples por pilha (poucas telas, sem dependência extra). */
class Navigator {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()
    fun push(s: Screen) { if (current != s) stack.add(s) }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
}

@Composable
fun ShubNavHost(container: AppContainer) {
    val nav = remember { Navigator() }
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    val region by container.offline.active.collectAsStateWithLifecycle()
    val sync by container.sync.state.collectAsStateWithLifecycle()
    val syncSettings by container.sync.settings.collectAsStateWithLifecycle()
    val version = BuildConfig.VERSION_NAME
    // uma regra só para "há atualização" (ponto na engrenagem, aviso da Home e Configurações): o modelo da tela
    val updates = remember(sync.regions, sync.appUpdate, sync.apkReady, sync.lastCheck, region?.uf) {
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
                                Tool.GIS -> Screen.Gis()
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
                is Screen.Gis -> {
                    val r = region
                    val regions by rememberLoaded(emptyList<InstalledRegion>(), r) {
                        withContext(Dispatchers.IO) { container.offline.installedRegions() }
                    }
                    if (r == null) LaunchedEffect(Unit) { nav.pop() } else GisScreen(
                        region = r, focus = screen.focus, regions = regions,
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
