package com.saile.shub.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.SectionCard
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.StatusLevel
import com.saile.shub.core.designsystem.StatusPill
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.PackageKind

enum class Tool { GIS, CAMERA }

/** Resumo para a tela inicial (vem do SyncManager, sem acoplar os módulos). */
data class HomeStatus(
    /** Com internet agora (Wi-Fi ou dados móveis). */
    val online: Boolean,
    /** Rede agora, para o selo: "Wi-Fi", "Dados móveis", "Sem internet"… */
    val network: String,
    val busyTask: String?,
    /** Hora da última verificação de atualizações (ms), ou null se ainda não verificou. */
    val lastCheck: Long? = null,
    /** Resultado ou erro do último trabalho de atualização, mostrado no cartão "Atualizações". */
    val message: String? = null,
    val isError: Boolean = false,
    val updatesAvailable: Boolean,
    /** Versão nova do app conhecida pela última verificação. */
    val newAppVersion: String? = null,
    /** Versão nova dos dados da região ativa conhecida pela última verificação. */
    val newDataVersion: String? = null,
    /** Municípios baixados e espaço ocupado pelos dados (null = ainda não medido). */
    val installedAreas: Int? = null,
    val storageUsed: Long? = null,
)

/** Linha de baixo do "sHub" (função pura, testada): só o que foi baixado. O app não tem região nem estado "dele". */
object HomeHeader {
    fun line(appVersion: String, areas: Int?, bytes: Long?): String {
        val parts = mutableListOf("App $appVersion")
        if (areas != null && areas > 0) parts += if (areas == 1) "1 município" else "$areas municípios"
        when {
            bytes == null -> Unit
            bytes > 0 -> parts += "${Formats.bytes(bytes)} no aparelho"
            else -> parts += "sem dados baixados"
        }
        return parts.joinToString(" · ")
    }
}

@Composable
fun HomeScreen(
    region: ActiveRegion?,
    status: HomeStatus,
    appVersion: String,
    onOpen: (Tool) -> Unit,
    onSync: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onSettings: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_shub), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                Text(
                    HomeHeader.line(appVersion, status.installedAreas, status.storageUsed),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                region == null -> StatusPill(stringResource(R.string.home_sem_dados), StatusLevel.Warn)
                region.missing.isEmpty() -> StatusPill(stringResource(R.string.home_pronto_offline), StatusLevel.Ok)
                else -> StatusPill(stringResource(R.string.home_incompleto), StatusLevel.Warn)
            }
            Box {
                IconButton(onClick = onSettings, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.home_configuracoes), modifier = Modifier.size(28.dp))
                }
                if (status.updatesAvailable) {
                    Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(10.dp).clip(CircleShape).background(ShubColors.Warn))
                }
            }
        }


        val notice = VersionNotices.decide(status.newAppVersion, status.newDataVersion, region?.manifest?.createdAtMillis, System.currentTimeMillis())
        notice?.let { NoticeCard(it, onSync, onDownloadUpdate) }

        if (region == null) {
            SectionCard(title = stringResource(R.string.home_primeiro_uso)) {
                Text(
                    stringResource(R.string.home_primeiro_uso_texto),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FieldButton(stringResource(R.string.home_baixar_dados), onSync, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload)
            }
        } else if (region.missing.isNotEmpty()) {
            SectionCard(title = stringResource(R.string.home_dados_incompletos)) {
                Text(stringResource(R.string.home_faltam, region.missing.joinToString { it.title }), style = MaterialTheme.typography.bodyMedium)
                FieldButton(stringResource(R.string.home_completar), onSync, Modifier.fillMaxWidth(), tonal = true, icon = Icons.Filled.Sync)
            }
        }

        Text(
            stringResource(R.string.home_ferramentas), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 4.dp).semantics { heading() },
        )
        ToolTile(
            stringResource(R.string.home_sgis), stringResource(R.string.home_sgis_descricao),
            Icons.Filled.Map, ShubColors.Gis, enabled = region?.network != null || region?.basemap != null,
            disabledHint = stringResource(R.string.home_requer_os_dados_da_rede_e_dos_mapas),
        ) { onOpen(Tool.GIS) }
        ToolTile(
            stringResource(R.string.home_sfoto), stringResource(R.string.home_sfoto_descricao),
            Icons.Filled.CameraAlt, ShubColors.Camera, enabled = true,
        ) { onOpen(Tool.CAMERA) }

        SyncRow(status, hasData = region != null, onSync)
    }
}

/**
 * Aviso de versão: destacado (arquivos mais recentes que os instalados → botão que já baixa) ou discreto
 * (dados antigos). Tocar no aviso abre Atualizações.
 */
@Composable
private fun NoticeCard(n: VersionNotice, onSync: () -> Unit, onDownload: () -> Unit) {
    if (n.highlighted) {
        Surface(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onSync),
            color = ShubColors.Warn.copy(alpha = 0.18f), shape = RoundedCornerShape(16.dp),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.NewReleases, null, tint = ShubColors.Warn)
                    Spacer(Modifier.width(10.dp))
                    Text(n.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = ShubColors.Warn)
                }
                Text(n.text, style = MaterialTheme.typography.bodyMedium)
                FieldButton(stringResource(R.string.home_baixar_atualizacao), onDownload, Modifier.fillMaxWidth(), icon = Icons.Filled.CloudDownload, color = ShubColors.Warn)
            }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onSync).padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.home_aviso, n.title, n.text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ToolTile(
    name: String, description: String, icon: ImageVector, color: Color, enabled: Boolean,
    disabledHint: String? = null, onClick: () -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(enabled = enabled, onClick = onClick),
        color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(20.dp),
    ) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(58.dp).clip(RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(color = color.copy(alpha = if (enabled) 0.2f else 0.08f), shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxSize()) {}
                Icon(icon, null, tint = if (enabled) color else color.copy(alpha = 0.4f), modifier = Modifier.size(32.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (enabled || disabledHint == null) description else disabledHint,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (enabled) Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SyncRow(s: HomeStatus, hasData: Boolean, onSync: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onSync),
        color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Sync, null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.home_atualizacoes), style = MaterialTheme.typography.titleSmall)
                // resultado da última verificação/download aqui mesmo (sem cartão separado no topo)
                val (text, color) = when {
                    s.busyTask != null -> s.busyTask to ShubColors.Warn
                    s.message != null -> s.message to when {
                        s.isError -> ShubColors.Danger
                        s.updatesAvailable -> ShubColors.Warn
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    s.updatesAvailable -> stringResource(R.string.home_ha_atualizacao_disponivel) to ShubColors.Warn
                    !s.online -> stringResource(R.string.home_sem_internet_trabalhando_offline) to MaterialTheme.colorScheme.onSurfaceVariant
                    !hasData -> stringResource(R.string.home_dados_disponiveis_para_baixar) to MaterialTheme.colorScheme.primary
                    s.lastCheck != null -> stringResource(R.string.home_em_dia) to MaterialTheme.colorScheme.onSurfaceVariant
                    else -> stringResource(R.string.home_ainda_nao_verificado) to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(text, style = MaterialTheme.typography.bodySmall, color = color)
                if (s.busyTask == null && s.lastCheck != null) {
                    Text(
                        stringResource(R.string.home_verificado_em, Formats.dateTime(s.lastCheck)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            StatusPill(if (s.online) s.network else stringResource(R.string.home_offline), if (s.online) StatusLevel.Ok else StatusLevel.Neutral)
        }
    }
}

