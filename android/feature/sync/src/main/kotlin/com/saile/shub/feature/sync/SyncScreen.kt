package com.saile.shub.feature.sync

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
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
 * Central de atualizações no padrão das lojas de apps, curta: resumo com "Atualizar tudo", o que está baixando (até 3
 * ao mesmo tempo, cada um com o seu progresso e cancelar), o que tem versão nova, o que está no aparelho (municípios
 * recolhidos numa linha) e "Adicionar municípios", que abre o seletor com busca e caixas de marcar. O que o usuário
 * pede pode ir por dados móveis; acima de 1 GB o app pergunta antes (docs/UPDATES.md §8).
 */
@Composable
fun SyncScreen(manager: SyncManager, appVersion: String, activeUf: String? = null, onBack: () -> Unit) {
    val s by manager.state.collectAsStateWithLifecycle()
    val settings by manager.settings.collectAsStateWithLifecycle()
    // só o que o modelo lê: o progresso (a cada 300 ms) não refaz as listas
    val model = remember(s.regions, s.map, s.appUpdate, s.apkReady, s.lastCheck, activeUf, appVersion) { UpdatesModel.from(s, activeUf, appVersion) }
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }   // chave do município a remover (confirmação)
    var picking by rememberSaveable { mutableStateOf(false) }
    var showAreas by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (s.online && !s.working) manager.refresh()
    }

    val queued = s.downloads.map { it.key }.toSet()
    fun installApk() {
        val apk = s.apkReady ?: return
        if (!ApkInstaller.canInstall(context)) ApkInstaller.openPermissionSettings(context) else ApkInstaller.install(context, apk)
    }
    fun act(item: UpdateItem) {
        if (item.readyToInstall) installApk() else item.target?.let { manager.request(listOf(it)) }
    }

    if (picking) {
        BackHandler { picking = false }
        AreaPicker(
            model, s,
            onBack = { picking = false },
            onDownload = { targets -> manager.request(targets); picking = false },
        )
    } else Scaffold(
        topBar = {
            ShubTopBar(stringResource(R.string.sync_atualizacoes), onBack, subtitle = DownloadText.network(s.net)) {
                IconButton(onClick = { manager.refresh() }, enabled = s.online && !s.working) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.sync_verificar_atualizacoes))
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
                    onUpdateAll = {
                        if (model.updates.all { it.readyToInstall }) installApk() else manager.updateAll()
                    },
                    onCheck = { manager.refresh() },
                )
            }
            if (s.busy) item(key = "task") { TaskCard(s.task ?: "Trabalhando…") }
            if (s.downloads.isNotEmpty()) item(key = "downloads") { DownloadsCard(s, manager::cancelDownload, manager::cancel) }
            s.message?.let { msg -> item(key = "message") { MessageCard(msg, s.isError, manager::dismissMessage) } }

            if (model.updates.isNotEmpty()) {
                item(key = "h-updates") { Header("Atualizações disponíveis (${model.updates.size})") }
                items(model.updates, key = { it.key }) { u ->
                    ItemRow(
                        icon = when (u.kind) {
                            UpdateItem.Kind.APP -> Icons.Filled.SystemUpdate
                            UpdateItem.Kind.MAP -> Icons.Filled.Public
                            UpdateItem.Kind.REGION -> Icons.Filled.Map
                            UpdateItem.Kind.AREA -> Icons.Filled.Place
                        },
                        title = u.title, subtitle = u.subtitle,
                    ) {
                        val inQueue = u.target?.key in queued
                        Button(onClick = { act(u) }, enabled = !inQueue && (u.readyToInstall || !s.busy)) {
                            Text(when { u.readyToInstall -> "Instalar"; inQueue -> "Na fila"; else -> "Atualizar" })
                        }
                    }
                }
            }

            val active = model.activeRegion
            val installedRegions = listOfNotNull(active?.takeIf { it.installedVersion != null }) + model.otherRegions.filter { it.installedVersion != null }
            val downloadable = (model.otherRegions + listOfNotNull(active)).filter { it.installedVersion == null }
            val map = model.map
            val mapInstalled = map?.installedVersion != null
            if (installedRegions.isNotEmpty() || model.installedAreas.isNotEmpty() || mapInstalled) item(key = "h-device") { Header("No aparelho") }
            if (map != null && mapInstalled) {
                item(key = "map") {
                    ItemRow(Icons.Filled.Public, map.name, "Versão ${map.installedVersion} · ${Formats.bytes(map.size)} · camada Padrão do sGis") {}
                }
            }
            installedRegions.forEach { r ->
                item(key = "region-${r.uf}") {
                    ItemRow(Icons.Filled.Map, "Dados de ${r.name}", "Versão ${r.installedVersion} · rede, clientes e mapas") {
                        if (r == active) Text(stringResource(R.string.sync_em_uso), color = ShubColors.Ok, style = MaterialTheme.typography.labelLarge)
                        else OutlinedButton(onClick = { manager.setActiveRegion(r.uf) }, enabled = !s.working) { Text(stringResource(R.string.sync_usar)) }
                    }
                }
                r.satellite?.let { sat ->
                    item(key = "sat-${r.uf}") {
                        val inQueue = "regiao:${r.uf.lowercase()}" in queued
                        if (sat.installed) {
                            ItemRow(Icons.Filled.SatelliteAlt, "Camada satélite", "${Formats.bytes(sat.size)} · mesclada com o mapa padrão no sGis") {
                                TextButton(onClick = { removing = "sat:${r.uf}" }, enabled = !s.working) { Text(stringResource(R.string.sync_remover), color = ShubColors.Danger) }
                            }
                        } else {
                            ItemRow(Icons.Filled.SatelliteAlt, "Camada satélite (opcional)", "${Formats.bytes(sat.pendingBytes)} a baixar") {
                                Button(onClick = { manager.requestSatellite(r.uf) }, enabled = !inQueue && !s.busy) {
                                    Text(if (inQueue) "Na fila" else "Baixar")
                                }
                            }
                        }
                    }
                }
            }
            if (model.installedAreas.isNotEmpty()) {
                item(key = "areas-line") {
                    val n = model.installedAreas.size
                    ItemRow(
                        Icons.Filled.Place, if (n == 1) "1 município" else "$n municípios",
                        Formats.bytes(model.installedAreasBytes) + " · satélite detalhado e endereços",
                        modifier = Modifier.clickable { showAreas = !showAreas },
                    ) {
                        Icon(if (showAreas) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = if (showAreas) "Recolher municípios" else "Mostrar municípios")
                    }
                }
                if (showAreas) items(model.installedAreas, key = { "inst-${it.uf}-${it.id}" }) { a ->
                    val sub = "Versão ${a.installedVersion} · ${Formats.bytes(a.size)}" + if (a.remoteVersion == null) " · saiu do servidor" else ""
                    ItemRow(Icons.Filled.Place, areaLabel(a, model.manyRegions), sub) {
                        TextButton(onClick = { removing = "${a.uf}:${a.id}" }, enabled = !s.working) { Text(stringResource(R.string.sync_remover), color = ShubColors.Danger) }
                    }
                }
            }

            if (model.availableAreas.isNotEmpty()) {
                item(key = "add-areas") {
                    OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Adicionar municípios (${model.availableAreas.size} disponíveis)")
                    }
                }
            }

            val mapToDownload = map?.takeIf { !mapInstalled && it.remoteVersion != null }
            if (downloadable.isNotEmpty() || mapToDownload != null) item(key = "h-regions") { Header("Disponível para baixar") }
            mapToDownload?.let { m ->
                item(key = "dl-map") {
                    val target = DownloadTarget.map(m)
                    ItemRow(Icons.Filled.Public, m.name, "Camada Padrão do sGis em qualquer região · ${Formats.bytes(m.pendingBytes)}") {
                        val inQueue = target.key in queued
                        Button(onClick = { manager.request(listOf(target)) }, enabled = !inQueue && !s.busy) {
                            Text(if (inQueue) "Na fila" else "Baixar")
                        }
                    }
                }
            }
            if (downloadable.isNotEmpty()) {
                downloadable.forEach { r ->
                    item(key = "dl-${r.uf}") {
                        val target = DownloadTarget.of(r)
                        ItemRow(Icons.Filled.Map, "Dados de ${r.name}", "Rede, clientes e mapas · ${Formats.bytes(r.pendingBytes)}") {
                            val inQueue = target.key in queued
                            Button(onClick = { manager.request(listOf(target)) }, enabled = !inQueue && !s.busy) {
                                Text(if (inQueue) "Na fila" else "Baixar")
                            }
                        }
                    }
                }
            }
            if (active == null && model.otherRegions.isEmpty()) {
                item(key = "empty") {
                    Text(
                        if (s.lastCheck == null) "Conecte à internet e toque em verificar para ver o que dá para baixar." else "Nada publicado no servidor.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            item(key = "storage") { StorageCard(s) }
            item(key = "auto") { AutoUpdateCard(settings, onChange = manager::updateSettings) }
            item(key = "footer") {
                Text(
                    stringResource(R.string.sync_footer, MobileData.LIMIT_LABEL, SyncManager.MAX_PARALLEL.toString()),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
        }
    }

    removing?.let { key ->
        val satUf = key.removePrefix("sat:").takeIf { key.startsWith("sat:") }
        val area = model.installedAreas.firstOrNull { "${it.uf}:${it.id}" == key }
        val regionName = satUf?.let { uf -> s.regions.firstOrNull { it.uf.equals(uf, true) }?.name ?: uf }
        val name = regionName?.let { "a camada satélite de $it" } ?: area?.name ?: key
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remover $name?") },
            text = {
                Text(
                    if (satUf != null) "As imagens de satélite de $regionName saem do aparelho e deixam de ser atualizadas. O mapa padrão continua. Dá para baixar de novo depois."
                    else "O satélite detalhado e os endereços de $name saem do aparelho. Dá para baixar de novo depois.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (satUf != null) manager.removeSatellite(satUf) else area?.let { manager.removeArea(it.uf, it.id) }
                    removing = null
                }) {
                    Text(stringResource(R.string.sync_remover), color = ShubColors.Danger)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.sync_cancelar)) } },
        )
    }

    s.confirm?.let { c ->
        AlertDialog(
            onDismissRequest = manager::dismissConfirm,
            icon = { Icon(Icons.Filled.SignalCellularAlt, contentDescription = null) },
            title = { Text("Baixar ${Formats.bytes(c.bytes)} sem Wi-Fi?") },
            text = {
                Text(
                    "Você está em ${s.net.label.lowercase()}. " +
                        (if (c.count == 1) "O download" else "Os ${c.count} downloads") +
                        " somam ${Formats.bytes(c.bytes)}, acima de ${MobileData.LIMIT_LABEL}, e vão consumir o seu " +
                        "plano de dados. No Wi-Fi não há esse custo.",
                )
            },
            confirmButton = { TextButton(onClick = manager::confirmMobile) { Text(stringResource(R.string.sync_baixar_agora)) } },
            dismissButton = { TextButton(onClick = manager::dismissConfirm) { Text(stringResource(R.string.sync_agora_nao)) } },
        )
    }

    s.mobileAsk?.let { left ->
        AlertDialog(
            onDismissRequest = manager::keepWaitingWifi,
            icon = { Icon(Icons.Filled.WifiOff, contentDescription = null) },
            title = { Text(stringResource(R.string.sync_o_wi_fi_caiu)) },
            text = { Text("Faltam ${Formats.bytes(left)} para terminar. Continuar pelos dados móveis ou esperar o Wi-Fi voltar?") },
            confirmButton = { TextButton(onClick = manager::allowMobile) { Text(stringResource(R.string.sync_usar_dados_moveis)) } },
            dismissButton = { TextButton(onClick = manager::keepWaitingWifi) { Text(stringResource(R.string.sync_esperar_o_wi_fi)) } },
        )
    }
}

