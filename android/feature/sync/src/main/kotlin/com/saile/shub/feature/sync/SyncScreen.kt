package com.saile.shub.feature.sync

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.ShubTopBar

/**
 * Central de atualizações no padrão das lojas de apps: resumo com "Atualizar tudo", progresso com cancelar, lista do
 * que tem versão nova, o que está no aparelho (com remover), municípios para baixar (com busca), armazenamento e os
 * ajustes de atualização automática. Tudo só no Wi-Fi sem cobrança.
 */
@Composable
fun SyncScreen(manager: SyncManager, appVersion: String, activeUf: String? = null, onBack: () -> Unit) {
    val s by manager.state.collectAsStateWithLifecycle()
    val settings by manager.settings.collectAsStateWithLifecycle()
    val model = remember(s, activeUf, appVersion) { UpdatesModel.from(s, activeUf, appVersion) }
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }   // id do município a remover (confirmação)
    var query by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (s.wifi && !s.busy) manager.refresh()
    }

    val canDownload = s.wifi && !s.busy
    fun installApk() {
        val apk = s.apkReady ?: return
        if (!ApkInstaller.canInstall(context)) ApkInstaller.openPermissionSettings(context) else ApkInstaller.install(context, apk)
    }
    fun act(item: UpdateItem) {
        when (item.kind) {
            UpdateItem.Kind.APP -> if (item.readyToInstall) installApk() else manager.downloadApp()
            UpdateItem.Kind.REGION -> item.uf?.let(manager::installRegion)
            UpdateItem.Kind.AREA -> if (item.uf != null && item.areaId != null) manager.installArea(item.uf, item.areaId)
        }
    }

    Scaffold(
        topBar = {
            ShubTopBar("Atualizações", onBack, subtitle = if (s.wifi) "Wi-Fi conectado" else "Sem Wi-Fi · só baixa no Wi-Fi sem cobrança") {
                IconButton(onClick = { manager.refresh() }, enabled = canDownload) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Verificar atualizações")
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "summary") {
                SummaryCard(
                    model, s,
                    onUpdateAll = { manager.updateAll(model.activeRegion?.takeIf { it.installedVersion != null }?.uf) },
                    onCheck = { manager.refresh() },
                    enabled = canDownload,
                )
            }
            if (s.busy) item(key = "progress") { ProgressCard(s, manager::cancel) }
            s.message?.let { msg -> item(key = "message") { MessageCard(msg, s.isError, manager::dismissMessage) } }

            if (model.updates.isNotEmpty()) {
                item(key = "h-updates") { Header("Atualizações disponíveis (${model.updates.size})") }
                items(model.updates, key = { it.key }) { u ->
                    Row(
                        icon = when (u.kind) {
                            UpdateItem.Kind.APP -> Icons.Filled.SystemUpdate
                            UpdateItem.Kind.REGION -> Icons.Filled.Map
                            UpdateItem.Kind.AREA -> Icons.Filled.Place
                        },
                        title = u.title, subtitle = u.subtitle,
                    ) {
                        Button(onClick = { act(u) }, enabled = if (u.readyToInstall) !s.busy else canDownload) {
                            Text(if (u.readyToInstall) "Instalar" else "Atualizar")
                        }
                    }
                }
            }

            val active = model.activeRegion
            val installedRegions = listOfNotNull(active?.takeIf { it.installedVersion != null }) + model.otherRegions.filter { it.installedVersion != null }
            val downloadable = (model.otherRegions + listOfNotNull(active)).filter { it.installedVersion == null }
            if (installedRegions.isNotEmpty() || model.installedAreas.isNotEmpty()) item(key = "h-device") { Header("No aparelho") }
            if (active != null && active.installedVersion != null) {
                item(key = "region-${active.uf}") {
                    Row(Icons.Filled.Map, "Dados de ${active.name}", "Versão ${active.installedVersion} · rede, clientes e mapas") {
                        Text("Em uso", color = ShubColors.Ok, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            items(model.installedAreas, key = { "inst-${it.id}" }) { a ->
                val sub = "Versão ${a.installedVersion} · ${Formats.bytes(a.size)}" + if (a.remoteVersion == null) " · saiu do servidor" else ""
                Row(Icons.Filled.Place, a.name, sub) {
                    TextButton(onClick = { removing = a.id }, enabled = !s.busy) { Text("Remover", color = ShubColors.Danger) }
                }
            }
            installedRegions.filter { it != active }.forEach { r ->
                item(key = "other-${r.uf}") {
                    Row(Icons.Filled.Map, "Dados de ${r.name}", "Versão ${r.installedVersion}") {
                        OutlinedButton(onClick = { manager.setActiveRegion(r.uf) }, enabled = !s.busy) { Text("Usar") }
                    }
                }
            }
            if (downloadable.isNotEmpty()) {
                item(key = "h-regions") { Header("Disponível para baixar") }
                downloadable.forEach { r ->
                    item(key = "dl-${r.uf}") {
                        Row(Icons.Filled.Map, "Dados de ${r.name}", "Rede, clientes e mapas · ${Formats.bytes(r.pendingBytes)}") {
                            Button(onClick = { manager.installRegion(r.uf) }, enabled = canDownload) { Text("Baixar") }
                        }
                    }
                }
            }
            if (active == null && model.otherRegions.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (s.lastCheck == null) "Ligue o Wi-Fi e toque em verificar para ver o que dá para baixar." else "Nenhuma região disponível no servidor.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            if (model.availableAreas.isNotEmpty()) {
                item(key = "h-areas") { Header("Baixar municípios") }
                item(key = "areas-help") {
                    Text(
                        "Satélite detalhado (CBERS-4A, 2 m) e endereços para o sFoto. Baixe só os que você atende.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (model.availableAreas.size > 8) {
                    item(key = "search") {
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text("Buscar município") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            trailingIcon = {
                                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, contentDescription = "Limpar busca") }
                            },
                        )
                    }
                }
                items(model.availableAreas.filter { UpdatesModel.matches(it.name, query) }, key = { "avail-${it.id}" }) { a ->
                    Row(Icons.Filled.Place, a.name, Formats.bytes(a.size)) {
                        OutlinedButton(onClick = { manager.installArea(a.uf, a.id) }, enabled = canDownload) {
                            Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Baixar")
                        }
                    }
                }
            }

            item(key = "storage") { StorageCard(s) }
            item(key = "auto") { AutoUpdateCard(settings, onChange = manager::updateSettings) }
            item(key = "footer") {
                Text(
                    "Downloads só no Wi-Fi sem cobrança. Se o Wi-Fi cair, o download continua de onde parou. Tudo é conferido " +
                        "(assinatura e SHA-256) antes de instalar.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
        }
    }

    removing?.let { id ->
        val name = model.installedAreas.firstOrNull { it.id == id }?.name ?: id
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remover $name?") },
            text = { Text("O satélite detalhado e os endereços de $name saem do aparelho. Dá para baixar de novo no Wi-Fi.") },
            confirmButton = {
                TextButton(onClick = { model.activeRegion?.let { manager.removeArea(it.uf, id) }; removing = null }) {
                    Text("Remover", color = ShubColors.Danger)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun SummaryCard(m: UpdatesModel, s: SyncState, onUpdateAll: () -> Unit, onCheck: () -> Unit, enabled: Boolean) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                val noData = m.activeRegion?.installedVersion == null
                Icon(
                    when {
                        !s.wifi -> Icons.Filled.WifiOff
                        m.hasUpdates -> Icons.Filled.SystemUpdate
                        noData -> Icons.Filled.CloudDownload
                        else -> Icons.Filled.CheckCircle
                    },
                    contentDescription = null,
                    tint = when {
                        m.hasUpdates -> ShubColors.Warn
                        noData -> MaterialTheme.colorScheme.primary
                        s.lastCheck != null -> ShubColors.Ok
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(32.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.headline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(m.supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (m.hasUpdates) {
                Button(onClick = onUpdateAll, enabled = enabled || (m.updates.all { it.readyToInstall } && !s.busy), modifier = Modifier.fillMaxWidth()) {
                    Text(if (m.totalBytes > 0) "Atualizar tudo · ${Formats.bytes(m.totalBytes)}" else "Atualizar tudo")
                }
            } else {
                OutlinedButton(onClick = onCheck, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(if (s.wifi) "Verificar agora" else "Verificar (precisa de Wi-Fi)")
                }
            }
        }
    }
}

@Composable
private fun ProgressCard(s: SyncState, onCancel: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.task ?: "Trabalhando…", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                s.progress?.let { Text("${(it * 100).toInt()}%", style = MaterialTheme.typography.titleSmall) }
            }
            val p = s.progress
            if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                s.detail ?: "Aguarde…",
                style = MaterialTheme.typography.bodySmall,
                color = if (s.waitingWifi) ShubColors.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End)) { Text("Cancelar") }
        }
    }
}

@Composable
private fun MessageCard(text: String, isError: Boolean, onDismiss: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = if (isError) ShubColors.Danger.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        androidx.compose.foundation.layout.Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (isError) ShubColors.Danger else MaterialTheme.colorScheme.onSurface,
            )
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun StorageCard(s: SyncState) {
    val used = s.storageUsed ?: return
    val free = s.storageFree
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Storage, contentDescription = null)
                Spacer(Modifier.width(10.dp))
                Text("Armazenamento", style = MaterialTheme.typography.titleSmall)
            }
            if (free != null && used + free > 0) {
                LinearProgressIndicator(progress = { (used.toFloat() / (used + free)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
            Text(
                "sHub: ${Formats.bytes(used)}" + (free?.let { " · livre no aparelho: ${Formats.bytes(it)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AutoUpdateCard(s: SyncSettings, onChange: ((SyncSettings) -> SyncSettings) -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(vertical = 4.dp)) {
            SwitchRow("Atualizar automaticamente", "Baixa e instala sozinho, no Wi-Fi, o que você já tem (região e municípios).", s.autoUpdate) { v ->
                onChange { it.copy(autoUpdate = v) }
            }
            if (s.autoUpdate) {
                SwitchRow("Só quando estiver carregando", "Recomendado: atualiza com o celular na tomada.", s.onlyCharging) { v ->
                    onChange { it.copy(onlyCharging = v) }
                }
            }
            if (s.testerMode) {
                SwitchRow("Canal de teste", "Recebe versões em teste antes da equipe.", s.testChannel) { v ->
                    onChange { it.copy(testChannel = v) }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
    )
}

@Composable
private fun Header(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp).semantics { heading() },
    )
}

@Composable
private fun Row(icon: ImageVector, title: String, subtitle: String, action: @Composable () -> Unit) {
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall) },
        leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = action,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    )
}
