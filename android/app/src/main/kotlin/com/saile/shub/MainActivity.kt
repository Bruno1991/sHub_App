package com.saile.shub

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.saile.shub.core.designsystem.ShubTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as ShubApp).container
        setContent {
            ShubTheme {
                ShubNavHost(container)
            }
        }
    }
}
