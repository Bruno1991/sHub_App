package com.saile.shub.feature.camera

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.saile.shub.core.designsystem.SettingsChoice
import com.saile.shub.core.designsystem.SettingsScreen
import com.saile.shub.core.designsystem.SettingsSwitch

/** Configurações do sFoto, como no original: chaves, Posição, Cor da fonte e Selecionar Logo. */
@Composable
fun PhotoSettingsScreen(prefs: PhotoPrefs, onChange: (PhotoPrefs) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val logos = remember { StampPainter.logos(context) }
    SettingsScreen(onBack) {
        SettingsSwitch("Exibir UTM", prefs.showUtm) { onChange(prefs.copy(showUtm = it)) }
        SettingsSwitch("Exibir GEO", prefs.showGeo) { onChange(prefs.copy(showGeo = it)) }
        SettingsSwitch("Exibir Altitude / Cota", prefs.showAltitude) { onChange(prefs.copy(showAltitude = it)) }
        SettingsSwitch("Exibir Azimute / Bússola", prefs.showAzimuth) { onChange(prefs.copy(showAzimuth = it)) }
        SettingsSwitch("Exibir Data e Hora", prefs.showDateTime) { onChange(prefs.copy(showDateTime = it)) }
        SettingsSwitch("Exibir Endereço", prefs.showAddress) { onChange(prefs.copy(showAddress = it)) }
        SettingsSwitch("Adicionar Nome do Usuário", prefs.showName) { onChange(prefs.copy(showName = it)) }
        if (prefs.showName) {
            var name by remember { mutableStateOf(prefs.userName) }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it; onChange(prefs.copy(userName = it)) },
                label = { Text("Nome do Usuário") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        SettingsSwitch("Fundo de Alto Contraste", prefs.showBackgroundBox) { onChange(prefs.copy(showBackgroundBox = it)) }
        SettingsSwitch("Grade de Enquadramento 3x3", prefs.showGrid) { onChange(prefs.copy(showGrid = it)) }
        SettingsSwitch("Som do Obturador", prefs.playShutterSound) { onChange(prefs.copy(playShutterSound = it)) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SettingsChoice("Posição", StampPosition.entries.map { it.label to it }, prefs.position) { onChange(prefs.copy(position = it)) }
        SettingsChoice("Cor da fonte", OverlayColor.entries.map { it.label to it }, prefs.overlayColor) { onChange(prefs.copy(overlayColor = it)) }
        SettingsChoice("Selecionar Logo", listOf<Pair<String, String?>>("Nenhuma" to null) + logos.map { it to it }, prefs.selectedLogo) {
            onChange(prefs.copy(selectedLogo = it))
        }
    }
}
