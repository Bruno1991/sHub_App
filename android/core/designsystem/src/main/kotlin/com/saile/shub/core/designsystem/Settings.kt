package com.saile.shub.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/*
 * Tela "Configurações" das ferramentas (padrão do sFoto original): barra com voltar, chaves e seções que expandem.
 * Escolha única = opção em pílula destacada; escolha múltipla = linha com caixa de marcação. Usada pelo sFoto e pelo sGis.
 */

@Composable
fun SettingsScreen(onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(topBar = { ShubTopBar(stringResource(R.string.ds_settings), onBack) }, containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), content = content)
    }
}

/** Linha com chave: a linha toda é UM alvo (toque e leitor de tela: "chave, ligada/desligada"). */
@Composable
fun SettingsSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Seção que expande ao tocar no título. [supporting] = linha de resumo sob o título; [nested] = subseção dentro
 * de outra seção (título menor, sem recuo extra).
 */
@Composable
fun SettingsSection(
    title: String,
    initiallyOpen: Boolean = false,
    supporting: String? = null,
    nested: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var open by rememberSaveable(title) { mutableStateOf(initiallyOpen) }
    // leitor de tela: o cabeçalho é um título navegável e diz se a seção está expandida ou recolhida
    val state = stringResource(if (open) R.string.ds_expanded else R.string.ds_collapsed)
    Row(
        Modifier.fillMaxWidth()
            .semantics { heading(); stateDescription = state }
            .clickable { open = !open }
            .padding(horizontal = if (nested) 0.dp else 16.dp, vertical = if (nested) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (nested) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            stringResource(if (open) R.string.ds_collapse else R.string.ds_expand))
    }
    if (open) Column(Modifier.padding(horizontal = if (nested) 0.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
}

/** Seção de escolha única: cada opção em pílula, a selecionada destacada. */
@Composable
fun <T> SettingsChoice(
    title: String,
    options: List<Pair<String, T>>,
    selected: T,
    initiallyOpen: Boolean = false,
    onSelect: (T) -> Unit,
) = SettingsSection(title, initiallyOpen) {
    // grupo de rádio para o leitor de tela ("1 de 3"); mesmo espaçamento da seção entre as opções
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (label, value) ->
            val isSelected = value == selected
            val colors = MaterialTheme.colorScheme
            Text(
                label,
                Modifier.fillMaxWidth()
                    .background(if (isSelected) colors.secondaryContainer else colors.surface, RoundedCornerShape(50))
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(value) })
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                color = if (isSelected) colors.onSecondaryContainer else colors.onSurface,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            )
        }
    }
}

/** Linha de escolha múltipla: ícone opcional, rótulo, linha de apoio e caixa de marcação (a linha toda alterna). */
@Composable
fun SettingsCheckbox(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    supporting: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() }).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) { leading(); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(checked = checked, onCheckedChange = null)
    }
}
