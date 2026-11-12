package com.saile.shub.feature.sync

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.SectionCard
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.ShubScreen
import com.saile.shub.core.designsystem.StatusLevel
import com.saile.shub.core.designsystem.StatusPill
import com.saile.shub.data.packages.Codec

/** Central de atualização: dados da região e versão do app — tudo só no Wi-Fi. */
@Composable
fun SyncScreen(manager: SyncManager, appVersion: String, onBack: () -> Unit) {
    val s by manager.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (s.wifi && !s.busy) manager.refresh()
    }

    ShubScreen("Atualizações", onBack, subtitle = "Somente pelo Wi-Fi") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(if (s.wifi) "Wi-Fi conectado" else "Sem Wi-Fi", if (s.wifi) StatusLevel.Ok else StatusLevel.Warn)
        }

        FieldButton(
            if (s.wifi) "Verificar atualizações" else "Verificar atualizações (precisa de Wi-Fi)",
            { manager.refresh() }, Modifier.fillMaxWidth(), icon = Icons.Filled.Refresh, enabled = s.wifi && !s.busy,
        )
        s.lastCheck?.let {
            Text("Última verificação: ${Formats.dateTime(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        s.message?.let { msg ->
            SectionCard {
                Text(msg, color = if (s.isError) ShubColors.Danger else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                TextButton(onClick = manager::dismissMessage) { Text("OK") }
            }
        }

        if (s.busy) {
            SectionCard(title = s.task) {
                val p = s.progress
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    s.detail ?: "Aguarde…",
                    color = if (s.waitingWifi) ShubColors.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (p != null) Text("${(p * 100).toInt()}%", style = MaterialTheme.typography.titleMedium)
                FieldButton("Interromper", manager::cancel, tonal = true, color = ShubColors.Danger)
            }
        }

        SectionCard(title = "Dados da região") {
            if (s.regions.isEmpty()) {
                Text(
                    if (s.lastCheck == null) "Toque em \"Verificar atualizações\" com o Wi-Fi ligado." else "Nenhuma região disponível no servidor.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            s.regions.forEach { r -> RegionItem(r, enabled = !s.busy, onInstall = { manager.installRegion(r.uf) }, onActivate = { manager.setActiveRegion(r.uf) }) }
        }

        s.regions.filter { it.areas.isNotEmpty() }.forEach { r ->
            AreasSection(
                r, enabled = !s.busy && s.wifi,
                onInstall = { manager.installArea(r.uf, it.id) },
                onRemove = { manager.removeArea(r.uf, it.id) },
                removeEnabled = !s.busy,
            )
        }

        SectionCard(title = "Aplicativo") {
            Text("Versão instalada: $appVersion", style = MaterialTheme.typography.bodyMedium)
            val up = s.appUpdate
            val apk = s.apkReady
            when {
                apk != null -> {
                    Text("Versão ${up?.manifest?.versionName ?: ""} baixada e conferida.", color = ShubColors.Ok)
                    FieldButton("Instalar atualização", {
                        if (!ApkInstaller.canInstall(context)) ApkInstaller.openPermissionSettings(context)
                        else ApkInstaller.install(context, apk)
                    }, Modifier.fillMaxWidth(), icon = Icons.Filled.SystemUpdate)
                    if (!ApkInstaller.canInstall(context)) {
                        Text("Na primeira vez, o Android pede para permitir que o sHub instale atualizações.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                up != null -> FieldButton(
                    "Baixar versão ${up.manifest.versionName} (${Formats.bytes(up.manifest.size)})",
                    manager::downloadApp, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload, enabled = !s.busy,
                )
                s.lastCheck != null -> Text("Você está na versão mais recente.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun RegionItem(r: RegionRow, enabled: Boolean, onInstall: () -> Unit, onActivate: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${r.name} (${r.uf})", style = MaterialTheme.typography.titleSmall)
            if (r.active) StatusPill("Em uso", StatusLevel.Ok)
        }
        Text(
            when {
                r.installedVersion == null -> "Não instalada · ${Formats.bytes(r.pendingBytes)}"
                UpdateSummary.hasPending(r) -> "Instalada ${r.installedVersion} · nova ${r.remoteVersion} (${Formats.bytes(r.pendingBytes)})"
                else -> "Atualizada · versão ${r.installedVersion}"
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            r.installedVersion == null -> FieldButton("Baixar", onInstall, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload, enabled = enabled)
            UpdateSummary.hasPending(r) -> FieldButton("Atualizar", onInstall, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload, enabled = enabled)
            !r.active -> FieldButton("Usar esta região", onActivate, Modifier.fillMaxWidth(), tonal = true)
        }
    }
}


/**
 * Municípios da região (2.4.0): satélite detalhado e endereços de cada um são baixados só se o usuário escolher.
 * A escolha é o que está baixado; não há outra preferência.
 */
@Composable
private fun AreasSection(r: RegionRow, enabled: Boolean, removeEnabled: Boolean, onInstall: (AreaRow) -> Unit, onRemove: (AreaRow) -> Unit) {
    var query by rememberSaveable(r.uf) { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    SectionCard(title = "Municípios — ${r.name}") {
        Text(
            "Satélite detalhado (CBERS-4A, 2 m) e endereços para o sFoto, por município. Baixe só os que você atende.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (r.installedVersion == null) {
            Text("Baixe primeiro os dados da região: os municípios usam a rede e os mapas dela.", color = ShubColors.Warn, style = MaterialTheme.typography.bodySmall)
        }
        val downloaded = r.areas.count { it.installedVersion != null }
        if (downloaded > 0) {
            Text(
                "Baixados: $downloaded · ${Formats.bytes(r.areas.filter { it.installedVersion != null }.sumOf { it.size })}",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (r.areas.size > SEARCH_FROM) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Buscar município") })
        }
        val q = Codec.normalize(query)
        val shown = if (q.isEmpty()) r.areas else r.areas.filter { Codec.normalize(it.name).contains(q) }
        if (shown.isEmpty()) Text("Nenhum município encontrado.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        shown.forEachIndexed { i, a ->
            if (i > 0) HorizontalDivider()
            AreaItem(a, enabled = enabled && r.installedVersion != null, removeEnabled = removeEnabled, onInstall = { onInstall(a) }, onRemove = { confirm = a.id })
        }
    }
    r.areas.firstOrNull { it.id == confirm }?.let { a ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Remover ${a.name}?") },
            text = { Text("Apaga do aparelho o satélite detalhado e os endereços de ${a.name} (${Formats.bytes(a.size)}). Dá para baixar de novo no Wi-Fi.") },
            confirmButton = { TextButton(onClick = { confirm = null; onRemove(a) }) { Text("Remover", color = ShubColors.Danger) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
        )
    }
}

/** Texto de estado de um município (função pura, testada). */
internal fun areaStatus(a: AreaRow): String = when {
    a.installedVersion == null -> "Não baixado · ${Formats.bytes(a.size)}"
    a.remoteVersion == null -> "Baixado · versão ${a.installedVersion} · saiu do servidor"
    UpdateSummary.isNewer(a) -> "Atualização disponível · nova ${a.remoteVersion} (${Formats.bytes(a.pendingBytes)})"
    a.pendingBytes > 0 -> "Incompleto · faltam ${Formats.bytes(a.pendingBytes)}"
    else -> "Baixado · versão ${a.installedVersion}"
}

@Composable
private fun AreaItem(a: AreaRow, enabled: Boolean, removeEnabled: Boolean, onInstall: () -> Unit, onRemove: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(a.name, style = MaterialTheme.typography.titleSmall)
            when {
                UpdateSummary.hasPending(a) -> StatusPill("Atualizar", StatusLevel.Warn)
                a.installedVersion != null -> StatusPill("Baixado", StatusLevel.Ok)
            }
        }
        Text(areaStatus(a), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                a.installedVersion == null ->
                    FieldButton("Baixar", onInstall, Modifier.weight(1f), icon = Icons.Filled.CloudDownload, enabled = enabled)
                UpdateSummary.hasPending(a) ->
                    FieldButton("Atualizar", onInstall, Modifier.weight(1f), icon = Icons.Filled.CloudDownload, enabled = enabled)
            }
            if (a.installedVersion != null) {
                FieldButton("Remover", onRemove, Modifier.weight(1f), icon = Icons.Filled.Delete, enabled = removeEnabled, tonal = true, color = ShubColors.Danger)
            }
        }
    }
}

/** Com mais municípios que isso, aparece a busca. */
private const val SEARCH_FROM = 8
