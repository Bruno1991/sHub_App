package com.saile.shub.feature.home

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.SectionCard
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.StatusLevel
import com.saile.shub.core.designsystem.StatusPill
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.PackageKind

enum class Tool { GIS, ROUTE, CAMERA }

/** Resumo para a tela inicial (vem do SyncManager, sem acoplar os módulos). */
data class HomeStatus(
    val wifi: Boolean,
    val enrolled: Boolean,
    val busyTask: String?,
    val unsent: Int,
    val updatesAvailable: Boolean,
)

@Composable
fun HomeScreen(region: ActiveRegion?, status: HomeStatus, appVersion: String, onOpen: (Tool) -> Unit, onSync: () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("sHub", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                Text(
                    region?.let { "${it.manifest.name} · dados ${it.manifest.version}" } ?: "Sem dados de região",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                region == null -> StatusPill("Sem dados", StatusLevel.Warn)
                region.missing.isEmpty() -> StatusPill("Pronto offline", StatusLevel.Ok)
                else -> StatusPill("Incompleto", StatusLevel.Warn)
            }
        }

        if (region == null) {
            SectionCard(title = "Primeiro uso") {
                Text(
                    if (status.enrolled) "Baixe os dados da sua região (rede, clientes e mapas) com Wi-Fi. Depois, tudo funciona sem internet."
                    else "Abra o link de convite neste celular para ativá-lo. O sFoto já funciona sem ativação.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (status.enrolled) FieldButton("Baixar dados", onSync, Modifier.fillMaxWidth(), icon = Icons.Filled.Sync)
            }
        } else if (region.missing.isNotEmpty()) {
            SectionCard(title = "Dados incompletos") {
                Text("Faltam: " + region.missing.joinToString { it.title } + ".", style = MaterialTheme.typography.bodyMedium)
                FieldButton("Completar no Wi-Fi", onSync, Modifier.fillMaxWidth(), tonal = true, icon = Icons.Filled.Sync)
            }
        }

        ToolTile(
            "sGis", "Mapa da rede elétrica, satélite, busca de UC, medidor, cliente e ativos, medições e anomalias.",
            Icons.Filled.Map, ShubColors.Gis, enabled = region?.network != null || region?.basemap != null,
            disabledHint = "Requer os dados da região",
        ) { onOpen(Tool.GIS) }
        ToolTile(
            "sRota", "Rotas de leitura: UCs na sequência, mapa, navegação e marcação de situação.",
            Icons.Filled.Route, ShubColors.Route, enabled = region?.clients != null,
            disabledHint = "Requer a base de clientes",
        ) { onOpen(Tool.ROUTE) }
        ToolTile(
            "sFoto", "Câmera com carimbo: data e hora, coordenadas UTM, município, azimute e identificação do ativo.",
            Icons.Filled.CameraAlt, ShubColors.Camera, enabled = true,
        ) { onOpen(Tool.CAMERA) }

        SyncRow(status, onSync)
        Spacer(Modifier.height(4.dp))
        Text(
            "Versão $appVersion" + (region?.manifest?.attribution?.takeIf { it.isNotEmpty() }?.joinToString(prefix = " · Dados: ") ?: ""),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
private fun SyncRow(s: HomeStatus, onSync: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onSync),
        color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Sync, null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Atualizações", style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        s.busyTask != null -> s.busyTask
                        !s.enrolled -> "Aparelho não ativado"
                        s.updatesAvailable -> "Há atualização disponível"
                        s.unsent > 0 -> "${s.unsent} registro(s) aguardando envio"
                        !s.wifi -> "Sem Wi-Fi · trabalhando offline"
                        else -> "Em dia"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.updatesAvailable || s.busyTask != null) ShubColors.Warn else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(if (s.wifi) "Wi-Fi" else "Offline", if (s.wifi) StatusLevel.Ok else StatusLevel.Neutral)
        }
    }
}

