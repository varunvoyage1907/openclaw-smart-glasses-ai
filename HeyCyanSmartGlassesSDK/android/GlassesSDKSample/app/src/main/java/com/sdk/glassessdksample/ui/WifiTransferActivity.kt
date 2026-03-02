package com.sdk.glassessdksample.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.oudmon.ble.base.communication.CommandHandle
import com.oudmon.ble.base.communication.ICommandResponse
import com.oudmon.ble.base.communication.LargeDataHandler
import com.oudmon.ble.base.communication.req.GlassModelControlReq
import com.oudmon.ble.base.communication.rsp.BaseRspCmd
import com.oudmon.ble.base.communication.rsp.GlassModelControlResp
import com.sdk.glassessdksample.R
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * WiFi Transfer Activity - Exact port of iOS WiFiTransferManager + GlassesMediaDownloader
 * 
 * iOS SEQUENCE (from WiFiTransferManager.m):
 * 
 * STEP 1: Check if device is busy (isPeripheralFreeNow)
 * STEP 2: openWifiWithMode:QCOperatorDeviceModeTransfer → returns SSID + password
 * STEP 3: getDeviceWifiIPSuccess (up to 10 retries) → returns IP when hotspot is broadcasting
 * STEP 4: getDeviceConfigWithFinished → verify device state
 * STEP 5: Wait 5 seconds for hotspot to fully initialize
 * STEP 6: getDeviceWifiIPSuccess again (3 retries) → confirm hotspot is live
 * STEP 7: NEHotspotConfiguration → iOS joins WiFi
 * STEP 8: getDeviceConfigWithFinished → verify after WiFi config
 * STEP 9: Wait 15 seconds for iOS to join WiFi
 * STEP 10: Verify iOS connected to correct SSID
 * STEP 11: Test HTTP connection to device IP
 * STEP 12: Start media download
 * 
 * KEY iOS SDK FUNCTIONS:
 * - openWifiWithMode: Uses QCOperatorDeviceModeTransfer (0x04)
 * - getDeviceWifiIPSuccess: Gets IP when hotspot is broadcasting
 * - Password is ALWAYS "123456789" (hardcoded in iOS!)
 * - SSID format: "HeyCyan_XXXX"
 * 
 * ANDROID EQUIVALENT:
 * - glassesControl with [0x02, 0x01, 0x04] for transfer mode
 * - Response.p2pIp for IP address
 * - Response.workTypeIng == 4 means transfer mode active
 */
class WifiTransferActivity : AppCompatActivity() {
    
    companion object {
        private const val TAG = "WifiTransfer"
        private const val DEFAULT_PASSWORD = "123456789"
        
        // Priority IPs to test (from iOS implementation)
        private val PRIORITY_IPS = listOf(
            "192.168.43.1",  // Android hotspot default
            "192.168.4.1",   // ESP32/alternative
            "192.168.31.1"   // Some devices
        )
        
        private val FALLBACK_IPS = listOf(
            "192.168.1.1",
            "192.168.0.1",
            "192.168.100.1",
            "192.168.123.1",
            "192.168.137.1",
            "10.0.0.1",
            "172.20.10.1"
        )
        
        // Endpoints to test (from iOS)
        private val PRIORITY_ENDPOINTS = listOf(
            "/files/media.config",
            "/media.config",
            "/files/manifest",
            "/manifest"
        )
    }
    
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnStartTransfer: Button
    private lateinit var btnSkipToWifi: Button
    private lateinit var btnCancel: Button
    
    private var glassesIP: String? = null
    private var glassesSSID: String? = null
    private var isTransferring = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    
    // Retry counters (matching iOS)
    private var hotspotReadinessRetry = 0
    private var connectionVerificationAttempts = 0
    private var ipQueryRetry = 0
    private val maxHotspotRetries = 10
    private val maxConnectionAttempts = 6
    private val maxIpQueryRetries = 10
    
