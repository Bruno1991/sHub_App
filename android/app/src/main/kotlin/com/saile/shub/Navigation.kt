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
import com.saile.shub.feature.home.HomeScreen
import com.saile.shub.feature.home.HomeStatus
import com.saile.shub.feature.home.Tool
import com.saile.shub.feature.sync.SyncScreen
import com.saile.shub.feature.sync.UpdateSummary

sealed interface Screen {
    data object Home : Screen
    data object Sync : Screen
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
    val version = BuildConfig.VERSION_NAME

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(nav.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "nav") { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    region = region,
                    status = HomeStatus(
                        wifi = sync.wifi, busyTask = sync.task, lastCheck = sync.lastCheck,
                        message = sync.message, isError = sync.isError,
                        updatesAvailable = sync.appUpdate != null || UpdateSummary.hasUpdates(sync.regions),
                        newAppVersion = sync.appUpdate?.manifest?.versionName,
                        // só versão realmente mais nova (da região ou de município baixado); arquivo faltando não entra
                        newDataVersion = UpdateSummary.newDataLabel(sync.regions.firstOrNull { it.uf.equals(region?.uf, ignoreCase = true) }),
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
                    onCheck = { container.sync.refresh() },
                    // baixa direto o que o aviso anunciou e mostra o progresso em Atualizações
                    onDownloadUpdate = {
                        val uf = region?.uf
                        // dados da região ativa e municípios baixados primeiro; o app depois
                        val data = sync.regions.firstOrNull { it.uf.equals(uf, ignoreCase = true) && UpdateSummary.hasUpdates(listOf(it)) }
                        when {
                            data != null -> container.sync.installUpdates(data.uf)
                            sync.appUpdate != null -> container.sync.downloadApp()
                        }
                        nav.push(Screen.Sync)
                    },
                )
                Screen.Sync -> SyncScreen(container.sync, version) { nav.pop() }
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
