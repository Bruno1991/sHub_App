package com.saile.shub.feature.home

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.ShubTopBar

/** O que a tela de Configurações mostra (vem do :app, sem acoplar features). */
data class AppSettingsInfo(
    val appVersion: String,
    val regionName: String?,
    val dataVersion: String?,
    /** Texto curto do estado das atualizações (ex.: "Em dia", "2 atualizações disponíveis"). */
    val updatesStatus: String,
    val updatesAvailable: Boolean,
    val storageUsed: Long?,
    val storageFree: Long?,
    val attribution: List<String>,
    val testerMode: Boolean,
    val testChannel: Boolean,
)

/** Toques na versão para ligar o modo de testes (padrão "opções do desenvolvedor" do Android). */
const val TESTER_TAPS = 7

/**
 * Configurações do app (engrenagem da Home): atualizações e armazenamento, sobre (versão, dados, atribuições) e, com o
 * modo de testes ligado, o canal de teste. Os ajustes de cada ferramenta continuam na engrenagem dela.
 */
@Composable
fun AppSettingsScreen(
    info: AppSettingsInfo,
    onBack: () -> Unit,
    onOpenUpdates: () -> Unit,
    onTesterMode: (Boolean) -> Unit,
    onTestChannel: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var taps by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(topBar = { ShubTopBar("Configurações", onBack) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            Section("Dados e atualizações")
            Item(
                Icons.Filled.Sync, "Atualizações",
                info.updatesStatus, onClick = onOpenUpdates,
                trailing = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) },
                highlight = info.updatesAvailable,
            )
            info.storageUsed?.let { used ->
                Item(
                    Icons.Filled.Storage, "Armazenamento",
                    "sHub: ${Formats.bytes(used)}" + (info.storageFree?.let { " · livre: ${Formats.bytes(it)}" } ?: ""),
                    onClick = onOpenUpdates,
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Sobre")
            Item(
                Icons.Filled.Info, "Versão do app", info.appVersion + if (info.testerMode) " · modo de testes" else "",
                onClick = {
                    if (info.testerMode) return@Item
                    taps += 1
                    val left = TESTER_TAPS - taps
                    when {
                        left <= 0 -> { onTesterMode(true); taps = 0; Toast.makeText(context, "Modo de testes ligado", Toast.LENGTH_SHORT).show() }
                        left <= 3 -> Toast.makeText(context, "Mais $left toque(s) para o modo de testes", Toast.LENGTH_SHORT).show()
                    }
                },
            )
            Item(
                Icons.Filled.Info, "Dados da região",
                if (info.regionName != null) "${info.regionName} · versão ${info.dataVersion}" else "Nenhuma região instalada",
            )
            if (info.attribution.isNotEmpty()) {
                Text(
                    info.attribution.joinToString(separator = "\n", prefix = "Fontes dos dados:\n"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            if (info.testerMode) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section("Modo de testes")
                Item(
                    Icons.Filled.Science, "Canal de teste", "Recebe versões em teste antes da equipe (pasta teste/ do servidor).",
                    onClick = { onTestChannel(!info.testChannel) },
                    trailing = { Switch(checked = info.testChannel, onCheckedChange = onTestChannel) },
                )
                Item(Icons.Filled.Science, "Desligar o modo de testes", "Volta para o canal normal.", onClick = { onTesterMode(false) })
            }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun Item(
    icon: ImageVector, title: String, subtitle: String, onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null, highlight: Boolean = false,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle, color = if (highlight) ShubColors.Warn else MaterialTheme.colorScheme.onSurfaceVariant) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}