private fun areaLabel(a: AreaRow, withUf: Boolean) = if (withUf) "${a.name} – ${a.uf}" else a.name

/**
 * Seletor de municípios em tela cheia: busca, caixas de marcar (marcar todos os da busca) e "Baixar N · tamanho"
 * embaixo. O que já está na fila aparece marcado e travado.
 */
@Composable
private fun AreaPicker(model: UpdatesModel, s: SyncState, onBack: () -> Unit, onDownload: (List<DownloadTarget>) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(stateSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })) {
        mutableStateOf(emptySet())
    }
    val queued = s.downloads.map { it.key }.toSet()
    fun target(a: AreaRow) = DownloadTarget.of(a)
    val shown = model.availableAreas.filter { UpdatesModel.matches(it.name, query) }
    val chosen = model.availableAreas.filter { target(it).key in selected && target(it).key !in queued }
    val free = shown.filter { target(it).key !in queued }

    Scaffold(
        topBar = { ShubTopBar(stringResource(R.string.sync_adicionar_municipios), onBack, subtitle = "${model.availableAreas.size} disponíveis") },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                Button(
                    onClick = { onDownload(chosen.map(::target)) },
                    enabled = chosen.isNotEmpty() && !s.busy,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                ) {
                    Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (chosen.isEmpty()) "Marque os municípios"
                        else "Baixar ${chosen.size} · ${Formats.bytes(chosen.sumOf { it.pendingBytes })}",
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "search") {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(stringResource(R.string.sync_buscar_municipio)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.sync_limpar_busca)) }
                    },
                )
            }
            item(key = "help") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.sync_satelite_detalhado_e_enderecos_do_sfoto),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    val keys = free.map { target(it).key }.toSet()
                    val all = keys.isNotEmpty() && selected.containsAll(keys)
                    TextButton(onClick = { selected = if (all) selected - keys else selected + keys }, enabled = keys.isNotEmpty()) {
                        Text(if (all) "Desmarcar" else "Marcar todos")
                    }
                }
            }
            items(shown, key = { "pick-${it.uf}-${it.id}" }) { a ->
                val key = target(a).key
                val inQueue = key in queued
                val checked = inQueue || key in selected
                ListItem(
                    headlineContent = { Text(areaLabel(a, model.manyRegions), style = MaterialTheme.typography.titleSmall) },
                    supportingContent = { Text(if (inQueue) "Na fila" else Formats.bytes(a.pendingBytes), style = MaterialTheme.typography.bodySmall) },
                    leadingContent = {
                        Checkbox(checked = checked, enabled = !inQueue, onCheckedChange = { on -> selected = if (on) selected + key else selected - key })
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth().clickable(enabled = !inQueue) { selected = if (key in selected) selected - key else selected + key },
                )
            }
            if (shown.isEmpty()) item(key = "none") {
                Text(stringResource(R.string.sync_nenhum_municipio_com_esse_nome), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
            }
        }
    }
}

