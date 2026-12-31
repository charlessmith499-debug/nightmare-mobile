package com.abrah.nightmare.ui

import android.app.Application
import android.net.Uri
import com.abrah.nightmare.DirectorAbi113Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.abrah.nightmare.canvas.DirectorWorkflowTransfer
import org.json.JSONObject
import com.abrah.nightmare.BackendProcess
import com.abrah.nightmare.canvas.DirectorDiscoveredPeer
import com.abrah.nightmare.canvas.DirectorPhoneConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Native H3 sampling settings, not a render request or output interpolation. */
data class DirectorPhoneSettings(val width: Int, val height: Int, val frames: Int, val fps: Double)

/**
 * Explicit opt-in pairing, held by the same process-scoped ViewModelStore as
 * the rest of Nightmare Mobile. Closing the panel or rotating the device does
 * not close the socket. The pairing secret is never saved to disk or logs.
 */
class DirectorBridgeViewModel(application: Application) : AndroidViewModel(application) {
    private val main = Handler(Looper.getMainLooper())
    private var link: DirectorPhoneConnection? = null
    private var generation = 0L
    var state by mutableStateOf("disconnected")
        private set
    var devices by mutableStateOf(emptyList<DirectorDiscoveredPeer>())
        private set
    var message by mutableStateOf("")
        private set
    var settingsMessage by mutableStateOf("")
        private set
    var mediaMessage by mutableStateOf("")
        private set
    var mediaBusy by mutableStateOf(false)
        private set
    private var receivePending = false
    private var mediaEpoch = 0L
    var connectionEpoch by mutableStateOf(0L)
        private set
    val connected: Boolean get() = state == "connected"

    /** The rendering owner may borrow only the currently authenticated session. */
    fun activeRenderConnection(): DirectorPhoneConnection {
        check(connected) { "Director tablet is not authenticated and connected" }
        return requireNotNull(link) { "Director bridge is unavailable" }
    }

    /**
     * A process restart may discard the ViewModel, but never its durable shot
     * lease. Resume only after a fresh authenticated Bluetooth connection:
     * the pairing token itself is deliberately not persisted.
     */
    fun hasInterruptedRender(): Boolean = runCatching {
        com.abrah.nightmare.canvas.DirectorPendingLease(
            java.io.File(getApplication<Application>().noBackupFilesDir, "director-pending-v1.json")
        ).load() != null
    }.getOrDefault(false)

    private fun onMain(ticket: Long, action: () -> Unit) {
        // Always enqueue state changes so a worker's connected event cannot
        // jump ahead of a later group-loss notification on the main thread.
        main.post { if (ticket == generation) action() }
    }

    private fun connection(): DirectorPhoneConnection {
        link?.let { return it }
        val ticket = ++generation
        return DirectorPhoneConnection(
            getApplication<Application>(),
            onState = { next -> onMain(ticket) {
                state = next
                if (next != "connected") settingsMessage = ""
                else {
                    connectionEpoch++
                    message = ""
                }
            } },
            onPeers = { peers -> onMain(ticket) { devices = peers } },
            onFailure = { reason -> onMain(ticket) { message = reason } },
        ).also { link = it }
    }

    /** App startup, not panel opening, arms the low-cost receiver. */
    fun startListening() {
        runCatching { connection().listen() }.onFailure { message = it.message.orEmpty() }
    }

