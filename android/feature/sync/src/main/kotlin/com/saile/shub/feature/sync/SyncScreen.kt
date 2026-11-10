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
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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

/** Central de atualização: dados da região e versão do app — tudo só no Wi-Fi. */
@Composable
fun SyncScreen(manager: SyncManager, appVersion: String, onBack: () -> Unit) {
    val s by manager.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(manager::importFolder) }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (s.enrolled && s.wifi && !s.busy) manager.refresh()
    }

    ShubScreen("Atualizações", onBack, subtitle = "Somente pelo Wi-Fi") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(if (s.wifi) "Wi-Fi conectado" else "Sem Wi-Fi", if (s.wifi) StatusLevel.Ok else StatusLevel.Warn)
            StatusPill(if (s.enrolled) "Aparelho ativado" else "Não ativado", if (s.enrolled) StatusLevel.Ok else StatusLevel.Danger)
        }

        if (!s.enrolled) {
            SectionCard(title = "Ativar este aparelho") {
                Text(
                    "Peça ao administrador um link de convite e abra-o neste celular com Wi-Fi ligado. " +
                        "Depois de ativado, os dados ficam no aparelho e tudo funciona sem internet.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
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

        SectionCard(title = "Importar dados de uma pasta") {
            Text(
                "Sem servidor e sem ativação: escolha a pasta copiada para o celular com o pacote da região " +
                    "(manifest_<uf>.json, manifest_<uf>.json.sig e os arquivos listados nele). " +
                    "A assinatura e cada arquivo são conferidos antes de trocar os dados.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FieldButton(
                "Importar dados de uma pasta", { pickFolder.launch(null) }, Modifier.fillMaxWidth(),
                tonal = true, icon = Icons.Filled.FolderOpen, enabled = !s.busy,
            )
        }

        if (s.enrolled) {
            SectionCard(title = "Dados da região") {
                if (s.regions.isEmpty()) {
                    Text(
                        if (s.lastCheck == null) "Toque em \"Verificar agora\" com o Wi-Fi ligado." else "Nenhuma região disponível no servidor.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                s.regions.forEach { r -> RegionItem(r, enabled = !s.busy, onInstall = { manager.installRegion(r.uf) }, onActivate = { manager.setActiveRegion(r.uf) }) }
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


            FieldButton("Verificar agora", { manager.refresh() }, Modifier.fillMaxWidth(), icon = Icons.Filled.Refresh, enabled = s.wifi && !s.busy)
            s.lastCheck?.let {
                Text("Última verificação: ${Formats.dateTime(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                r.pendingBytes > 0 -> "Instalada ${r.installedVersion} · nova ${r.remoteVersion} (${Formats.bytes(r.pendingBytes)})"
                else -> "Atualizada · versão ${r.installedVersion}"
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            r.installedVersion == null -> FieldButton("Baixar", onInstall, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload, enabled = enabled)
            r.pendingBytes > 0 -> FieldButton("Atualizar", onInstall, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload, enabled = enabled)
            !r.active -> FieldButton("Usar esta região", onActivate, Modifier.fillMaxWidth(), tonal = true)
        }
    }
}

