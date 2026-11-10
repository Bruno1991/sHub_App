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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saile.shub.feature.camera.CameraScreen
import com.saile.shub.feature.gis.GisFocus
import com.saile.shub.feature.gis.GisScreen
import com.saile.shub.feature.home.HomeScreen
import com.saile.shub.feature.route.RouteScreen
import com.saile.shub.feature.home.HomeStatus
import com.saile.shub.feature.home.Tool
import com.saile.shub.feature.sync.EnrollScreen
import com.saile.shub.feature.sync.SyncScreen

sealed interface Screen {
    data object Home : Screen
    data object Sync : Screen
    data class Enroll(val code: String) : Screen
    data class Gis(val focus: GisFocus? = null) : Screen
    data object Route : Screen
    data class Camera(val code: String? = null, val layer: String? = null) : Screen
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

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(nav.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "nav") { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    region = region,
                    status = HomeStatus(
                        wifi = sync.wifi, enrolled = sync.enrolled, busyTask = sync.task, unsent = sync.unsent,
                        updatesAvailable = sync.appUpdate != null || sync.regions.any { it.installedVersion != null && it.pendingBytes > 0 },
                    ),
                    appVersion = version,
                    onOpen = {
                        nav.push(
                            when (it) {
                                Tool.GIS -> Screen.Gis()
                                Tool.ROUTE -> Screen.Route
                                Tool.CAMERA -> Screen.Camera()
                            }
                        )
                    },
                    onSync = { nav.push(Screen.Sync) },
                )
                Screen.Sync -> SyncScreen(container.sync, version) { nav.pop() }
                is Screen.Enroll -> EnrollScreen(container.sync, screen.code) {
                    nav.pop()
                    nav.push(Screen.Sync)
                }
                is Screen.Gis -> {
                    val r = region
                    if (r == null) LaunchedEffect(Unit) { nav.pop() } else GisScreen(
                        region = r, field = container.field, focus = screen.focus, onBack = { nav.pop() },
                        onPhoto = { code, layer -> nav.push(Screen.Camera(code, layer)) },
                    )
                }
                Screen.Route -> {
                    val clients = region?.clients
                    if (clients == null) LaunchedEffect(Unit) { nav.pop() } else RouteScreen(
                        clients = clients, field = container.field, onBack = { nav.pop() },
                        onOpenMap = { lat, lon, title -> nav.push(Screen.Gis(GisFocus(lat, lon, title))) },
                    )
                }
                is Screen.Camera -> CameraScreen(
                    field = container.field, code = screen.code, layer = screen.layer,
                    locateMunicipality = { lat, lon -> region?.municipalities?.locate(lat, lon) },
                    onBack = { nav.pop() },
                )
            }
        }
    }
}
