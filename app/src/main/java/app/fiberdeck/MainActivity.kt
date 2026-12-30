package app.fiberdeck

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fiberdeck.ui.FiberDeckApp
import app.fiberdeck.ui.NavRequest

class MainActivity : ComponentActivity() {

    /** Pending tile/widget navigation, consumed by the Compose app. */
    private var navRequest by mutableStateOf<NavRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        navRequest = intent.toNavRequest()
        setContent {
            FiberDeckApp(
                navRequest = navRequest,
                onNavConsumed = { navRequest = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        navRequest = intent.toNavRequest()
    }

    private fun Intent?.toNavRequest(): NavRequest? {
        if (this == null) return null
        val tab = getStringExtra(AppNavigation.EXTRA_TAB)
        val reboot = getBooleanExtra(AppNavigation.EXTRA_REBOOT_CONFIRM, false)
        if (tab == null && !reboot) return null
        return NavRequest(tab = tab, rebootConfirm = reboot)
    }
}
