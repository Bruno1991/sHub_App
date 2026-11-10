package com.saile.shub

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import com.saile.shub.feature.gis.GisFocus
import com.saile.shub.feature.gis.GisScreen
import com.saile.shub.feature.home.HomeScreen
import com.saile.shub.feature.home.HomeStatus
import com.saile.shub.feature.home.Tool
import com.saile.shub.feature.sync.EnrollScreen
import com.saile.shub.feature.sync.SyncScreen

sealed interface Screen {
    data object Home : Screen
    data object Sync : Screen
    data class Enroll(val code: String) : Screen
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
fun ShubNavHost(container: AppContainer, pendingInvite: MutableState<String?>) {
    val nav = remember { Navigator() }
    val invite by pendingInvite
    LaunchedEffect(invite) {
        invite?.let { nav.push(Screen.Enroll(it)); pendingInvite.value = null }
    }
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }

    val region by container.offline.active.collectAsStateWithLifecycle()
    val sync by container.sync.state.collectAsStateWithLifecycle()
    val version = BuildConfig.VERSION_NAME
    // importar de uma pasta a partir da Home: escolhe a pasta e mostra o progresso na tela de Atualizações
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            container.sync.importFolder(uri)
            nav.push(Screen.Sync)
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(nav.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "nav") { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    region = region,
                    status = HomeStatus(
                        wifi = sync.wifi, enrolled = sync.enrolled, busyTask = sync.task,
                        updatesAvailable = sync.appUpdate != null || sync.regions.any { it.installedVersion != null && it.pendingBytes > 0 },
                        newAppVersion = sync.appUpdate?.manifest?.versionName,
                        newDataVersion = sync.regions.firstOrNull {
                            it.uf.equals(region?.uf, ignoreCase = true) && it.installedVersion != null && it.pendingBytes > 0
                        }?.remoteVersion,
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
                    onImport = { pickFolder.launch(null) },
                )
                Screen.Sync -> SyncScreen(container.sync, version) { nav.pop() }
                is Screen.Enroll -> EnrollScreen(container.sync, screen.code) {
                    nav.pop()
                    nav.push(Screen.Sync)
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
                // município do carimbo pelo pacote offline da região ativa (lido na hora: segue as atualizações)
                Screen.Camera -> CameraScreen(
                    onBack = { nav.pop() },
                    municipality = { p -> region?.let { r -> r.municipalities?.name(p.lat, p.lon)?.let { it to r.uf } } },
                )
            }
        }
    }
}
