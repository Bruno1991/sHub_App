package com.saile.shub.feature.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Configurações do sFoto, como no original: chaves, Posição, Cor da fonte e Selecionar Logo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoSettingsScreen(prefs: PhotoPrefs, onChange: (PhotoPrefs) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val logos = remember { StampPainter.logos(context) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Configurações") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
        )
    }) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SwitchRow("Exibir UTM", prefs.showUtm) { onChange(prefs.copy(showUtm = it)) }
            SwitchRow("Exibir GEO", prefs.showGeo) { onChange(prefs.copy(showGeo = it)) }
            SwitchRow("Exibir Altitude / Cota", prefs.showAltitude) { onChange(prefs.copy(showAltitude = it)) }
            SwitchRow("Exibir Azimute / Bússola", prefs.showAzimuth) { onChange(prefs.copy(showAzimuth = it)) }
            SwitchRow("Exibir Data e Hora", prefs.showDateTime) { onChange(prefs.copy(showDateTime = it)) }
            SwitchRow("Exibir Endereço", prefs.showAddress) { onChange(prefs.copy(showAddress = it)) }
            SwitchRow("Adicionar Nome do Usuário", prefs.showName) { onChange(prefs.copy(showName = it)) }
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
            SwitchRow("Fundo de Alto Contraste", prefs.showBackgroundBox) { onChange(prefs.copy(showBackgroundBox = it)) }
            SwitchRow("Grade de Enquadramento 3x3", prefs.showGrid) { onChange(prefs.copy(showGrid = it)) }
            SwitchRow("Som do Obturador", prefs.playShutterSound) { onChange(prefs.copy(playShutterSound = it)) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Section("Posição", StampPosition.entries.map { it.label to it }, prefs.position) { onChange(prefs.copy(position = it)) }
            Section("Cor da fonte", OverlayColor.entries.map { it.label to it }, prefs.overlayColor) { onChange(prefs.copy(overlayColor = it)) }
            Section("Selecionar Logo", listOf<Pair<String, String?>>("Nenhuma" to null) + logos.map { it to it }, prefs.selectedLogo) {
                onChange(prefs.copy(selectedLogo = it))
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> Section(title: String, options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, if (open) "Recolher" else "Expandir")
    }
    if (open) Column(Modifier.padding(horizontal = 16.dp)) {
        options.forEach { (label, value) ->
            val isSelected = value == selected
            Text(
                label,
                Modifier.fillMaxWidth().padding(vertical = 2.dp)
                    .background(if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface, RoundedCornerShape(50))
                    .clickable { onSelect(value) }.padding(horizontal = 16.dp, vertical = 12.dp),
                color = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}
