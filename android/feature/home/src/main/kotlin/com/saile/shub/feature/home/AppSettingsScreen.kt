package com.saile.shub.feature.home

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.SettingsScreen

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
    // lido na composição: o aviso sai de dentro do onClick (que não é composable)
    val testerOnText = stringResource(R.string.home_modo_de_testes_ligado)
    var taps by rememberSaveable { mutableIntStateOf(0) }
    SettingsScreen(onBack) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            Section(stringResource(R.string.home_dados_e_atualizacoes))
            Item(
                Icons.Filled.Sync, stringResource(R.string.home_atualizacoes),
                info.updatesStatus, onClick = onOpenUpdates,
                trailing = { Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null) },
                highlight = info.updatesAvailable,
            )
            info.storageUsed?.let { used ->
                Item(
                    Icons.Filled.Storage, stringResource(R.string.home_armazenamento),
                    info.storageFree?.let { stringResource(R.string.home_armazenamento_usado_livre, Formats.bytes(used), Formats.bytes(it)) }
                        ?: stringResource(R.string.home_armazenamento_usado, Formats.bytes(used)),
                    onClick = onOpenUpdates,
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section(stringResource(R.string.home_sobre))
            Item(
                Icons.Filled.Info, stringResource(R.string.home_versao_do_app),
                if (info.testerMode) stringResource(R.string.home_versao_modo_de_testes, info.appVersion) else info.appVersion,
                onClick = {
                    if (info.testerMode) return@Item
                    taps += 1
                    val left = TESTER_TAPS - taps
                    when {
                        left <= 0 -> { onTesterMode(true); taps = 0; Toast.makeText(context, testerOnText, Toast.LENGTH_SHORT).show() }
                        // o número de toques só existe no toque: formata aqui, fora da composição
                        left <= 3 -> Toast.makeText(context, context.getString(R.string.home_mais_toques, left.toString()), Toast.LENGTH_SHORT).show()
                    }
                },
            )
            Item(
                Icons.Filled.Info, stringResource(R.string.home_dados_da_regiao),
                if (info.regionName != null) stringResource(R.string.home_regiao_versao, info.regionName, info.dataVersion.toString())
                else stringResource(R.string.home_nenhuma_regiao_instalada),
            )
            if (info.attribution.isNotEmpty()) {
                Text(
                    stringResource(R.string.home_fontes_dos_dados, info.attribution.joinToString(separator = "\n")),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            if (info.testerMode) {
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Section(stringResource(R.string.home_modo_de_testes))
                Item(
                    Icons.Filled.Science, stringResource(R.string.home_canal_de_teste), stringResource(R.string.home_canal_de_teste_descricao),
                    onClick = { onTestChannel(!info.testChannel) },
                    trailing = { Switch(checked = info.testChannel, onCheckedChange = onTestChannel) },
                )
                Item(
                    Icons.Filled.Science, stringResource(R.string.home_desligar_o_modo_de_testes),
                    stringResource(R.string.home_volta_para_o_canal_normal), onClick = { onTesterMode(false) },
                )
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
