package dev.sorrowrain.starfold

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.services.DataStore
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.StarfoldTheme
import dev.sorrowrain.starfold.views.MainTabView

class AppActivity : ComponentActivity() {
    private val dataStore: DataStore
        get() = (application as StarfoldApplication).dataStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Restored activities can receive a new callback too. Dispatch consumes intent.data.
        dispatchOAuthCallbackIfPresent(intent)

        setContent {
            StarfoldTheme {
                CompositionLocalProvider(
                    LocalDataStore provides dataStore,
                    LocalCatalogRegion provides dataStore.serverRegion
                ) {
                    MainTabView()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchOAuthCallbackIfPresent(intent)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.MANUFACTURER.equals("HONOR", ignoreCase = true) && Build.VERSION.SDK_INT in 36..37) {
            // MagicOS captures the edge touches that a full-screen activity would use for progress.
            // Resubmit the layout after attachment so WM Shell sends progress to the back callback.
            window.decorView.post { window.attributes = window.attributes }
        }
    }

    override fun onResume() {
        super.onResume()
        dataStore.checkAppUpdateOnForeground()
    }

    private fun dispatchOAuthCallbackIfPresent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "maimaidata" && uri.encodedAuthority == "oauth" && uri.encodedPath == "/lxns") {
            intent.data = null
            dataStore.onOAuthCallbackIntent(uri.toString())
        }
    }
}