    /** First-launch OS permission only: no duplicate device selection. */
    fun initialBluetoothPermission(): String? {
        val app = getApplication<Application>()
        if (!app.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_BLUETOOTH)) return null
        val needed = permissionToRequest()
        if (needed == null) { startListening(); return null }
        val prefs = app.getSharedPreferences("director_bluetooth_peer", 0)
        if (prefs.getBoolean("permission_requested", false)) return null
        prefs.edit().putBoolean("permission_requested", true).apply()
        return needed
    }

    fun permissionToRequest(): String? = try {
        val active = connection()
        if (active.hasPermission()) null else active.requiredPermission()
    } catch (_: Exception) {
        message = "Bluetooth is unavailable on this phone."
        null
    }

    fun permissionDenied() { message = "Nearby devices permission is required for Bluetooth." }

    fun reportQueueIssue(issue: String) { message = issue }

    var nativeBundleMessage by mutableStateOf("")
        private set
    // An activation may finish after the tablet is already paired. The
    // Compose monitor must re-establish readiness without a reconnect.
    var nativeActivationEpoch by mutableStateOf(0L)
        private set

    suspend fun importPairedNativeBundle(uri: Uri) {
        nativeBundleMessage = "Verifying paired ABI 113 runtime…"
        val result = withContext(Dispatchers.IO) {
                runCatching {
                    DirectorAbi113Bundle.importArtifactZip(getApplication<Application>(), uri)
                    DirectorAbi113Bundle.matchingApkBackend(getApplication<Application>())
                }
            }
        nativeBundleMessage = result.fold(
                onSuccess = { matches -> if (matches)
                    "ABI 113 bundle verified and staged. Matching APK backend present; activation requires stopped backend."
                else "ABI 113 bundle verified and staged. This phone APK does not contain the matching native backend; activation blocked." },
                onFailure = { "ABI 113 import rejected: ${it.message.orEmpty().take(160)}" },
        )
    }

    /**
     * User-initiated native activation. Never replace mapped libraries while
     * the phone backend is alive; the next normal model launch loads the
     * verified runtime. Import alone does not activate a candidate.
     */
    suspend fun activatePairedNativeBundle() {
        if (BackendProcess.isRunning) {
            nativeBundleMessage = "Stop the active phone generation/backend before activating ABI 113."
            return
        }
        nativeBundleMessage = "Activating verified ABI 113 engine…"
        val result = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    check(!BackendProcess.isRunning) { "Backend started while activation was pending" }
                    check(DirectorAbi113Bundle.matchingApkBackend(app)) {
                        "Matching ABI 113 backend is not installed in this APK"
                    }
                    check(DirectorAbi113Bundle.activateEngine(app, backendStopped = !BackendProcess.isRunning)) {
                        "ABI 113 activation was refused"
                    }
                    check(DirectorAbi113Bundle.activeRuntimeVerified(app)) {
                        "Activated native libraries did not match the paired manifest"
                    }
                }
            }
        nativeBundleMessage = result.fold(
                onSuccess = { "ABI 113 engine installed and verified. Restart the H3 backend to load it; live Director capabilities must still pass." },
                onFailure = { "ABI 113 activation blocked: ${it.message.orEmpty().take(160)}" },
        )
        nativeActivationEpoch++
    }

    fun discover() {
        try {
            val active = connection()
            if (!active.hasPermission()) { permissionDenied(); return }
            message = "Checking paired Bluetooth devices…"
            active.discoverPeers()
        } catch (_: Exception) { message = "Turn Bluetooth on and pair both devices in Android Settings." }
    }

    fun connect(address: String) {
        try {
            val active = connection()
            if (!active.hasPermission()) { permissionDenied(); return }
            mediaEpoch++
            receivePending = false
            mediaMessage = ""
            mediaBusy = false
            active.connect(address.trim())
            message = "Connecting to the selected paired tablet…"
        } catch (_: Exception) {
            disconnect()
            message = "Choose a paired tablet and make sure Nightmare Director is open."
        }
    }

    fun retrySocket() {
        try {
            message = if (link?.retryAuthenticatedSocket() == true) "Retrying tablet socket…"
            else "Bluetooth disconnected. Choose your paired tablet and Connect."
        } catch (_: Exception) {
            message = "Reconnect to the paired Director tablet."
        }
    }

    fun disconnect() {
        generation++
        mediaEpoch++
        val old = link
        link = null
        runCatching { old?.close() }
        state = "disconnected"
        devices = emptyList()
        message = ""
        settingsMessage = ""
        mediaMessage = ""
        receivePending = false
        mediaBusy = false
    }

    // The graph supplies only real current H3 settings. An ACK authenticates
    // that message. Sending settings never pulls, creates, or executes a job.
    suspend fun publishSettings(settings: DirectorPhoneSettings?, runtimeVerified: Boolean): Boolean {
        val eligible = settings.takeIf { runtimeVerified }
        val active = link ?: return false
        val ticket = generation
        if (!connected) return false
        settingsMessage = "Synchronizing current H3 sampling settings…"
        val accepted = withContext(Dispatchers.IO) {
            runCatching {
                val reply = if (eligible == null) active.sendSettingsUnavailable()
                else active.sendSettings(eligible.width, eligible.height, eligible.frames, eligible.fps)
                reply.optString("type") == "ACK" && reply.optString("for") == "H3_SETTINGS"
            }.getOrDefault(false)
        }
        if (ticket == generation && connected) {
            settingsMessage = if (!accepted) "Director did not acknowledge the settings."
            else if (!runtimeVerified) "Director is waiting for the verified paired ABI 113 runtime."
            else if (eligible == null) "Director acknowledged that no unique H3 node is selected."
            else "Director acknowledged current H3 settings."
        }
        // A stale ACK cannot authorize anything on a replacement socket.
        // ACK of unavailable settings also permits idle cancellation control;
        // the caller separately gates generation on verified H3 settings.
        return accepted && ticket == generation && connected
    }

    /** Request the idle monitor to receive, never pull independently of it.
     * An explicit Receive while paused only stages verified media. */
    fun requestReceive() {
        if (!connected || mediaBusy) return
        receivePending = true
        mediaBusy = true
        mediaEpoch++
        mediaMessage = "Checking the durable Director queue…"
    }

    fun transmitWorkflow(name: String, json: String) {
        if (!connected || mediaBusy) return
        val active = link ?: return
        val ticket = ++mediaEpoch
        mediaBusy = true
        mediaMessage = "Preparing current H3 workflow…"
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val payload = DirectorWorkflowTransfer.prepare(getApplication<Application>(), name, json)
                    active.transmitWorkflow(payload) { percent ->
                        main.post { if (ticket == mediaEpoch) mediaMessage = "Transmitting workflow… $percent%" }
                    }
                    val missing = payload.getJSONArray("missing").length()
                    "Workflow delivered. Tap Receive on the tablet." +
                        if (missing > 0) " $missing source photo(s) unavailable." else ""
                }
            }
            if (ticket == mediaEpoch) {
                mediaBusy = false
                mediaMessage = result.getOrElse { "Transmit failed: " + it.message.orEmpty().take(160) }
            }
        }
    }

    fun takeReceiveRequest(): Long? {
        if (!receivePending || !connected) return null
        receivePending = false
        return mediaEpoch
    }

    fun finishReceive(ticket: Long, result: String) {
        if (ticket != mediaEpoch) return
        mediaBusy = false
        mediaMessage = result
    }

    override fun onCleared() {
        disconnect()
        super.onCleared()
    }
}

