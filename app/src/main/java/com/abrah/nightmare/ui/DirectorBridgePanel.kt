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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.abrah.nightmare.Backend
import com.abrah.nightmare.BackendProcess
import com.abrah.nightmare.canvas.DirectorH3WireRequest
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
    private var pendingMedia: JSONObject? = null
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
     * lease. Resume only after a fresh authenticated Wi-Fi Direct connection:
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
        ).also { link = it }
    }

    fun permissionToRequest(): String? = try {
        val active = connection()
        if (active.hasPermission()) null else active.requiredPermission()
    } catch (_: Exception) {
        message = "Wi-Fi Direct is unavailable on this phone."
        null
    }

    fun permissionDenied() { message = "Nearby devices permission is required for Wi-Fi Direct." }

    fun reportQueueIssue(issue: String) { message = issue }

    var nativeBundleMessage by mutableStateOf("")
        private set
    // An activation may finish after the tablet is already paired. The
    // Compose monitor must re-establish readiness without a reconnect.
    var nativeActivationEpoch by mutableStateOf(0L)
        private set

    fun importPairedNativeBundle(uri: Uri) {
        nativeBundleMessage = "Verifying paired ABI 113 runtime…"
        viewModelScope.launch {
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
    }

    /**
     * User-initiated native activation. Never replace mapped libraries while
     * the phone backend is alive; the next normal model launch loads the
     * verified runtime. Import alone does not activate a candidate.
     */
    fun activatePairedNativeBundle() {
        if (BackendProcess.isRunning) {
            nativeBundleMessage = "Stop the active phone generation/backend before activating ABI 113."
            return
        }
        nativeBundleMessage = "Activating verified ABI 113 engine…"
        viewModelScope.launch {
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
    }

    fun discover() {
        try {
            val active = connection()
            if (!active.hasPermission()) { permissionDenied(); return }
            message = "Discovering nearby Wi-Fi Direct devices…"
            active.discoverPeers()
        } catch (_: Exception) { message = "Could not start Wi-Fi Direct discovery." }
    }

    fun connect(pairing: String, address: String) {
        try {
            val active = connection()
            if (!active.hasPermission()) { permissionDenied(); return }
            // configurePairing invalidates the prior socket even on a malformed
            // replacement. No network connect happens until Android confirms
            // the selected group's owner address.
            mediaEpoch++
            pendingMedia = null
            mediaMessage = ""
            mediaBusy = false
            if (JSONObject(pairing.trim()).opt("bridge_version") != com.abrah.nightmare.canvas.DirectorBridgeClient.PROTOCOL_VERSION) {
                disconnect()
                message = "Incompatible Director bridge version. Update both apps and copy new pairing details."
                return
            }
            active.configurePairing(pairing.trim())
            active.connect(address.trim())
            message = "Waiting for Android Wi-Fi Direct connection."
        } catch (_: Exception) {
            disconnect()
            message = "Invalid pairing or device address. Copy fresh pairing details from Director."
        }
    }

    fun retrySocket() {
        try {
            message = if (link?.retryAuthenticatedSocket() == true) "Retrying tablet socket…"
            else "No confirmed Wi-Fi Direct group. Use Connect with fresh pairing details."
        } catch (_: Exception) {
            message = "Reconnect using the Director tablet's pairing details."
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
        pendingMedia = null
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

    // Explicit transport-only diagnostic while native guide rendering is blocked.
    // Retain the exact pulled payload in memory on interruption, so a retry can
    // resume its private content-addressed partial files without pulling anew.
    private suspend fun checkStagedShot(
        staged: DirectorPhoneConnection.StagedQueuedShot, settings: DirectorPhoneSettings?,
    ): String {
        val request = staged.request
        val label = "${request.getString("project_id")} / ${request.getString("shot_id")} r${request.getInt("revision")}"
        val summary = "$label · ${staged.media.values.toSet().size} files verified."
        if (settings == null) return "$summary Select one H3 node to validate guides."
        val target = java.io.File(getApplication<Application>().cacheDir, "director-preflight.nmv1")
        val count = try {
            require(settings.fps == settings.fps.toInt().toDouble())
            val selected = DirectorH3WireRequest.Settings(settings.width, settings.height, settings.frames, settings.fps.toInt())
            staged.prepareH3(selected, target.absolutePath).wire.getJSONArray("timed_guides").length()
        } catch (e: IllegalArgumentException) {
            return "$summary H3 preparation blocked. ${e.message.orEmpty().take(160)}"
        } catch (_: org.json.JSONException) {
            return "$summary Incomplete shot data. Check the shot and its guides."
        }
        // A probe never starts a backend, loads a model or submits /video.
        val status = try {
            val response = Backend.probe("/director/capabilities")
            DirectorH3WireRequest.runtimeStatus(response.code, response.body)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            "No running H3 backend."
        }
        return "$summary Start, end and $count intermediate guides validated for ${settings.frames} frames. $status"
    }

    fun receiveQueuedMedia(settings: DirectorPhoneSettings?) {
        val active = link ?: return
        if (!connected || mediaBusy) return
        val ticket = generation
        val mediaTicket = ++mediaEpoch
        mediaBusy = true
        mediaMessage = "Receiving queued shot media…"
        val previous = pendingMedia
        viewModelScope.launch {
            var queued = previous
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (queued == null) {
                        // The connection validates the queued shot identity and stages
                        // its hash-verified media as a single explicit operation.
                        val staged = active.pullAndStageQueuedShot { validated ->
                            // Capture before downloading; retain this exact revision
                            // when an authenticated chunk transfer is interrupted.
                            queued = validated
                        } ?: return@runCatching "No queued shot is available."
                        queued = staged.request
                        checkStagedShot(staged, settings)
                    } else {
                        // Resume the same queued revision after a transport failure.
                        val shot = checkNotNull(queued)
                        val staged = active.resumeStagedQueuedShot(shot)
                        checkStagedShot(staged, settings)
                    }
                }
            }
            if (ticket == generation && mediaTicket == mediaEpoch && link === active) {
                pendingMedia = if (result.isSuccess) null else queued
                mediaMessage = result.getOrElse {
                    if (queued != null) "Media transfer or tablet acknowledgement incomplete. Retry the retained shot after reconnecting; no render started."
                    else "Could not validate a queued shot. Reconnect before requesting another; no render started."
                }
                mediaBusy = false
            }
        }
    }

    var filmMessage by mutableStateOf("")
        private set
    var filmBusy by mutableStateOf(false)
        private set

    /** Publish and open the latest fully assembled Director MP4 on the phone.
     * The checksum and playable duration are verified by FilmPlayback before
     * the gallery receives a copy; the private assembly remains recoverable.
     */
    fun playLatestCompletedFilm() {
        if (filmBusy) return
        filmBusy = true
        filmMessage = "Checking completed Director film…"
        viewModelScope.launch {
            val context = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val directory = java.io.File(context.noBackupFilesDir, "director-output-v1")
                    val latest = directory.listFiles()
                        ?.filter { it.isFile && Regex("film-[a-f0-9]{64}\\\\.mp4").matches(it.name) }
                        ?.maxByOrNull { it.lastModified() }
                        ?: error("No completed Director MP4 is stored on this phone")
                    com.abrah.nightmare.canvas.DirectorFilmPlayback.publish(context, latest)
                }
            }
            filmBusy = false
            result.fold(
                onSuccess = { uri ->
                    filmMessage = "Completed film verified and available in Movies/Nightmare Director."
                    com.abrah.nightmare.canvas.DirectorFilmPlayback.play(context, uri)
                },
                onFailure = { filmMessage = "Cannot play Director film: " + (it.message ?: "verification failed") },
            )
        }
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
    onStartRendering: () -> Unit,
    onStopRendering: () -> Unit,
    rendering: Boolean,
    onDismiss: () -> Unit,
) {
    // Pairing credentials remain only in this dialog and the active session.
    var pairing by remember { mutableStateOf("") }
    var deviceAddress by remember { mutableStateOf("") }
    val nativeBundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) bridge.importPairedNativeBundle(uri)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) bridge.discover() else bridge.permissionDenied()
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
                    "connected" -> "Wi-Fi Direct socket connected"
                    "connecting_group" -> "Connecting to tablet…"
                    "waiting_for_group" -> "Waiting for the tablet's Wi-Fi Direct group"
                    "owner_mismatch" -> "Group owner does not match the pairing"
                    "wifi_direct_error" -> "Wi-Fi Direct operation failed"
                    else -> "Disconnected"
                })
                if (bridge.message.isNotEmpty()) Text(bridge.message)
                if (settings != null) {
                    Text("Phone H3: ${settings.width} × ${settings.height}, ${settings.frames} frames @ ${settings.fps} fps")
                } else Text("Open a flow with exactly one H3 node to share its settings.")
                if (bridge.settingsMessage.isNotEmpty()) Text(bridge.settingsMessage)
                if (bridge.mediaMessage.isNotEmpty()) Text(bridge.mediaMessage)
                if (bridge.nativeBundleMessage.isNotEmpty()) Text(bridge.nativeBundleMessage)
                if (bridge.filmMessage.isNotEmpty()) Text(bridge.filmMessage)
                StudioOutlinedButton(
                    onClick = bridge::playLatestCompletedFilm,
                    enabled = !bridge.filmBusy && !rendering,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Play latest completed Director MP4") }
                StudioOutlinedButton(
                    onClick = { nativeBundlePicker.launch(arrayOf("application/zip", "application/octet-stream")) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Import verified ABI 113 runtime ZIP") }
                StudioOutlinedButton(
                    onClick = bridge::activatePairedNativeBundle,
                    enabled = !bridge.mediaBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Activate verified ABI 113 engine (backend must be stopped)") }
                StudioOutlinedButton(
                    onClick = { bridge.receiveQueuedMedia(settings) },
                    enabled = bridge.connected && !bridge.mediaBusy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Receive queued shot media") }
                StudioButton(
                    onClick = onStartRendering,
                    enabled = bridge.connected && settings != null && !bridge.mediaBusy && !rendering,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Render entire Director shot calendar automatically") }
                StudioOutlinedButton(
                    onClick = onStopRendering,
                    enabled = rendering,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Stop Director rendering (preserve shot checkpoint)") }
                Text("Rendering requires the verified paired ABI 113 engine and matching live backend capabilities. Stop from the normal phone Run controls.")
                OutlinedTextField(
                    value = pairing,
                    onValueChange = { pairing = it },
                    label = { Text("Paste tablet pairing details") },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !bridge.connected,
                    singleLine = true,
                )
                StudioOutlinedButton(onClick = { discover() }, enabled = !bridge.connected, modifier = Modifier.fillMaxWidth()) {
                    Text("Find Wi-Fi Direct devices")
                }
                for (device in bridge.devices) {
                    StudioOutlinedButton(
                        onClick = { deviceAddress = device.address },
                        enabled = !bridge.connected,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (deviceAddress == device.address) "${device.name} (selected)" else device.name) }
                }
                OutlinedTextField(
                    value = deviceAddress,
                    onValueChange = { deviceAddress = it },
                    label = { Text("Selected device address") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !bridge.connected,
                    singleLine = true,
                )
                StudioButton(
                    onClick = {
                        val needed = bridge.permissionToRequest()
                        if (needed != null) permission.launch(needed)
                        else bridge.connect(pairing, deviceAddress)
                    },
                    enabled = !bridge.connected && bridge.state != "connecting_group" &&
                        pairing.isNotBlank() && deviceAddress.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Connect") }
                StudioOutlinedButton(
                    onClick = bridge::retrySocket,
                    enabled = bridge.state == "disconnected",
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Retry connection") }
                StudioOutlinedButton(onClick = bridge::disconnect, modifier = Modifier.fillMaxWidth()) {
                    Text("Disconnect")
                }
            }
        },
        confirmButton = { StudioButton(onClick = onDismiss) { Text("Close") } },
    )
}
