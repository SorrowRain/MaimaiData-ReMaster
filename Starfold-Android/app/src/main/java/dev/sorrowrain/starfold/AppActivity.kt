package dev.sorrowrain.starfold

import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.sorrowrain.starfold.components.LocalCatalogRegion
import dev.sorrowrain.starfold.services.DataStore
import dev.sorrowrain.starfold.services.LocalAppIconState
import dev.sorrowrain.starfold.services.LocalDataStore
import dev.sorrowrain.starfold.theme.StarfoldTheme
import dev.sorrowrain.starfold.views.MainTabView
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppActivity : ComponentActivity() {
    private val appIconState
        get() = (application as StarfoldApplication).appIconState
    private val dataStore: DataStore
        get() = (application as StarfoldApplication).dataStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Restored activities can receive a new callback too. Dispatch consumes intent.data.
        dispatchOAuthCallbackIfPresent(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    snapshotFlow { dataStore.automaticCatalogEnabled }.first { it }
                    catalogConnectivity().collect { dataStore.catalogNetworkChanged(it) }
                } finally {
                    dataStore.catalogNetworkChanged(null)
                }
            }
        }

        setContent {
            StarfoldTheme {
                CompositionLocalProvider(
                    LocalAppIconState provides appIconState,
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
        appIconState.refresh()
        dataStore.checkAppUpdateOnForeground()
    }

    private fun catalogConnectivity() = callbackFlow<Long?> {
        val manager = getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null

            override fun onAvailable(network: Network) {
                current = network
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (current != network) return
                // The OS connectivity probe can fail while the catalog is reachable.
                trySend(network.networkHandle.takeIf { capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) })
            }

            override fun onLost(network: Network) {
                if (current != network) return
                current = null
                trySend(null)
            }
        }
        val registered = try {
            // No callback is delivered when registration starts offline.
            if (manager != null && manager.activeNetwork == null) trySend(null)
            manager?.registerDefaultNetworkCallback(callback)
            manager != null
        } catch (_: RuntimeException) {
            false
        }
        // Still check once on resume if the system rejects the callback.
        if (!registered) trySend(0L)
        awaitClose { if (registered) manager?.unregisterNetworkCallback(callback) }
    }

    private fun dispatchOAuthCallbackIfPresent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "maimaidata" && uri.encodedAuthority == "oauth" && uri.encodedPath == "/lxns") {
            intent.data = null
            dataStore.onOAuthCallbackIntent(uri.toString())
        }
    }
}