@Composable
fun DirectorBridgePanel(
    bridge: DirectorBridgeViewModel,
    settings: DirectorPhoneSettings?,
    onReceive: () -> Unit,
    onTransmit: () -> Unit,
    receivingAllowed: Boolean,
    pickupPaused: Boolean,
    onDismiss: () -> Unit,
) {
    // Connect opens the paired-device list; tapping a device connects
    // directly. Incoming connections are accepted even with this panel closed.
    var choosing by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { bridge.startListening(); bridge.discover() } else bridge.permissionDenied()
    }
    fun discover() {
        val needed = bridge.permissionToRequest()
        if (needed != null) permission.launch(needed) else bridge.discover()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nightmare Director") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(when (bridge.state) {
                    "connected" -> "Bluetooth authenticated and connected"
                    "connecting_group" -> "Connecting to tablet…"
                    "waiting_for_group" -> "Authenticating Bluetooth connection"
                    "owner_mismatch" -> "Bluetooth pairing changed"
                    "wifi_direct_error" -> "Bluetooth operation failed"
                    else -> "Disconnected"
                })
                if (bridge.message.isNotEmpty()) Text(bridge.message)
                if (settings != null) {
                    Text("Phone H3: ${settings.width} × ${settings.height}, ${settings.frames} frames @ ${settings.fps} fps")
                } else Text("Open a flow with exactly one H3 node to share its settings.")
                if (bridge.settingsMessage.isNotEmpty()) Text(bridge.settingsMessage)
                if (bridge.mediaMessage.isNotEmpty()) Text(bridge.mediaMessage)
                if (bridge.nativeBundleMessage.isNotEmpty()) Text(bridge.nativeBundleMessage)
                StudioOutlinedButton(
                    onClick = onTransmit,
                    enabled = bridge.connected && receivingAllowed && !bridge.mediaBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Transmit") }
                StudioOutlinedButton(
                    // Receive uses the same journal and asset cache as render;
                    // it remains useful when native inference is unavailable.
                    onClick = onReceive,
                    enabled = bridge.connected && receivingAllowed && !bridge.mediaBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Receive") }
                Text(if (pickupPaused) "Director pickup paused. Receive stages media only; use the phone's normal Run control to resume."
                    else "The tablet owns the shot calendar and starts rendering automatically. Stop generation using the phone's normal Run controls.")
                Text("Pair both devices in Android Bluetooth Settings once. With both apps open, tap Connect on either device and choose the other.")
                StudioButton(
                    onClick = { choosing = true; discover() },
                    enabled = !bridge.connected && bridge.state != "connecting_group" && bridge.state != "waiting_for_group",
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Connect") }
                if (choosing && !bridge.connected && bridge.state != "connecting_group" && bridge.state != "waiting_for_group") {
                    if (bridge.devices.isEmpty()) Text("No paired devices found. Check Android Bluetooth Settings.")
                    for (device in bridge.devices) {
                        StudioOutlinedButton(
                            onClick = { choosing = false; bridge.connect(device.address) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(device.name) }
                    }
                }
                StudioOutlinedButton(onClick = bridge::disconnect, modifier = Modifier.fillMaxWidth()) {
                    Text("Disconnect")
                }
            }
        },
        confirmButton = { StudioButton(onClick = onDismiss) { Text("Close") } },
    )
}


