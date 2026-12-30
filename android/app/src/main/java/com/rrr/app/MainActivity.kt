package com.rrr.app

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.remember
import com.rrr.app.connection.AndroidPcDiscovery
import com.rrr.app.ui.RrrApp
import com.rrr.app.ui.theme.RRRTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Plein écran aussi autour de la caméra percée (paysage).
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        setContent {
            RRRTheme {
                RrrApp(discovery = remember { AndroidPcDiscovery(applicationContext) })
            }
        }
        MiseAJour.verifier(this)
    }
}
