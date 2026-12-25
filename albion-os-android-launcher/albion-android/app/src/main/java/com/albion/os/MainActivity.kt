package com.albion.os

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * Albion OS - Android launcher host.
 *
 * This Activity is a thin native shell: the entire UI is the bundled
 * Albion OS HTML/CSS/JS running in a WebView (app/src/main/assets/index.html,
 * unmodified except where it previously called functions that didn't
 * exist, or simulated things a real OS shell shouldn't fake). Everything
 * this file exposes to that JS via the "Android" bridge talks to real
 * Android APIs - real WiFi/network state, real device storage through
 * the Storage Access Framework - never a simulated result.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingImportParentUri: Uri? = null
    private lateinit var connectivityManager: ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiStateReceiver: BroadcastReceiver? = null

    private val pickDirectoryLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            val doc = DocumentFile.fromTreeUri(this, uri)
            val name = doc?.name ?: "Folder"
            runOnJs("onFolderPicked(${jsString(uri.toString())}, ${jsString(name)})")
        }
    }

    private val pickFileToImportLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val srcUri = result.data?.data
        val parent = pendingImportParentUri
        if (result.resultCode == Activity.RESULT_OK && srcUri != null && parent != null) {
            try {
                val parentDoc = DocumentFile.fromTreeUri(this, parent)
                val srcName = queryDisplayName(srcUri) ?: "imported_file"
                val mime = contentResolver.getType(srcUri) ?: "application/octet-stream"
                val newDoc = parentDoc?.createFile(mime, srcName)
                if (newDoc != null) {
                    contentResolver.openInputStream(srcUri)?.use { input ->
                        contentResolver.openOutputStream(newDoc.uri)?.use { output ->
                            input.copyTo(output)
                        }
                    }
                    runOnJs("onFileImported(true, '')")
                } else {
                    runOnJs("onFileImported(false, ${jsString("could not create the destination file")})")
                }
            } catch (e: Exception) {
                runOnJs("onFileImported(false, ${jsString(e.message ?: "unknown error")})")
            }
        } else {
            runOnJs("onFileImported(false, ${jsString("cancelled")})")
        }
    }

    private val requestLocationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result ignored: getNetworkInfo() just reports "" for ssid if not granted - honest either way */ }

    private fun jsString(s: String): String = JSONObject.quote(s)

    private fun runOnJs(script: String) {
        runOnUiThread { webView.evaluateJavascript(script, null) }
    }

    private fun queryDisplayName(uri: Uri): String? {
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (it.moveToFirst() && nameIndex >= 0) return it.getString(nameIndex)
        }
        return null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true

        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(AndroidBridge(), "Android")
        webView.loadUrl("file:///android_asset/index.html")

        // Needed to read the connected Wi-Fi network's real SSID (an
        // Android OS requirement since Wi-Fi info can hint at location -
        // not something this app uses for tracking). Without this
        // permission granted, getNetworkInfo() honestly reports an empty
        // ssid rather than a fake one.
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestLocationPermission.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }

        registerNetworkCallbacks()
    }

    override fun onDestroy() {
        super.onDestroy()
        networkCallback?.let { connectivityManager.unregisterNetworkCallback(it) }
        wifiStateReceiver?.let { unregisterReceiver(it) }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            // This app can be selected as the device Home app - back should
            // never exit to another app's task, it should just go to this
            // OS's own home screen, same as a real launcher's back button.
            webView.evaluateJavascript("if (typeof goHome === 'function') goHome();", null)
        }
    }

    private fun registerNetworkCallbacks() {
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder().build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = notifyNetworkChanged()
            override fun onLost(network: Network) = notifyNetworkChanged()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = notifyNetworkChanged()
        }
        connectivityManager.registerNetworkCallback(request, callback)
        networkCallback = callback

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = notifyNetworkChanged()
        }
        val filter = IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
        wifiStateReceiver = receiver
    }

    private fun notifyNetworkChanged() {
        runOnJs("if (typeof onNetworkStateChanged === 'function') onNetworkStateChanged();")
    }

    /** Everything callable from the web UI via `window.Android.*`. */
    inner class AndroidBridge {

        @JavascriptInterface
        fun getNetworkInfo(): String {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val activeNetwork = connectivityManager.activeNetwork
            val caps = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
            val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val wifiConnected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            @Suppress("DEPRECATION")
            val wifiEnabled = wm.isWifiEnabled

            var ssid = ""
            if (wifiConnected && ActivityCompat.checkSelfPermission(
                    this@MainActivity, android.Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                @Suppress("DEPRECATION")
                val info = wm.connectionInfo
                val rawSsid = info?.ssid ?: ""
                ssid = if (rawSsid == "<unknown ssid>") "" else rawSsid.trim('"')
            }

            val json = JSONObject()
            json.put("online", online)
            json.put("wifiEnabled", wifiEnabled)
            json.put("wifiConnected", wifiConnected)
            json.put("ssid", ssid)
            return json.toString()
        }

        /** Opens the real system Wi-Fi panel/settings. A normal app cannot
         * silently flip Wi-Fi or join a network on modern Android - only
         * the user can, through this real system UI. */
        @JavascriptInterface
        fun openWifiPanel() {
            runOnUiThread {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startActivity(Intent(Settings.Panel.ACTION_WIFI))
                    } else {
                        startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    }
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun openBluetoothSettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
        }

        /** Lets the user grant access to a real folder on the device
         * (Storage Access Framework) - the only way any app, including
         * this one, can browse real storage on modern Android. */
        @JavascriptInterface
        fun pickDirectory() {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            runOnUiThread { pickDirectoryLauncher.launch(intent) }
        }

        @JavascriptInterface
        fun pickFileToImport(parentTreeUriString: String) {
            pendingImportParentUri = Uri.parse(parentTreeUriString)
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            runOnUiThread { pickFileToImportLauncher.launch(intent) }
        }

        @JavascriptInterface
        fun listDirectory(treeUriString: String): String {
            val result = JSONArray()
            try {
                val dir = DocumentFile.fromTreeUri(this@MainActivity, Uri.parse(treeUriString))
                dir?.listFiles()?.forEach { f ->
                    val entry = JSONObject()
                    entry.put("name", f.name ?: "")
                    entry.put("isDir", f.isDirectory)
                    entry.put("uri", f.uri.toString())
                    entry.put("mime", f.type ?: "")
                    entry.put("size", f.length())
                    result.put(entry)
                }
            } catch (_: Exception) {
                // Return whatever was gathered (possibly empty); the JS
                // side surfaces a real error to the user via its own catch.
            }
            return result.toString()
        }

        @JavascriptInterface
        fun readFile(uriString: String): String {
            return try {
                val uri = Uri.parse(uriString)
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return "(empty file)"
                if (bytes.size > 2 * 1024 * 1024) return "(file larger than 2 MB - preview not shown)"
                bytes.toString(Charsets.UTF_8)
            } catch (e: Exception) {
                "(could not read this file: ${e.message})"
            }
        }

        @JavascriptInterface
        fun readFileAsDataUrl(uriString: String): String {
            return try {
                val uri = Uri.parse(uriString)
                val mime = contentResolver.getType(uri) ?: "application/octet-stream"
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return ""
                if (bytes.size > 8 * 1024 * 1024) return "" // guard against huge images
                "data:$mime;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
            } catch (_: Exception) {
                ""
            }
        }
    }
}
