package com.saile.shub.feature.camera

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lixeira do sFoto: toque seleciona; restaurar devolve à galeria, excluir de vez não tem volta.
 * Os itens somem sozinhos após [MediaTrash.RETENTION_DAYS] dias.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrashScreen(repo: MediaRepository, trash: MediaTrash, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<TrashItem>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<Uri>()) }
    var confirm by remember { mutableStateOf<List<TrashItem>?>(null) }
    LaunchedEffect(reload) {
        val list = withContext(Dispatchers.IO) { trash.list() }
        items = list
        selected = selected intersect list.map { it.uri }.toSet()
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { reload++ }
    fun run(chosen: List<TrashItem>, done: String, action: (List<TrashItem>) -> MediaResult) = scope.launch {
        when (val r = withContext(Dispatchers.IO) { action(chosen) }) {
            MediaResult.Done -> Toast.makeText(context, done, Toast.LENGTH_SHORT).show()
            is MediaResult.NeedsConsent -> consent.launch(IntentSenderRequest.Builder(r.intent).build())
            MediaResult.Failed -> Toast.makeText(context, "Não foi possível concluir para todos os arquivos.", Toast.LENGTH_SHORT).show()
        }
        selected = emptySet()
        reload++
    }

    BackHandler(enabled = selected.isNotEmpty()) { selected = emptySet() }
    val list = items.orEmpty()
    val chosen = list.filter { it.uri in selected }
    Scaffold(topBar = {
        if (selected.isNotEmpty()) TopAppBar(
            title = { Text(if (selected.size == 1) "1 selecionado" else "${selected.size} selecionados") },
            navigationIcon = { IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.camera_cancelar_selecao)) } },
            actions = {
                IconButton(onClick = { selected = if (selected.size == list.size) emptySet() else list.map { it.uri }.toSet() }) {
                    Icon(Icons.Filled.SelectAll, stringResource(R.string.camera_selecionar_tudo))
                }
                IconButton(onClick = { run(chosen, plural(chosen.size, "1 arquivo de volta à galeria.", "${chosen.size} arquivos de volta à galeria."), trash::restore) }) {
                    Icon(Icons.Filled.RestoreFromTrash, stringResource(R.string.camera_restaurar))
                }
                IconButton(onClick = { confirm = chosen }) { Icon(Icons.Filled.DeleteForever, stringResource(R.string.camera_excluir_de_vez)) }
            },
        ) else TopAppBar(
            title = { Text(stringResource(R.string.camera_lixeira)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.camera_voltar)) } },
            actions = { if (list.isNotEmpty()) TextButton(onClick = { confirm = list }) { Text(stringResource(R.string.camera_esvaziar)) } },
        )
    }) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            Text(
                "Toque para selecionar. Os arquivos ficam aqui por ${MediaTrash.RETENTION_DAYS} dias e depois são apagados de vez.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                items == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.camera_a_lixeira_esta_vazia), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> LazyVerticalGrid(
                    GridCells.Fixed(3), Modifier.fillMaxSize().padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    items(list, key = { it.uri.toString() }) { item ->
                        val isSelected = item.uri in selected
                        val toggle = { selected = if (isSelected) selected - item.uri else selected + item.uri }
                        val days = MediaTrash.daysLeft(item.expiresMs)
                        MediaThumb(
                            load = { repo.thumbnail(item.uri, item.isVideo, 256) }, key = item.uri, isVideo = item.isVideo,
                            selected = isSelected, selecting = true, onClick = toggle, onLongClick = toggle,
                            footer = if (days <= 1) "apaga hoje" else "$days dias",
                        )
                    }
                }
            }
        }
    }

    confirm?.let { targets ->
        val all = targets.size == list.size
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (all) "Esvaziar a lixeira?" else "Excluir de vez?") },
            text = { Text(plural(targets.size, "1 arquivo será apagado", "${targets.size} arquivos serão apagados") + " do aparelho. Não dá para desfazer.") },
            confirmButton = {
                TextButton(onClick = { confirm = null; run(targets, plural(targets.size, "1 arquivo apagado de vez.", "${targets.size} arquivos apagados de vez."), trash::deleteForever) }) {
                    Text(stringResource(R.string.camera_excluir_de_vez))
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.camera_cancelar)) } },
        )
    }
}
