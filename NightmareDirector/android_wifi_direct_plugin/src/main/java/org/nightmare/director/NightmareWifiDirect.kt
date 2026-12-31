package org.nightmare.director

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.WpsInfo
import android.os.Handler
import android.os.Looper
import org.godotengine.godot.Godot
import org.godotengine.godot.plugin.GodotPlugin
import org.godotengine.godot.plugin.UsedByGodot
import org.godotengine.godot.plugin.SignalInfo

/** Wi-Fi Direct group-owner lifecycle for the Director Android app.
 * Socket protocol remains in Godot, bound to the returned group-owner address.
 */
class NightmareWifiDirect(godot: Godot) : GodotPlugin(godot) {
    private val context: Context get() = activity ?: error("Godot Android activity unavailable")
    private val manager by lazy { context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager }
    private val channel by lazy { manager.initialize(context, context.mainLooper, null) }
    private var registered = false
    // File selection is an independent native Android component. Do not
    // change any Wi-Fi Direct state when a Gallery/Files dialog is opened.
    private val nativePickerDelegate = lazy {
        DirectorNativeFilePicker(
            activity = { activity },
            selected = { path -> emitSignal("android_file_selected", path) },
            selectedPhotos = { paths -> emitSignal("android_character_photos_selected", org.json.JSONArray(paths).toString()) },
            cancelled = { emitSignal("android_file_cancelled") },
            saved = { emitSignal("android_file_saved") },
            onError = { message, terminal -> emitSignal("android_file_error", message, terminal) },
        )
    }
    private val nativePicker by nativePickerDelegate
    private val bluetoothDelegate = lazy {
        DirectorBluetoothTabletRelay(
            activity = { activity },
            ready = { emitSignal("bluetooth_ready") },
            status = { message -> emitSignal("bluetooth_status", message) },
            error = { message -> emitSignal("bluetooth_error", message) },
        )
    }
    private val bluetooth by bluetoothDelegate
    private val photoDelegate = lazy {
        DirectorPhotoInference(
            context = { activity },
            progress = { id, message -> emitSignal("photo_analysis_progress", id, message) },
            completion = { id, result -> emitSignal("photo_analysis_complete", id, result) },
        )
    }
    @UsedByGodot
    fun analyse_director_photo(id: String, role: String, path: String) =
        photoDelegate.value.start(id, role, path)

    @UsedByGodot
    fun analyse_director_character_views(id: String, views: String) = photoDelegate.value.startViews(id, views)

    @UsedByGodot fun start_bluetooth_listener(token: String) { bluetooth.listen(token) }
    @UsedByGodot fun start_bluetooth_bridge(token: String) { bluetooth.start(token) }
    @UsedByGodot fun stop_bluetooth_bridge() { if (bluetoothDelegate.isInitialized()) bluetooth.stop() }

