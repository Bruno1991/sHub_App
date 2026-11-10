package com.saile.shub.feature.sync

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.SectionCard
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.ShubScreen
import com.saile.shub.data.device.Enrollment
import kotlinx.coroutines.launch

/** Ativação pelo link de convite (shub://enroll?code=…). O código é de uso único. */
@Composable
fun EnrollScreen(manager: SyncManager, code: String, onDone: () -> Unit) {
    val s by manager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Enrollment.Result?>(null) }

    ShubScreen("Ativar aparelho", onBack = onDone) {
        SectionCard {
            Text(
                if (s.enrolled) "Este aparelho já está ativado. Ativar de novo substitui a ativação anterior."
                else "Este convite libera o download dos dados da região e das atualizações do app pelo Wi-Fi.",
                style = MaterialTheme.typography.bodyLarge,
            )
            if (!s.wifi) Text("Ligue o Wi-Fi para ativar.", color = ShubColors.Warn)
        }
        when (val r = result) {
            is Enrollment.Result.Success -> SectionCard {
                Text("Aparelho ativado${if (r.note.isNotBlank()) " — ${r.note}" else ""}.", color = ShubColors.Ok, style = MaterialTheme.typography.titleMedium)
                Text("Agora baixe os dados da sua região na tela de atualizações.", style = MaterialTheme.typography.bodyMedium)
                FieldButton("Continuar", onDone, Modifier.fillMaxWidth())
            }
            else -> {
                if (r is Enrollment.Result.Failure) SectionCard { Text(r.message, color = ShubColors.Danger) }
                if (working) CircularProgressIndicator()
                FieldButton(
                    "Ativar", {
                        working = true
                        scope.launch { result = manager.enroll(code); working = false }
                    },
                    Modifier.fillMaxWidth(), icon = Icons.Filled.VerifiedUser, enabled = s.wifi && !working,
                )
            }
        }
    }
}
