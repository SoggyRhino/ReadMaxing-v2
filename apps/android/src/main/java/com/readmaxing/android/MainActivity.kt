package com.readmaxing.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.readmaxing.android.ui.navigation.ReadMaxingApp
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.auth.PairingDeepLink
import com.readmaxing.core.auth.PairingLinkParseResult

class MainActivity : ComponentActivity() {

    private var pendingPairingLink by mutableStateOf<PairingLinkParseResult.Valid?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        val library = (application as ReadMaxingApplication).container.library
        setContent {
            ReadMaxingTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ReadMaxingApp(
                        library = library,
                        pendingDeepLink = pendingPairingLink,
                        onDeepLinkConsumed = { pendingPairingLink = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val dataString = intent?.dataString ?: return
        val parsed = PairingDeepLink.parse(dataString)
        if (parsed is PairingLinkParseResult.Valid) {
            pendingPairingLink = parsed
        }
    }
}
