package com.saile.shub

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.saile.shub.core.designsystem.ShubTheme
import com.saile.shub.data.device.DeviceIdentity

class MainActivity : ComponentActivity() {
    /** Código de convite recebido por link (consumido pela navegação). */
    private val pendingInvite = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        val container = (application as ShubApp).container
        setContent {
            ShubTheme {
                ShubNavHost(container, pendingInvite)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action == Intent.ACTION_VIEW && data.scheme == "shub" && data.host == "enroll") {
            val code = data.getQueryParameter("code")
            if (DeviceIdentity.isValidInvite(code)) pendingInvite.value = code
        }
    }
}