    override fun onMainRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onMainRequestPermissionsResult(requestCode, permissions, grantResults)
        if (bluetoothDelegate.isInitialized()) bluetooth.permissionResult(requestCode)
    }

    @UsedByGodot
    fun pick_android_file(role: String) = nativePicker.pick(role)

    @UsedByGodot
    fun save_android_file(path: String, filename: String) = nativePicker.save(path, filename)

    override fun onMainActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onMainActivityResult(requestCode, resultCode, data)
        if (nativePickerDelegate.isInitialized()) nativePicker.activityResult(requestCode, resultCode, data)
    }

    private var discoveryActive = false
    private var wantsGroup = false
    private var creatingGroup = false
    private var removingGroup = false
    private var removePending = false
    private var groupGeneration = 0L
    private var retryAttempt = 0
    private val handler = Handler(Looper.getMainLooper())
    private val retryRunnable = Runnable { if (wantsGroup) ensureGroup() }
    private var permissionPolls = 0
    private val permissionPoll = object : Runnable {
        override fun run() {
            val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
            if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                permissionPolls = 0
                emitSignal("permissions_ready")
            } else if (++permissionPolls < 20) {
                handler.postDelayed(this, 500L)
            } else {
                permissionPolls = 0
                emitSignal("operation_error", "Wi-Fi Direct permission not granted")
            }
        }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refreshGroup()
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> refreshPeers()
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    if (intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        emitSignal("group_lost")
                        handler.removeCallbacks(retryRunnable)
                    } else if (wantsGroup) scheduleRetry()
                }
            }
        }
    }
    override fun getPluginName() = "NightmareWifiDirect"
    override fun getPluginSignals() = setOf(
        SignalInfo("photo_analysis_progress", String::class.java, String::class.java),
        SignalInfo("photo_analysis_complete", String::class.java, String::class.java),
        SignalInfo("bluetooth_ready"),
        SignalInfo("bluetooth_status", String::class.java),
        SignalInfo("bluetooth_error", String::class.java),
        SignalInfo("android_file_selected", String::class.java),
        SignalInfo("android_character_photos_selected", String::class.java),
        SignalInfo("android_file_cancelled"),
        SignalInfo("android_file_saved"),
        SignalInfo("android_file_error", String::class.java, Boolean::class.javaObjectType),
        SignalInfo("group_ready", String::class.java, Boolean::class.javaObjectType),
        SignalInfo("group_lost"),
        SignalInfo("permissions_ready"),
        SignalInfo("peers_found", String::class.java),
        SignalInfo("operation_error", String::class.java)
    )
    override fun onMainCreate(activity: android.app.Activity?): android.view.View? {
        super.onMainCreate(activity)
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        if (!registered) {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            registered = true
        }
        // Do not access Wi-Fi P2P or emit Godot signals while Android is creating the activity.
        // The scene requests group operations explicitly after startup.
        return null
    }
    override fun onMainDestroy() {
        if (nativePickerDelegate.isInitialized()) nativePicker.destroy()
        if (bluetoothDelegate.isInitialized()) bluetooth.destroy()
        if (photoDelegate.isInitialized()) photoDelegate.value.close()
        handler.removeCallbacks(retryRunnable)
        handler.removeCallbacks(permissionPoll)
        if (registered) { context.unregisterReceiver(receiver); registered = false }
        super.onMainDestroy()
    }
    private fun permitted(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            emitSignal("operation_error", "Grant Android Nearby devices / Location permission before pairing")
            return false
        }
        return true
    }
    @UsedByGodot
    fun request_permissions() {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            emitSignal("permissions_ready")
            return
        }
        val host = activity
        if (host == null) {
            emitSignal("operation_error", "Android activity unavailable for permission request")
            return
        }
        permissionPolls = 0
        handler.removeCallbacks(permissionPoll)
        host.requestPermissions(arrayOf(permission), 47651)
        handler.postDelayed(permissionPoll, 500L)
    }
    override fun onMainResume() {
        super.onMainResume()
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        // Resume may precede GDScript signal connection; defer all Wi-Fi work
        // until the Director scene explicitly requests pairing or a group.
        if (wantsGroup && context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) refreshGroup()
    }
    @UsedByGodot
    fun discover_peers() {
        if (!permitted()) return
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { discoveryActive = true; refreshPeers() }
            override fun onFailure(reason: Int) { emitSignal("operation_error", "discoverPeers failed: $reason") }
        })
    }
    private fun refreshPeers() {
        if (!permitted()) return
        manager.requestPeers(channel) { peers ->
            val json = org.json.JSONArray()
            for (device in peers.deviceList) {
                json.put(org.json.JSONObject().put("name", device.deviceName).put("address", device.deviceAddress))
            }
            emitSignal("peers_found", json.toString())
        }
    }
    @UsedByGodot
    fun connect_peer(deviceAddress: String) {
        if (!permitted() || !Regex("^[0-9A-Fa-f:]{17}$").matches(deviceAddress)) {
            emitSignal("operation_error", "Invalid Wi-Fi Direct peer address or missing permission")
            return
        }
        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = WpsInfo.PBC
        }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { refreshGroup() }
            override fun onFailure(reason: Int) { emitSignal("operation_error", "connect failed: $reason") }
        })
    }
    @UsedByGodot
    fun create_group() {
        handler.post {
            wantsGroup = true
            retryAttempt = 0
            ensureGroup()
        }
    }
    @UsedByGodot
    fun stop_group_recovery() = disconnect_group()

    /** Revoke callbacks before actually removing the Android group. A create
     * operation in progress must finish and be removed before reconnecting. */
    @UsedByGodot
    fun disconnect_group() {
        handler.post {
            wantsGroup = false
            groupGeneration++
            handler.removeCallbacks(retryRunnable)
            removePending = true
            if (!creatingGroup) removeCurrentGroup()
        }
    }

    private fun removeCurrentGroup() {
        if (removingGroup || creatingGroup || !removePending) return
        removingGroup = true
        fun finish(reason: Int? = null) {
            removingGroup = false
            removePending = false
            if (reason != null) emitSignal("operation_error", "Wi-Fi Direct group removal failed: $reason")
            if (wantsGroup) ensureGroup()
        }
        try {
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = finish()
                override fun onFailure(reason: Int) = finish(reason)
            })
        } catch (e: SecurityException) {
            removingGroup = false
            removePending = false
            emitSignal("operation_error", "Wi-Fi Direct permission denied during disconnect")
        }
    }
    @UsedByGodot
    fun refresh_group() = refreshGroup()
    private fun scheduleRetry() {
        if (!wantsGroup || !permitted()) return
        handler.removeCallbacks(retryRunnable)
        val delay = (2000L shl retryAttempt.coerceAtMost(4)).coerceAtMost(30000L)
        retryAttempt = (retryAttempt + 1).coerceAtMost(4)
        handler.postDelayed(retryRunnable, delay)
    }
    private fun ensureGroup() {
        if (!wantsGroup || creatingGroup || removingGroup || removePending || !permitted()) return
        val generation = groupGeneration
        creatingGroup = true
        fun complete() {
            creatingGroup = false
            if (removePending) removeCurrentGroup()
        }
        try {
            manager.requestGroupInfo(channel) { group ->
                if (generation != groupGeneration || !wantsGroup) {
                    complete()
                } else if (group != null && group.isGroupOwner) {
                    complete()
                    retryAttempt = 0
                    refreshGroup()
                } else {
                    manager.createGroup(channel, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            complete()
                            if (generation == groupGeneration && wantsGroup) {
                                retryAttempt = 0
                                refreshGroup()
                            }
                        }
                        override fun onFailure(reason: Int) {
                            complete()
                            if (generation == groupGeneration && wantsGroup) {
                                emitSignal("operation_error", "createGroup failed: $reason; will retry")
                                scheduleRetry()
                            }
                        }
                    })
                }
            }
        } catch (e: SecurityException) {
            complete()
            emitSignal("operation_error", "Permission denied: ${e.message}")
        }
    }
    private fun refreshGroup() {
        if (!wantsGroup || removingGroup || removePending || !permitted()) return
        val generation = groupGeneration
        try {
            manager.requestConnectionInfo(channel) { info ->
                if (generation != groupGeneration || !wantsGroup || removingGroup || removePending) return@requestConnectionInfo
                val address = info.groupOwnerAddress?.hostAddress ?: ""
                if (info.groupFormed && info.isGroupOwner && address.isNotEmpty()) {
                    val assigned = runCatching { java.net.NetworkInterface.getByInetAddress(info.groupOwnerAddress) != null }.getOrDefault(false)
                    if (assigned) emitSignal("group_ready", address, true)
                    else handler.postDelayed({ if (generation == groupGeneration && wantsGroup) refreshGroup() }, 250L)
                }
                else {
                    emitSignal("group_lost")
                    if (wantsGroup) scheduleRetry()
                }
            }
        } catch (e: SecurityException) { emitSignal("operation_error", "Permission denied: ${e.message}") }
    }
}
