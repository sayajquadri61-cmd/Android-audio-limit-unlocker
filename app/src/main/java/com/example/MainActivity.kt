package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.audio.AudioRuntimeController
import com.example.ui.DirectAmpApp
import com.example.ui.theme.DirectAmpTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        AudioRuntimeController.getInstance(applicationContext)
            .usbController
            .onUsbIntentReceived(intent)

        setContent {
            DirectAmpTheme(darkTheme = true) {
                DirectAmpApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AudioRuntimeController.getInstance(applicationContext)
            .usbController
            .onUsbIntentReceived(intent)
    }
}