    private val coroutineScope = CoroutineScope(Dispatchers.Main + Job())
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wifi_transfer)
        
        initViews()
        setupClickListeners()
    }
    
    private fun initViews() {
        tvStatus = findViewById(R.id.tv_status)
        tvLog = findViewById(R.id.tv_log)
        scrollView = findViewById(R.id.scroll_log)
        progressBar = findViewById(R.id.progress_bar)
        btnStartTransfer = findViewById(R.id.btn_start_transfer)
        btnSkipToWifi = findViewById(R.id.btn_skip_to_wifi)
        btnCancel = findViewById(R.id.btn_cancel)
        
        progressBar.visibility = View.GONE
    }
    
    private fun setupClickListeners() {
        btnStartTransfer.setOnClickListener {
            if (!isTransferring) {
                startWifiTransfer()
            }
        }
        
        btnSkipToWifi.setOnClickListener {
            log("=== Skipping to WiFi Scan ===")
            log("Make sure glasses are in transfer mode!")
            isTransferring = true
            btnStartTransfer.isEnabled = false
            btnSkipToWifi.isEnabled = false
            progressBar.visibility = View.VISIBLE
            updateStatus("Scanning for glasses WiFi...")
            testConnectionWithCommonIPs()
        }
        
        btnCancel.setOnClickListener {
            cancelTransfer()
            finish()
        }
    }
    
    private fun log(message: String) {
        Log.i(TAG, message)
        runOnUiThread {
            tvLog.append("$message\n")
            scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }
    
    private fun updateStatus(status: String) {
        runOnUiThread {
            tvStatus.text = status
        }
    }
    
    private fun showToast(message: String) {
        runOnUiThread {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }
    
    // ==================== iOS SEQUENCE IMPLEMENTATION ====================
    
    /**
     * STEP 1: Start Transfer
     * iOS: Check isPeripheralFreeNow, then call openWifiWithMode
     */
    private fun startWifiTransfer() {
        isTransferring = true
        btnStartTransfer.isEnabled = false
        btnSkipToWifi.isEnabled = false
        progressBar.visibility = View.VISIBLE
        hotspotReadinessRetry = 0
        connectionVerificationAttempts = 0
        transferModeAttempt = 0
        ipQueryRetry = 0
        glassesIP = null
        glassesSSID = "HeyCyan"  // Will be updated if we get actual SSID
        
        log("=== Starting WiFi Transfer (iOS Sequence) ===")
        log("")
        log("iOS uses these steps:")
        log("1. openWifiWithMode:QCOperatorDeviceModeTransfer")
        log("2. getDeviceWifiIPSuccess (wait for IP)")
        log("3. Connect to WiFi hotspot")
        log("4. Test HTTP connection")
        log("5. Download files")
        log("")
        
        updateStatus("Step 1: Enabling Transfer Mode...")
        
        // iOS STEP 2: openWifiWithMode:QCOperatorDeviceModeTransfer
        enableTransferMode()
    }
    
    private var transferModeAttempt = 0
    private val maxTransferAttempts = 6
    
    /**
     * STEP 2: Enable Transfer Mode (iOS: openWifiWithMode)
     * 
     * iOS SDK: openWifiWithMode:QCOperatorDeviceModeTransfer
     * - QCOperatorDeviceModeTransfer = 0x04
     * - Returns SSID and password on success
     * 
     * Android: Send all known commands and don't wait for callbacks
     * (callbacks are unreliable on some SDK versions)
     */
    // Store the detected SSID from glasses response
    private var detectedSSID: String? = null
    private var ipQueryAttempt = 0
    private val maxIpQueryAttempts = 15  // iOS uses 10, we use 15 for safety
    
    private fun enableTransferMode() {
        transferModeAttempt++
        ipQueryAttempt = 0
        
        log("\n=== STEP 1: SENDING TRANSFER MODE COMMAND ===")
        log("iOS equivalent: openWifiWithMode:QCOperatorDeviceModeTransfer")
        
        runOnUiThread {
            updateStatus("Enabling transfer mode...")
        }
        
        // Send the transfer mode command - this tells glasses to start WiFi hotspot
        try {
            log("Sending: [0x02, 0x01, 0x04] (Transfer Mode = 0x04)")
            val cmd = byteArrayOf(0x02, 0x01, 0x04)
            
            LargeDataHandler.getInstance().glassesControl(cmd) { _, response ->
                log("Transfer Mode Response:")
                log("  dataType=${response.dataType}")
                log("  glassWorkType=${response.glassWorkType}")
                log("  workTypeIng=${response.workTypeIng}")
                log("  errorCode=${response.errorCode}")
                log("  p2pIp=${response.p2pIp}")
                
                // glassWorkType=4 means transfer mode was acknowledged
                if (response.glassWorkType == 4 || response.dataType == 1) {
                    log("")
                    log("*** TRANSFER MODE COMMAND ACCEPTED! ***")
                    log("Glasses are starting WiFi hotspot...")
                    log("Waiting for hotspot to broadcast (like iOS getDeviceWifiIPSuccess)...")
                    log("")
                    
                    runOnUiThread {
                        updateStatus("Hotspot starting...")
                    }
                    
                    // STEP 2: Wait for hotspot to be ready by polling for IP
                    // This is like iOS getDeviceWifiIPSuccess with retry logic
                    coroutineScope.launch {
                        delay(2000)  // Initial wait
                        waitForHotspotIP()
                    }
                }
            }
        } catch (e: Exception) {
            log("Command error: ${e.message}")
        }
        
        // Timeout fallback
        coroutineScope.launch {
            delay(8000)
            if (glassesIP == null && ipQueryAttempt == 0) {
                log("No response received, starting IP polling anyway...")
                waitForHotspotIP()
            }
        }
    }
    
    /**
     * Poll for the glasses IP address until hotspot is ready
     * iOS equivalent: getDeviceWifiIPSuccess with retry logic (up to 10 retries)
     */
    private fun waitForHotspotIP() {
        ipQueryAttempt++
        
        if (ipQueryAttempt > maxIpQueryAttempts) {
            log("\n=== HOTSPOT NOT DETECTED AFTER $maxIpQueryAttempts ATTEMPTS ===")
            log("The glasses may not have started the WiFi hotspot.")
            log("Trying to connect anyway with known SSID pattern...")
            
            // Try to connect anyway - the hotspot might be up but IP query failing
            autoConnectToGlassesWiFi()
            return
        }
        
        log("Checking for hotspot IP (attempt $ipQueryAttempt/$maxIpQueryAttempts)...")
        runOnUiThread {
            updateStatus("Waiting for hotspot ($ipQueryAttempt/$maxIpQueryAttempts)...")
        }
        
        // Send IP query command [0x02, 0x03] (cmdType=3 = GetIP)
        try {
            LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x03)) { _, response ->
                log("IP Query Response: dataType=${response.dataType}, p2pIp=${response.p2pIp}, errorCode=${response.errorCode}")
                
                val ip = response.p2pIp
                when {
                    !ip.isNullOrEmpty() && ip != "0.0.0.0" -> {
                        // SUCCESS! Got IP - hotspot is broadcasting
                        log("")
                        log("*** HOTSPOT IS READY! ***")
                        log("Glasses IP: $ip")
                        log("")
                        
                        // Correct malformed IP if needed
                        glassesIP = if (ip.startsWith("31.") || ip.startsWith("0.")) {
                            "192.168.43.1"  // Use common hotspot IP
                        } else {
                            ip
                        }
                        
                        runOnUiThread {
                            updateStatus("Hotspot ready! Connecting...")
                        }
                        
                        // Now connect to the WiFi
                        coroutineScope.launch {
                            delay(1000)
                            autoConnectToGlassesWiFi()
                        }
                    }
                    response.dataType == 3 -> {
                        // Got IP response type but no IP yet - hotspot still starting
                        log("Hotspot initializing, retrying in 2s...")
                        coroutineScope.launch {
                            delay(2000)
                            waitForHotspotIP()
                        }
                    }
                    else -> {
                        // Other response - keep trying
                        log("No IP yet, retrying in 2s...")
                        coroutineScope.launch {
                            delay(2000)
                            waitForHotspotIP()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            log("IP query error: ${e.message}")
            coroutineScope.launch {
                delay(2000)
                waitForHotspotIP()
            }
        }
    }
    
    /**
     * Auto-connect to glasses WiFi hotspot
     * This is the Android equivalent of iOS NEHotspotConfiguration
     * 
     * The glasses create a hotspot with:
     * - SSID pattern: "V03._XXXXXXXX" or "HeyCyan_XXXX"  
     * - Password: "123456789" (always)
     */
    private fun autoConnectToGlassesWiFi() {
        log("\n=== AUTO-CONNECTING TO GLASSES WIFI ===")
        log("Scanning for glasses WiFi hotspot...")
        
        runOnUiThread {
            updateStatus("Connecting to glasses WiFi...")
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+ uses WifiNetworkSpecifier
            connectWithNetworkSpecifier()
        } else {
            // Older Android uses WifiConfiguration
            connectWithWifiConfiguration()
        }
    }
    
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun connectWithNetworkSpecifier() {
        log("Using WifiNetworkSpecifier (Android 10+)")
        
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        
        // First, scan for available networks to find the exact SSID
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            val scanResults = wifiManager.scanResults
            val glassesNetwork = scanResults.find { 
                it.SSID.startsWith("V03") || it.SSID.startsWith("HeyCyan") 
            }
            
            if (glassesNetwork != null) {
                log("Found glasses network in scan: ${glassesNetwork.SSID}")
                detectedSSID = glassesNetwork.SSID
                connectWithExactSSID(glassesNetwork.SSID)
                return
            } else {
                log("Glasses network not found in scan results")
                log("Available networks: ${scanResults.take(5).map { it.SSID }}")
            }
        }
        
        // If not found in scan, try pattern matching (requires user to see the network in dialog)
        log("Trying pattern-based connection...")
        
        // Build a specifier that matches glasses hotspot pattern
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsidPattern(android.os.PatternMatcher("V03", android.os.PatternMatcher.PATTERN_PREFIX))
            .setWpa2Passphrase(DEFAULT_PASSWORD)
            .build()
        
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)  // Glasses WiFi has no internet
            .setNetworkSpecifier(specifier)
            .build()
        
        // Remove any existing callback
        networkCallback?.let { callback ->
            try {
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (e: Exception) {
                // Ignore
            }
        }
        
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                log("*** CONNECTED TO GLASSES WIFI! ***")
                
                // Bind this process to the glasses network
                connectivityManager.bindProcessToNetwork(network)
                
                runOnUiThread {
                    updateStatus("Connected to glasses WiFi!")
                    showToast("Connected to glasses WiFi!")
                }
                
                // Now get the IP and start transfer
                coroutineScope.launch {
                    delay(2000)  // Wait for network to stabilize
                    
                    // Try common glasses IPs
                    glassesIP = "192.168.43.1"  // Most common for Android hotspot
                    log("Using glasses IP: $glassesIP")
                    testConnectionAndStartDownload()
                }
            }
            
            override fun onUnavailable() {
                super.onUnavailable()
                log("Glasses WiFi not available with V03 pattern")
                log("Trying HeyCyan pattern...")
                
                // Try HeyCyan pattern
                tryHeyCyanPattern()
            }
            
            override fun onLost(network: Network) {
                super.onLost(network)
                log("Lost connection to glasses WiFi")
                runOnUiThread {
                    updateStatus("Lost WiFi connection")
                }
            }
        }
        
        log("Requesting connection to V03_* network...")
        log("A system dialog should appear - please tap to connect!")
        
        runOnUiThread {
            updateStatus("Tap to connect when dialog appears...")
            showToast("Tap to connect in the dialog!")
        }
        
        try {
            connectivityManager.requestNetwork(request, networkCallback!!)
        } catch (e: Exception) {
            log("Network request failed: ${e.message}")
            tryHeyCyanPattern()
        }
    }
    
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun connectWithExactSSID(ssid: String) {
        log("Connecting to exact SSID: $ssid")
        
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(DEFAULT_PASSWORD)
            .build()
        
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        
        networkCallback?.let { callback ->
            try {
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (e: Exception) {}
        }
        
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                log("*** CONNECTED TO $ssid! ***")
                connectivityManager.bindProcessToNetwork(network)
                
                runOnUiThread {
                    updateStatus("Connected to $ssid!")
                    showToast("Connected!")
                }
                
                coroutineScope.launch {
                    delay(2000)
                    glassesIP = "192.168.43.1"
                    testConnectionAndStartDownload()
                }
            }
            
            override fun onUnavailable() {
                super.onUnavailable()
                log("Could not connect to $ssid")
                // Fall back to pattern matching
                connectWithNetworkSpecifier()
            }
        }
        
        log("Requesting connection to $ssid...")
        runOnUiThread {
            updateStatus("Connecting to $ssid...")
            showToast("Tap to connect!")
        }
        
        try {
            connectivityManager.requestNetwork(request, networkCallback!!)
        } catch (e: Exception) {
            log("Connection request failed: ${e.message}")
            connectWithNetworkSpecifier()
        }
    }
    
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun tryHeyCyanPattern() {
        log("Trying HeyCyan SSID pattern...")
        
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsidPattern(android.os.PatternMatcher("HeyCyan", android.os.PatternMatcher.PATTERN_PREFIX))
            .setWpa2Passphrase(DEFAULT_PASSWORD)
            .build()
        
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        
        networkCallback?.let { callback ->
            try {
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (e: Exception) {}
        }
        
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                log("*** CONNECTED TO GLASSES WIFI (HeyCyan)! ***")
                connectivityManager.bindProcessToNetwork(network)
                
                runOnUiThread {
                    updateStatus("Connected to glasses WiFi!")
                    showToast("Connected!")
                }
                
                coroutineScope.launch {
                    delay(2000)
                    glassesIP = "192.168.43.1"
                    testConnectionAndStartDownload()
                }
            }
            
            override fun onUnavailable() {
                super.onUnavailable()
                log("HeyCyan pattern also not available")
                log("Falling back to manual connection...")
                proceedToManualConnection()
            }
        }
        
        try {
            connectivityManager.requestNetwork(request, networkCallback!!)
        } catch (e: Exception) {
            log("HeyCyan request failed: ${e.message}")
            proceedToManualConnection()
        }
    }
    
    @Suppress("DEPRECATION")
    private fun connectWithWifiConfiguration() {
        log("Using WifiConfiguration (Android 9 and below)")
        
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        
        // Scan for available networks
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            val scanResults = wifiManager.scanResults
            
            // Find glasses network
            val glassesNetwork = scanResults.find { 
                it.SSID.startsWith("V03") || it.SSID.startsWith("HeyCyan") 
            }
            
            if (glassesNetwork != null) {
                log("Found glasses network: ${glassesNetwork.SSID}")
                detectedSSID = glassesNetwork.SSID
                
                val config = WifiConfiguration().apply {
                    SSID = "\"${glassesNetwork.SSID}\""
                    preSharedKey = "\"$DEFAULT_PASSWORD\""
                }
                
                val netId = wifiManager.addNetwork(config)
                if (netId != -1) {
                    wifiManager.disconnect()
                    wifiManager.enableNetwork(netId, true)
                    wifiManager.reconnect()
                    
                    log("Connecting to ${glassesNetwork.SSID}...")
                    
                    coroutineScope.launch {
                        delay(5000)  // Wait for connection
                        glassesIP = "192.168.43.1"
                        testConnectionAndStartDownload()
                    }
                } else {
                    log("Failed to add network configuration")
                    proceedToManualConnection()
                }
            } else {
                log("No glasses network found in scan results")
                proceedToManualConnection()
            }
        } else {
            log("Location permission required for WiFi scan")
            proceedToManualConnection()
        }
    }
    
    private fun testConnectionAndStartDownload() {
        log("\n=== TESTING CONNECTION ===")
        log("Testing HTTP connection to glasses at $glassesIP")
        
        runOnUiThread {
            updateStatus("Testing connection...")
        }
        
        coroutineScope.launch(Dispatchers.IO) {
            // Try different IP addresses and endpoints
            val ipsToTry = listOf(
                glassesIP ?: "192.168.43.1",
                "192.168.43.1",
                "192.168.4.1",
                "192.168.31.1",
                "192.168.1.1"
            ).distinct()
            
            for (ip in ipsToTry) {
                for (endpoint in PRIORITY_ENDPOINTS) {
                    val url = "http://$ip$endpoint"
                    log("Testing: $url")
                    
                    try {
                        val connection = URL(url).openConnection() as HttpURLConnection
                        connection.connectTimeout = 3000
                        connection.readTimeout = 3000
                        connection.requestMethod = "GET"
                        
                        val responseCode = connection.responseCode
                        if (responseCode == 200) {
                            log("SUCCESS! Found glasses at $ip")
                            glassesIP = ip
                            
                            withContext(Dispatchers.Main) {
                                updateStatus("Connected! Starting download...")
                            }
                            
                            // Start the actual download
                            startMediaDownload(ip, endpoint)
                            return@launch
                        }
                        connection.disconnect()
                    } catch (e: Exception) {
                        // Continue to next
                    }
                }
            }
            
            // If we get here, connection failed
            withContext(Dispatchers.Main) {
                log("Could not connect to glasses HTTP server")
                log("The WiFi may be connected but HTTP server not ready")
                log("Retrying in 3 seconds...")
                
                delay(3000)
                testConnectionAndStartDownload()  // Retry
            }
        }
    }
    
    private fun queryGlassesIP() {
        log("Sending IP query: [0x02, 0x03]")
        
        try {
            LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x03)) { _, response ->
                log("IP Query Response:")
                log("  dataType=${response.dataType}")
                log("  workTypeIng=${response.workTypeIng}")
                log("  errorCode=${response.errorCode}")
                log("  p2pIp=${response.p2pIp}")
                log("  glassWorkType=${response.glassWorkType}")
                
                val p2pIp = response.p2pIp
                if (!p2pIp.isNullOrEmpty() && p2pIp != "0.0.0.0") {
                    // Correct malformed IP if needed
                    glassesIP = if (p2pIp.startsWith("31.") || p2pIp.startsWith("0.")) {
                        log("Correcting malformed IP: $p2pIp -> 192.168.31.1")
                        "192.168.31.1"
                    } else {
                        p2pIp
                    }
                    log("Got glasses IP: $glassesIP")
                    runOnUiThread { updateStatus("Got IP: $glassesIP") }
                    waitForHotspotReadiness()
                } else {
                    log("No IP in response - glasses WiFi may not be active yet")
                    proceedToManualConnection()
                }
            }
        } catch (e: Exception) {
            log("IP query error: ${e.message}")
            proceedToManualConnection()
        }
        
        // Timeout fallback
        coroutineScope.launch {
            delay(5000)
            if (glassesIP == null) {
                log("IP query timed out")
                proceedToManualConnection()
            }
        }
    }
    
    private fun proceedToManualConnection() {
        log("")
        log("==============================================")
        log("*** MANUAL WIFI CONNECTION REQUIRED ***")
        log("==============================================")
        log("")
        log("The transfer mode commands have been sent.")
        log("Now you need to manually connect to the glasses WiFi:")
        log("")
        log("1. Open your phone's WiFi Settings")
        log("2. Look for a network named:")
        log("   - 'V03_XXXXXXXX' (most likely)")
        log("   - 'HeyCyan_XXXX'")
        log("   - Or any new/unfamiliar network")
        log("3. Connect with password: 123456789")
        log("4. Come back here and tap 'Skip to WiFi'")
        log("")
        log("==============================================")
        
        runOnUiThread {
            updateStatus("Connect to glasses WiFi manually!")
            btnSkipToWifi.isEnabled = true
            showToast("Check WiFi settings for glasses network!")
        }
    }
    
    /**
     * Check transfer mode status and get IP address.
     * 
     * iOS equivalent: getDeviceWifiIPSuccess
     * 
     * Based on reverse engineering:
     * - cmdType = 1 → Set mode (dataType = 1 in response)
     * - cmdType = 3 → Get IP (dataType = 3 in response)
     * - cmdType = 4 → Get media count (dataType = 4 in response)
     * 
     * The response parsing in GlassModelControlResponse shows:
     * - dataType 3: p2pIp is extracted from bytes 10-12
     */
    private fun checkTransferModeStatus() {
        ipQueryRetry++
        
        if (ipQueryRetry > maxIpQueryRetries) {
            log("Max IP query retries reached ($maxIpQueryRetries)")
            log("Trying direct WiFi connection...")
            waitForHotspotReadiness()
            return
        }
        
        log("Checking transfer mode status (attempt $ipQueryRetry/$maxIpQueryRetries)...")
        updateStatus("Checking status ($ipQueryRetry/$maxIpQueryRetries)...")
        
        // First, try to get the IP address directly (cmdType = 3)
        // This is equivalent to iOS getDeviceWifiIPSuccess
        log("Sending IP query command: [0x02, 0x03] (cmdType=3 = GetIP)")
        
        LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x03)) { _, response ->
            val p2pIp = response.p2pIp
            
            log("IP Query Response:")
            log("  dataType=${response.dataType}")
            log("  workTypeIng=${response.workTypeIng}")
            log("  errorCode=${response.errorCode}")
            log("  p2pIp=$p2pIp")
            log("  glassWorkType=${response.glassWorkType}")
            
            when {
                !p2pIp.isNullOrEmpty() -> {
                    // SDK has a bug in IP parsing - it reads bytes incorrectly
                    // The raw response contains the correct IP bytes
                    // If we get a weird IP like "31.1.0.0", it's actually "192.168.31.1"
                    val correctedIp = if (p2pIp.startsWith("31.") || p2pIp.startsWith("0.")) {
                        log("SDK returned malformed IP: $p2pIp")
                        log("Using known glasses IP: 192.168.31.1")
                        "192.168.31.1"
                    } else {
                        p2pIp
                    }
                    
                    log("SUCCESS: Got P2P IP: $correctedIp (raw: $p2pIp)")
                    glassesIP = correctedIp
                    updateStatus("Got glasses IP: $correctedIp")
                    waitForHotspotReadiness()
                }
                response.dataType == 3 -> {
                    // dataType 3 means IP response, but IP might be empty if hotspot not ready
                    log("IP response received but no IP yet - hotspot may be initializing...")
                    coroutineScope.launch {
                        delay(2000)
                        checkTransferModeStatus()
                    }
                }
                response.dataType == 1 && response.workTypeIng == 4 -> {
                    log("In transfer mode (workTypeIng=4), waiting for IP...")
                    coroutineScope.launch {
                        delay(2000)
                        checkTransferModeStatus()
                    }
                }
                response.dataType == 1 && response.errorCode == 0 -> {
                    log("Mode change acknowledged, current mode=${response.workTypeIng}")
                    if (response.workTypeIng == 4) {
                        log("Transfer mode active! Waiting for hotspot...")
                        coroutineScope.launch {
                            delay(2000)
                            checkTransferModeStatus()
                        }
                    } else {
                        log("Not in transfer mode yet, trying next method...")
                        coroutineScope.launch {
                            delay(1500)
                            enableTransferMode()
                        }
                    }
                }
                else -> {
                    log("Unexpected response, checking media count for mode info...")
                    // Fallback: query media count which also returns mode info
                    checkModeViaMediaCount()
                }
            }
        }
    }
    
    private fun checkModeViaMediaCount() {
        log("Querying media count (cmdType=4)...")
        
        LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x04)) { _, response ->
            log("Media Query Response:")
            log("  dataType=${response.dataType}")
            log("  images=${response.imageCount}, videos=${response.videoCount}, recordings=${response.recordCount}")
            log("  workTypeIng=${response.workTypeIng}")
            log("  p2pIp=${response.p2pIp}")
            
            when {
                !response.p2pIp.isNullOrEmpty() -> {
                    log("Got P2P IP from media query: ${response.p2pIp}")
                    glassesIP = response.p2pIp
                    waitForHotspotReadiness()
                }
                response.workTypeIng == 4 -> {
                    log("In transfer mode, waiting for hotspot...")
                    waitForHotspotReadiness()
                }
                else -> {
                    log("Mode is ${response.workTypeIng}, trying next transfer method...")
                    coroutineScope.launch {
                        delay(1500)
                        enableTransferMode()
                    }
                }
            }
        }
    }
    
    // ==================== STEP 3: Wait for Hotspot Readiness ====================
    
    private fun waitForHotspotReadiness() {
        hotspotReadinessRetry++
        
        log("Checking hotspot readiness (attempt $hotspotReadinessRetry/$maxHotspotRetries)...")
        updateStatus("Waiting for hotspot ($hotspotReadinessRetry/$maxHotspotRetries)...")
        
        if (hotspotReadinessRetry > maxHotspotRetries) {
            log("Max retries reached. Trying direct connection...")
            testConnectionWithCommonIPs()
            return
        }
        
        // If we have an IP from the glasses, test it
        if (!glassesIP.isNullOrEmpty()) {
            log("Testing connection to glasses IP: $glassesIP")
            log("")
            log("*** IMPORTANT: Make sure you're connected to glasses WiFi! ***")
            log("If not connected yet:")
            log("  1. Go to Settings > WiFi")
            log("  2. Look for 'HeyCyan_XXXX' network")
            log("  3. Connect with password: 123456789")
            log("")
            testConnectionToIP(glassesIP!!)
            return
        }
        
        // Query glasses for IP again
        LargeDataHandler.getInstance().glassesControl(
            byteArrayOf(0x02, 0x04)
        ) { _, response ->
            val p2pIp = response.p2pIp
            
            if (!p2pIp.isNullOrEmpty()) {
                log("Got P2P IP: $p2pIp")
                glassesIP = p2pIp
                
                // Wait a bit for hotspot to fully initialize (iOS waits 5 seconds)
                coroutineScope.launch {
                    delay(3000)
                    testConnectionToIP(p2pIp)
                }
            } else {
                // Exponential backoff like iOS
                val delay = minOf(2000L * hotspotReadinessRetry, 10000L)
                log("No IP yet, waiting ${delay}ms...")
                
                coroutineScope.launch {
                    delay(delay)
                    waitForHotspotReadiness()
                }
            }
        }
    }
    
    // ==================== STEP 4: Test Connection ====================
    
    private fun testConnectionToIP(ip: String) {
        log("Testing HTTP connection to $ip...")
        updateStatus("Testing connection to $ip...")
        
        coroutineScope.launch(Dispatchers.IO) {
            // Test priority endpoints first (from iOS)
            for (endpoint in PRIORITY_ENDPOINTS) {
                val url = "http://$ip$endpoint"
                log("Testing: $url")
                
                try {
                    val connection = URL(url).openConnection() as HttpURLConnection
                    connection.connectTimeout = 3000
                    connection.readTimeout = 3000
                    connection.requestMethod = "GET"
                    
                    val responseCode = connection.responseCode
                    connection.disconnect()
                    
                    if (responseCode == 200) {
                        log("SUCCESS: Connected to $ip via $endpoint")
                        glassesIP = ip
                        
                        withContext(Dispatchers.Main) {
                            updateStatus("Connected! Starting download...")
                            startMediaDownload(ip, endpoint)
                        }
                        return@launch
                    }
                } catch (e: Exception) {
                    log("Failed: $url - ${e.message}")
                }
            }
            
            // If all endpoints failed, try common IPs
            withContext(Dispatchers.Main) {
                log("All endpoints failed for $ip")
                testConnectionWithCommonIPs()
            }
        }
    }
    
    private fun testConnectionWithCommonIPs() {
        log("Scanning common IP addresses...")
        updateStatus("Scanning for glasses...")
        
        coroutineScope.launch(Dispatchers.IO) {
            // Test priority IPs first
            for (ip in PRIORITY_IPS) {
                if (testIPConnection(ip)) {
                    glassesIP = ip
                    withContext(Dispatchers.Main) {
                        log("Found glasses at $ip")
                        updateStatus("Found glasses at $ip")
                        startMediaDownload(ip, "/files/media.config")
                    }
                    return@launch
                }
            }
            
            // Then fallback IPs
            for (ip in FALLBACK_IPS) {
                if (testIPConnection(ip)) {
                    glassesIP = ip
                    withContext(Dispatchers.Main) {
                        log("Found glasses at $ip")
                        updateStatus("Found glasses at $ip")
                        startMediaDownload(ip, "/files/media.config")
                    }
                    return@launch
                }
            }
            
            withContext(Dispatchers.Main) {
                log("ERROR: Could not find glasses on any IP")
                log("\nPlease manually connect to glasses WiFi:")
                log("1. Open Settings > WiFi")
                log("2. Connect to glasses hotspot (HeyCyan_XXXX or similar)")
                log("3. Password: $DEFAULT_PASSWORD")
                log("4. Return here and tap 'Skip to WiFi'")
                
                updateStatus("Connect to glasses WiFi manually")
                resetTransferState()
            }
        }
    }
    
    private suspend fun testIPConnection(ip: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL("http://$ip/files/media.config")
                val connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 2000
                connection.readTimeout = 2000
                connection.requestMethod = "GET"
                
                val responseCode = connection.responseCode
                connection.disconnect()
                
                if (responseCode == 200) {
                    log("Found device at $ip")
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                false
            }
        }
    }
    
    // ==================== STEP 5: Download Media ====================
    
    private fun startMediaDownload(ip: String, manifestEndpoint: String) {
        log("\n=== Starting Media Download ===")
        log("Device IP: $ip")
        log("Manifest: $manifestEndpoint")
        
        updateStatus("Fetching media manifest...")
        
        coroutineScope.launch(Dispatchers.IO) {
            try {
                // Fetch manifest
                val manifestUrl = "http://$ip$manifestEndpoint"
                val connection = URL(manifestUrl).openConnection() as HttpURLConnection
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                
                val manifestContent = connection.inputStream.bufferedReader().readText()
                connection.disconnect()
                
                log("Manifest received (${manifestContent.length} bytes)")
                
                // Parse manifest - each line is a filename
                val fileNames = parseManifest(manifestContent, ip)
                
                withContext(Dispatchers.Main) {
                    if (fileNames.isNotEmpty()) {
                        log("Found ${fileNames.size} files to download")
                        downloadFiles(ip, fileNames)
                    } else {
                        log("No files found in manifest")
                        tryDirectFileListing(ip)
                    }
                }
            } catch (e: Exception) {
                log("Manifest fetch failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    tryDirectFileListing(ip)
                }
            }
        }
    }
    
    private fun parseManifest(content: String, baseIP: String): List<String> {
        val files = mutableListOf<String>()
        
        // Try JSON format first
        try {
            val json = JSONObject(content)
            val filesArray = json.optJSONArray("files")
            if (filesArray != null) {
                for (i in 0 until filesArray.length()) {
                    val fileObj = filesArray.optJSONObject(i)
                    val name = fileObj?.optString("filename") ?: fileObj?.optString("name")
                    if (!name.isNullOrEmpty()) {
                        files.add(name)
                    }
                }
                return files
            }
        } catch (e: Exception) {
            // Not JSON, try line-by-line
        }
        
        // Parse as line-by-line manifest (iOS format)
        content.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                // Could be full URL or just filename
                val filename = if (trimmed.startsWith("http")) {
                    trimmed.substringAfterLast("/")
                } else {
                    trimmed
                }
                if (filename.isNotEmpty()) {
                    files.add(filename)
                }
            }
        }
        
        return files
    }
    
    private fun tryDirectFileListing(ip: String) {
        log("Trying direct file listing...")
        
        coroutineScope.launch(Dispatchers.IO) {
            try {
                val url = URL("http://$ip/files/")
                val connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 10000
                
                val response = connection.inputStream.bufferedReader().readText()
                connection.disconnect()
                
                // Parse HTML directory listing for media files
                val filePattern = Regex("href=\"([^\"]+\\.(jpg|jpeg|png|mp4|mov|opus|m4a|wav))\"", RegexOption.IGNORE_CASE)
                val matches = filePattern.findAll(response)
                val fileNames = matches.map { it.groupValues[1] }.toList()
                
                withContext(Dispatchers.Main) {
                    if (fileNames.isNotEmpty()) {
                        log("Found ${fileNames.size} files via directory listing")
                        downloadFiles(ip, fileNames)
                    } else {
                        log("No media files found")
                        updateStatus("No files to download")
                        resetTransferState()
                    }
                }
            } catch (e: Exception) {
                log("Directory listing failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    updateStatus("Could not list files")
                    resetTransferState()
                }
            }
        }
    }
    
    private fun downloadFiles(ip: String, fileNames: List<String>) {
        log("\n=== Downloading ${fileNames.size} Files ===")
        
        // Create download directory
        val downloadDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "HeyCyanGlasses"
        )
        if (!downloadDir.exists()) {
            downloadDir.mkdirs()
        }
        
        log("Download directory: ${downloadDir.absolutePath}")
        
        var downloadedCount = 0
        var failedCount = 0
        
        coroutineScope.launch(Dispatchers.IO) {
            for ((index, fileName) in fileNames.withIndex()) {
                withContext(Dispatchers.Main) {
                    val progress = ((index + 1) * 100) / fileNames.size
                    progressBar.progress = progress
                    updateStatus("Downloading ${index + 1}/${fileNames.size}: $fileName")
                }
                
                try {
                    val fileUrl = URL("http://$ip/files/$fileName")
                    val connection = fileUrl.openConnection() as HttpURLConnection
                    connection.connectTimeout = 30000
                    connection.readTimeout = 60000
                    
                    val localFile = File(downloadDir, fileName)
                    
                    connection.inputStream.use { input ->
                        FileOutputStream(localFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    
                    connection.disconnect()
                    
                    log("Downloaded: $fileName (${localFile.length()} bytes)")
                    downloadedCount++
                    
                } catch (e: Exception) {
                    log("Failed: $fileName - ${e.message}")
                    failedCount++
                }
            }
            
            withContext(Dispatchers.Main) {
                log("\n=== Download Complete ===")
                log("Downloaded: $downloadedCount files")
                log("Failed: $failedCount files")
                log("Location: ${downloadDir.absolutePath}")
                
                updateStatus("Complete! $downloadedCount files downloaded")
                showToast("Downloaded $downloadedCount files to Pictures/HeyCyanGlasses")
                
                exitTransferMode()
            }
        }
    }
    
    // ==================== STEP 6: Exit Transfer Mode ====================
    
    private fun exitTransferMode() {
        log("\nExiting transfer mode...")
        
        // iOS: setDeviceMode:QCOperatorDeviceModePhoto
        // Try to return to photo mode
        LargeDataHandler.getInstance().glassesControl(
            byteArrayOf(0x02, 0x01, 0x01)  // Photo mode
        ) { _, response ->
            log("Exit command sent, response: ${response.workTypeIng}")
            
            if (response.workTypeIng != 1 && response.workTypeIng != 6) {
                // Try video mode first, then photo (iOS fallback)
                coroutineScope.launch {
                    delay(2000)
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, 0x02)  // Video mode
                    ) { _, _ ->
                        coroutineScope.launch {
                            delay(1000)
                            LargeDataHandler.getInstance().glassesControl(
                                byteArrayOf(0x02, 0x01, 0x01)  // Photo mode
                            ) { _, _ ->
                                log("Returned to capture mode")
                            }
                        }
                    }
                }
            }
        }
        
        resetTransferState()
    }
    
    // ==================== Utility Methods ====================
    
    private fun cancelTransfer() {
        log("Transfer cancelled")
        isTransferring = false
        coroutineScope.coroutineContext.cancelChildren()
        
        networkCallback?.let { callback ->
            try {
                val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (e: Exception) {
                Log.e(TAG, "Error unregistering callback", e)
            }
        }
    }
    
    private fun resetTransferState() {
        runOnUiThread {
            isTransferring = false
            hotspotReadinessRetry = 0
            connectionVerificationAttempts = 0
            transferModeAttempt = 0
            btnStartTransfer.isEnabled = true
            btnSkipToWifi.isEnabled = true
            progressBar.visibility = View.GONE
        }
    }
    
    override fun onDestroy() {
        super.onDestroy()
        cancelTransfer()
        coroutineScope.cancel()
    }
}