@Composable
private fun SummaryCard(m: UpdatesModel, s: SyncState, onUpdateAll: () -> Unit, onCheck: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val noData = m.activeRegion?.installedVersion == null
                Icon(
                    when {
                        !s.online -> Icons.Filled.WifiOff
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
                val pending = m.updates.mapNotNull { it.target?.key }.filter { it !in s.downloads.map { d -> d.key } }
                val readyOnly = m.updates.all { it.readyToInstall }
                Button(onClick = onUpdateAll, enabled = !s.busy && (readyOnly || pending.isNotEmpty()), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            readyOnly -> "Instalar atualização"
                            m.totalBytes > 0 -> "Atualizar tudo · ${Formats.bytes(m.totalBytes)}"
                            else -> "Atualizar tudo"
                        },
                    )
                }
            } else {
                OutlinedButton(onClick = onCheck, enabled = s.online && !s.working, modifier = Modifier.fillMaxWidth()) {
                    Text(if (s.online) "Verificar agora" else "Verificar (precisa de internet)")
                }
            }
        }
    }
}

@Composable
private fun TaskCard(task: String) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(task, style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/** Fila de downloads: cada um com barra, detalhe e "x"; os da fila esperam a vez. */
@Composable
private fun DownloadsCard(s: SyncState, onCancel: (String) -> Unit, onCancelAll: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val running = s.downloads.count { it.running }
                Text(
                    (if (s.downloads.size == 1) "Baixando" else "Baixando $running de ${s.downloads.size}") +
                        (DownloadText.progress(s.downloads)?.let { " · ${(it * 100).toInt()}%" } ?: ""),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCancelAll) { Text(if (s.downloads.size == 1) "Cancelar" else "Cancelar tudo") }
            }
            s.downloads.forEach { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row {
                            Text(d.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            d.progress?.let { Text("${(it * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium) }
                        }
                        when {
                            !d.running -> Text("Na fila · ${Formats.bytes(d.bytes)}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> {
                                val p = d.progress
                                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                                else LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(
                                    d.detail ?: "Começando…", style = MaterialTheme.typography.bodySmall,
                                    color = if (d.waiting) ShubColors.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    IconButton(onClick = { onCancel(d.key) }) { Icon(Icons.Filled.Close, contentDescription = "Cancelar ${d.title}") }
                }
            }
        }
    }
}

@Composable
private fun MessageCard(text: String, isError: Boolean, onDismiss: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = if (isError) ShubColors.Danger.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (isError) ShubColors.Danger else MaterialTheme.colorScheme.onSurface,
            )
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.sync_ok)) }
        }
    }
}

@Composable
private fun StorageCard(s: SyncState) {
    val used = s.storageUsed ?: return
    val free = s.storageFree
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Storage, contentDescription = null)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.sync_armazenamento), style = MaterialTheme.typography.titleSmall)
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
            SwitchRow("Atualizar automaticamente", "Baixa e instala sozinho, só no Wi-Fi sem cobrança, o que você já tem (região e municípios).", s.autoUpdate) { v ->
                onChange { it.copy(autoUpdate = v) }
            }
            if (s.autoUpdate) {
                SwitchRow("Só quando estiver carregando", "Recomendado: atualiza com o celular na tomada.", s.onlyCharging) { v ->
                    onChange { it.copy(onlyCharging = v) }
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
private fun ItemRow(
    icon: ImageVector, title: String, subtitle: String, modifier: Modifier = Modifier, action: @Composable () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
        supportingContent = { Text(subtitle, style = MaterialTheme.typography.bodySmall) },
        leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = action,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier.fillMaxWidth(),
    )
}
