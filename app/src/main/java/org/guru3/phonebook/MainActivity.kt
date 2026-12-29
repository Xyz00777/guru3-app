package org.guru3.phonebook

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

class MainActivity : ComponentActivity() {
    private val settingsStore by lazy { SharedSettingsStore(applicationContext) }
    private val model by viewModels<PhonebookViewModel> {
        viewModelFactory {
            initializer {
                val app = applicationContext
                PhonebookViewModel(PublicDirectory.get(app), DailySchedule(app, settingsStore),
                    settingsStore) { RoomCache.privateSession(app) }
            }
        }
    }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) = model.setNetwork(false, false)
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            updateNetwork(caps)
        }
    }

    private fun updateNetwork(caps: NetworkCapabilities?) {
        model.setNetwork(
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        )
    }

    override fun onStart() {
        super.onStart()
        updateNetwork(connectivity.getNetworkCapabilities(connectivity.activeNetwork))
        model.reloadLocal()
        connectivity.registerDefaultNetworkCallback(networkCallback, Handler(mainLooper))
    }

    override fun onStop() {
        if (!isChangingConfigurations && model.state.value.download != null) {
            model.handle(Action.CancelDownload)
        }
        connectivity.unregisterNetworkCallback(networkCallback)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            PublicDirectory.get(applicationContext).backgroundUpdates.collect {
                if (model.state.value.account == null) model.reloadLocal()
            }
        }
        enableEdgeToEdge()
        setContent {
            val screen by model.state.collectAsStateWithLifecycle()
            DisposableEffect(screen.download != null) {
                if (screen.download != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            PhonebookScreen(screen) { action ->
                when (action) {
                    is Action.Dial -> dial(action.number)
                    is Action.Copy -> copy(action.number)
                    is Action.Sip -> sip(action.number)
                    is Action.OpenSite -> openSite(action.url)
                    else -> model.handle(action)
                }
            }
        }
    }

    private fun localized(): Context {
        val tag = settingsStore.load().language
        if (tag == "system") return this
        val config = Configuration(resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        }
        return createConfigurationContext(config)
    }

    private fun openSite(url: String) {
        if (url !in setOf("https://eventphone.de/", "https://guru3.eventphone.de/")) return
        val text = localized()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            android.app.AlertDialog.Builder(this)
                .setMessage(text.getString(R.string.no_browser_message, url))
                .setPositiveButton(text.getString(R.string.copy_link)) { _, _ ->
                    getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText(text.getString(R.string.website), url))
                }.setNegativeButton(text.getString(R.string.cancel), null).show()
        }
    }

    private fun copy(number: String) {
        if (!number.matches(Regex("[0-9*#]{1,32}"))) return
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(localized().getString(R.string.extension), number))
        Toast.makeText(localized(), localized().getString(R.string.extension_copied, number), Toast.LENGTH_SHORT).show()
    }

    private fun sip(number: String) {
        if (!number.matches(Regex("[0-9*#]{1,32}"))) return
        val intent = Intent(Intent.ACTION_VIEW, "sip:$number".toUri())
        try {
            startActivity(Intent.createChooser(intent, localized().getString(R.string.sip_chooser)))
        } catch (_: ActivityNotFoundException) {
            copyFallback(number)
        }
    }

    private fun copyFallback(number: String) {
        val text = localized()
        android.app.AlertDialog.Builder(this)
            .setMessage(text.getString(R.string.cannot_open_extension, number))
            .setPositiveButton(text.getString(R.string.copy_extension)) { _, _ -> copy(number) }
            .setNegativeButton(text.getString(R.string.cancel), null).show()
    }

    private fun dial(number: String) {
        if (number.matches(Regex("[0-9]{1,32}"))) {
            try {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
                return
            } catch (_: ActivityNotFoundException) {
                // Offer the same fallback as for non-numeric service codes.
            }
        }
        copyFallback(number)
    }
}