/** Runtime installation is deliberately separate from the bridge controls. */
@Composable
fun DirectorRuntimeSetupDialog(
    bridge: DirectorBridgeViewModel,
    busy: Boolean,
    onImport: (Uri) -> Unit,
    onActivate: () -> Unit,
    onStopBackend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy && !bridge.connected) onImport(uri)
    }
    val allowed = !busy && !bridge.connected
    val backendRunning = BackendProcess.isRunning
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Director runtime setup") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Install the matching ABI 113 runtime ZIP supplied with this phone APK. The ZIP is verified against the APK before activation.")
                if (bridge.connected) Text("Disconnect the Director bridge before changing its runtime.")
                if (bridge.nativeBundleMessage.isNotEmpty()) Text(bridge.nativeBundleMessage)
                StudioOutlinedButton(
                    onClick = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    enabled = allowed, modifier = Modifier.fillMaxWidth(),
                ) { Text("Import runtime ZIP") }
                StudioOutlinedButton(
                    onClick = onStopBackend, enabled = allowed && backendRunning, modifier = Modifier.fillMaxWidth(),
                ) { Text("Stop backend") }
                StudioButton(
                    onClick = onActivate, enabled = allowed && !backendRunning, modifier = Modifier.fillMaxWidth(),
                ) { Text("Activate verified runtime") }
            }
        },
        confirmButton = { StudioButton(onClick = onDismiss) { Text("Close") } },
    )
}
