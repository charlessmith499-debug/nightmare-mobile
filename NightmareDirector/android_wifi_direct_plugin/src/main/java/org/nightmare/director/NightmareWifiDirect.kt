package org.nightmare.director

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.Activity
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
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
    private val pickRequest = 47921
    private val saveRequest = 47922
    private var pendingExport: String? = null
    private var pendingRole: String? = null
    @UsedByGodot
    fun pick_android_file(role: String) {
        if (pendingRole != null || pendingExport != null) {
            emitSignal("android_file_cancelled")
            emitSignal("operation_error", "Finish or cancel the active Android file picker first")
            return
        }
        pendingRole = role
        val mime = when (role) {
            "soundtrack" -> "audio/*"
            "object" -> "*/*"
            "result" -> "application/json"
            "project" -> "*/*"
            else -> "image/*"
        }
        // Android system Photo Picker for character and background images.
        // Keep the document picker for GLB objects and audio files.
        val intent = if (role == "character" || role == "background") {
            if (Build.VERSION.SDK_INT >= 33) {
                Intent(MediaStore.ACTION_PICK_IMAGES).apply { type = "image/*" }
            } else {
                Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
            }
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mime
                if (role == "project") putExtra(Intent.EXTRA_MIME_TYPES,
                    arrayOf("application/json", "application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }
        }
        try {
            val host = activity ?: error("Android file picker unavailable")
            host.startActivityForResult(intent, pickRequest)
        } catch (failure: Exception) {
            pendingRole = null
            emitSignal("android_file_cancelled")
            emitSignal("operation_error", failure.message ?: "Cannot launch Android file picker")
        }
    }
    @UsedByGodot
    fun save_android_file(path: String, filename: String) {
        if (pendingRole != null || pendingExport != null) {
            emitSignal("operation_error", "Finish or cancel the active Android file picker first")
            return
        }
        val source = File(path)
        if (!source.isFile) {
            emitSignal("operation_error", "Export file missing")
            return
        }
        pendingExport = source.absolutePath
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (filename.endsWith(".json", ignoreCase = true)) "application/json" else "application/zip"
            putExtra(Intent.EXTRA_TITLE, filename)
        }
        try {
            val host = activity ?: error("Android save picker unavailable")
            host.startActivityForResult(intent, saveRequest)
        } catch (failure: Exception) {
            pendingExport = null
            emitSignal("operation_error", failure.message ?: "Cannot launch Android save picker")
        }
    }
    override fun onMainActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onMainActivityResult(requestCode, resultCode, data)
        if (requestCode != pickRequest && requestCode != saveRequest) return
        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            if (requestCode == saveRequest) pendingExport = null
            if (requestCode == pickRequest) pendingRole = null
            emitSignal("android_file_cancelled")
            return
        }
        val uri: Uri = data.data ?: return
        try {
            if (requestCode == pickRequest) {
                val name = context.contentResolver.getType(uri) ?: ""
                var displayName = ""
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) displayName = cursor.getString(0) ?: ""
                }
                val originalExt = displayName.substringAfterLast('.', "").lowercase()
                val ext = when {
                    originalExt in setOf("png", "webp", "jpg", "jpeg", "glb", "mp3", "wav", "json", "zip") -> ".$originalExt"
                    name.contains("png") -> ".png"
                    name.contains("webp") -> ".webp"
                    name.contains("jpeg") -> ".jpg"
                    name.contains("mpeg") -> ".mp3"
                    name.contains("wav") -> ".wav"
                    name.contains("gltf-binary") -> ".glb"
                    name.contains("zip") -> ".zip"
                    name.contains("json") -> ".json"
                    else -> ".bin"
                }
                val role = pendingRole ?: error("File picker request expired")
                val allowed = when (role) {
                    "object" -> setOf(".glb")
                    "result" -> setOf(".json")
                    "project" -> setOf(".json", ".zip")
                    "soundtrack" -> setOf(".mp3", ".wav")
                    else -> setOf(".png", ".jpg", ".jpeg", ".webp")
                }
                require(ext in allowed) { "Unsupported $role file type: $ext" }
                val dir = File(context.cacheDir, "director_imports").apply { mkdirs() }
                val dest = File.createTempFile("selected_", ext, dir)
                try {
                    context.contentResolver.openInputStream(uri).use { input ->
                        requireNotNull(input) { "Cannot read selected file" }
                        FileOutputStream(dest).use { output ->
                            val buffer = ByteArray(65536)
                            val maxBytes = when {
                                role == "project" && ext == ".zip" -> 603_979_776L
                                role == "soundtrack" -> 200_000_000L
                                else -> 33_554_432L
                            }
                            var total = 0L
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= maxBytes) { "Selected file is too large" }
                                output.write(buffer, 0, count)
                            }
                            require(total > 0L) { "Selected file is empty" }
                            output.fd.sync()
                        }
                    }
                } catch (failure: Exception) {
                    dest.delete()
                    throw failure
                }
                // Release the completed request before notifying Godot. The
                // editor may immediately launch another native picker from
                // this callback; leaving pendingRole set rejects that action.
                pendingRole = null
                emitSignal("android_file_selected", dest.absolutePath)
            } else {
                val source = pendingExport ?: return
                context.contentResolver.openOutputStream(uri, "w").use { output ->
                    requireNotNull(output) { "Cannot write selected destination" }
                    File(source).inputStream().use { input -> input.copyTo(output) }
                }
                pendingExport = null
                emitSignal("android_file_saved")
            }
        } catch (e: Exception) {
            // Clear Godot's outstanding picker role even on provider/import
            // failures, not just when the user presses Android Back.
            emitSignal("android_file_cancelled")
            emitSignal("operation_error", "Android file operation failed: ${e.message}")
        } finally {
            if (requestCode == saveRequest) pendingExport = null
            if (requestCode == pickRequest) pendingRole = null
        }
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
        SignalInfo("android_file_selected", String::class.java),
        SignalInfo("android_file_cancelled"),
        SignalInfo("android_file_saved"),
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
