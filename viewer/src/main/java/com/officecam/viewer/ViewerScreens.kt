package com.officecam.viewer

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.officecam.core.CamColors
import com.officecam.core.DashCard
import com.officecam.core.Facing
import com.officecam.core.PairingCode
import com.officecam.core.Schema
import com.officecam.core.ScreenColumn
import com.officecam.core.StatusChip
import com.officecam.core.VideoView
import com.officecam.core.userMessage
import kotlinx.coroutines.launch

@Composable
fun ViewerFlow(onBack: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val id = selected
    if (id == null) DeviceList(onBack, onOpen = { selected = it })
    else {
        BackHandler { selected = null }
        LiveScreen(id, onBack = { selected = null })
    }
}

@Composable
private fun DeviceList(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val repository = remember { ViewerRepository() }
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf(emptyList<PairedDevice>()) }
    var input by rememberSaveable { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        val listener = Schema.myDevices().addSnapshotListener { snapshot, e ->
            if (e != null) message = e.userMessage()
            devices = snapshot?.documents?.map { PairedDevice(it.id, it.getString("name") ?: "Camera") }.orEmpty()
        }
        onDispose { listener.remove() }
    }

    fun pair(raw: String) {
        val code = PairingCode.parse(raw)
        if (code == null) {
            message = "Enter the 8-character code shown on the camera device"
            return
        }
        scope.launch {
            busy = true
            message = null
            runCatching { repository.pair(code) }
                .onSuccess { input = ""; message = "Paired with ${it.name}. Ask its owner to approve you." }
                .onFailure { message = it.userMessage() }
            busy = false
        }
    }

    val scanPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) scanning = true else message = "Camera permission is needed to scan. You can type the code instead."
    }

    ScreenColumn("Remote viewer", onBack) {
        DashCard {
            Text("Pair a camera", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(input, { input = it.take(20) }, label = { Text("Pairing code") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { pair(input) }, enabled = !busy && input.isNotBlank()) {
                    Text(if (busy) "Pairing…" else "Pair")
                }
                OutlinedButton(onClick = {
                    if (scanning) scanning = false
                    else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED) scanning = true
                    else scanPermission.launch(Manifest.permission.CAMERA)
                }) { Text(if (scanning) "Close scanner" else "Scan QR code") }
            }
            if (scanning) QrScanner(
                onCode = { scanning = false; pair(it) },
                modifier = Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(12.dp)),
            )
            message?.let { Text(it, color = CamColors.warn) }
        }
        Text("My cameras", style = MaterialTheme.typography.titleMedium)
        if (devices.isEmpty()) Text("No cameras paired yet.", color = CamColors.muted)
        devices.forEach { DeviceCard(it, onOpen, onRemove = { repository.unpair(it.id) }) }
    }
}

@Composable
private fun DeviceCard(device: PairedDevice, onOpen: (String) -> Unit, onRemove: () -> Unit) {
    var approval by remember { mutableStateOf<String?>(null) }
    var streaming by remember { mutableStateOf(false) }

    DisposableEffect(device.id) {
        val listener = Schema.viewers(device.id).document(Schema.uid).addSnapshotListener { doc, _ ->
            approval = if (doc?.exists() == true) doc.getString("status") else "removed"
        }
        onDispose { listener.remove() }
    }
    // The device record is only readable once approved.
    DisposableEffect(device.id, approval) {
        val listener = if (approval == "approved") {
            Schema.device(device.id).addSnapshotListener { doc, _ -> streaming = doc?.getBoolean("streaming") == true }
        } else null
        onDispose { listener?.remove() }
    }

    DashCard {
        Text(device.name, style = MaterialTheme.typography.titleMedium)
        when (approval) {
            "approved" -> StatusChip(if (streaming) "Camera streaming" else "Camera off",
                if (streaming) CamColors.ok else CamColors.muted)
            "pending" -> StatusChip("Waiting for owner approval", CamColors.warn)
            "removed" -> StatusChip("Access removed", CamColors.live)
            else -> StatusChip("Checking…", CamColors.muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onOpen(device.id) }, enabled = approval == "approved") { Text("Open") }
            TextButton(onClick = onRemove) { Text("Forget") }
        }
    }
}

@Composable
private fun LiveScreen(deviceId: String, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val connection = remember(deviceId) { ViewerConnection(context, scope, deviceId) }
    val state by connection.state.collectAsStateWithLifecycle()
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current

    DisposableEffect(connection, owner) {
        // Stop pulling video when the screen is not visible.
        var resume = false
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && connection.state.value.status != LinkStatus.STOPPED) {
                resume = true
                connection.stop()
            } else if (event == Lifecycle.Event.ON_START && resume) {
                resume = false
                connection.start()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            connection.stop()
        }
    }
    val watching = state.status != LinkStatus.STOPPED
    DisposableEffect(watching) {
        view.keepScreenOn = watching
        onDispose { view.keepScreenOn = false }
    }

    ScreenColumn("Live view", onBack) {
        val (label, color) = when (state.status) {
            LinkStatus.STOPPED -> "Stopped" to CamColors.muted
            LinkStatus.CONNECTING -> "Connecting…" to CamColors.warn
            LinkStatus.CONNECTED -> "Connected • ${state.framesPerSecond} fps" to CamColors.ok
            LinkStatus.RECONNECTING -> "Reconnecting…" to CamColors.warn
            LinkStatus.WAITING_FOR_CAMERA -> "Waiting for camera" to CamColors.warn
        }
        StatusChip(label, color)
        Box(
            Modifier.fillMaxWidth().aspectRatio(3f / 4f).clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (state.status == LinkStatus.CONNECTED || state.status == LinkStatus.RECONNECTING) {
                VideoView(connection.video, Modifier.fillMaxWidth().aspectRatio(3f / 4f))
                if (state.status == LinkStatus.CONNECTED) {
                    Text("● LIVE ${if (state.facing == Facing.FRONT) "FRONT" else "REAR"}",
                        color = Color.White,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                            .background(CamColors.live, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp))
                }
            } else {
                Text(
                    if (state.status == LinkStatus.WAITING_FOR_CAMERA)
                        "The camera is off.\nSomeone at the camera device must press Start streaming."
                    else label,
                    color = CamColors.muted, modifier = Modifier.padding(24.dp),
                )
            }
        }
        state.error?.let { Text(it, color = CamColors.live) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (watching) {
                Button(onClick = connection::stop,
                    colors = ButtonDefaults.buttonColors(containerColor = CamColors.live, contentColor = Color.White),
                ) { Text("Stop") }
            } else Button(onClick = connection::start) { Text("Start") }
            OutlinedButton(onClick = connection::switchCamera, enabled = state.status == LinkStatus.CONNECTED) {
                Text("Switch front/rear")
            }
        }
    }
}
