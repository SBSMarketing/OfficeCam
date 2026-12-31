package com.officecam.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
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

private fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED

@Composable
fun CameraScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repository = remember { CameraRepository(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val stream by CameraStream.state.collectAsStateWithLifecycle()

    var deviceId by remember { mutableStateOf(repository.deviceId) }
    var deviceName by remember { mutableStateOf("") }
    var nameInput by rememberSaveable { mutableStateOf(repository.defaultName) }
    var viewers by remember { mutableStateOf(emptyList<ViewerEntry>()) }
    var code by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(context.hasCameraPermission()) }
    var denied by remember { mutableStateOf(false) }

    DisposableEffect(deviceId) {
        val id = deviceId
        if (id == null) return@DisposableEffect onDispose {}
        val device = Schema.device(id).addSnapshotListener { doc, e ->
            if (e != null) error = e.userMessage()
            deviceName = doc?.getString("name").orEmpty()
        }
        val list = Schema.viewers(id).addSnapshotListener { snapshot, _ ->
            viewers = snapshot?.documents?.map {
                ViewerEntry(it.id, it.getString("viewerEmail").orEmpty(), it.getString("status") == "approved")
            }.orEmpty()
        }
        repository.publishPushToken(id)
        onDispose { device.remove(); list.remove() }
    }

    val permissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        granted = context.hasCameraPermission()
        denied = !granted
        val id = deviceId
        if (granted && id != null) CameraStreamService.start(context, id)
    }

    fun requestStart() {
        val needed = buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissions.launch(needed.toTypedArray())
    }

    fun launchBusy(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            error = null
            runCatching { block() }.onFailure { error = it.userMessage() }
            busy = false
        }
    }

    ScreenColumn("Camera device", onBack) {
        (error ?: stream.error)?.let { Text(it, color = CamColors.live) }

        val id = deviceId
        if (id == null) {
            DashCard {
                Text("Register this phone", style = MaterialTheme.typography.titleMedium)
                Text("It will be owned by your account. Only viewers you approve can watch.", color = CamColors.muted)
                OutlinedTextField(nameInput, { nameInput = it.take(40) }, label = { Text("Device name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { launchBusy { deviceId = repository.register(nameInput) } }, enabled = !busy) {
                    Text(if (busy) "Registering…" else "Register device")
                }
            }
            return@ScreenColumn
        }

        DashCard {
            Text(deviceName.ifBlank { "This device" }, style = MaterialTheme.typography.titleMedium)
            if (stream.active) {
                StatusChip("● CAMERA ACTIVE — ${stream.connectedViewers} viewer(s) connected", CamColors.live)
            } else StatusChip("Camera off", CamColors.muted)

            Box(
                Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                if (stream.cameraOpen) {
                    VideoView(CameraStream.preview, Modifier.fillMaxWidth().aspectRatio(4f / 3f),
                        mirror = stream.facing == Facing.FRONT)
                } else Text(if (stream.active) "Opening camera…" else "Preview off", color = CamColors.muted)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stream.active) {
                    Button(
                        onClick = { CameraStreamService.stop(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = CamColors.live, contentColor = Color.White),
                    ) { Text("Stop streaming") }
                    OutlinedButton(onClick = { CameraStreamService.switchCamera(context) }) {
                        Text("Switch camera (${stream.facing.wire})")
                    }
                } else Button(onClick = ::requestStart) { Text("Start streaming") }
            }
            if (denied && !granted) {
                Text("Camera permission is required to stream.", color = CamColors.warn)
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)))
                }) { Text("Open app settings") }
            }
        }

        DashCard {
            Text("Pair a viewer", style = MaterialTheme.typography.titleMedium)
            code?.let {
                Text(PairingCode.display(it), fontSize = 32.sp, fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold, color = CamColors.accent)
                val qr = remember(it) { qrBitmap(PairingCode.qrPayload(it)) }
                Image(qr.asImageBitmap(), "Pairing QR code", Modifier.size(200.dp).background(Color.White).padding(8.dp))
                Text("Single use. Expires 10 minutes after creation.", color = CamColors.muted)
            }
            Button(onClick = { launchBusy { code = repository.createPairingCode(id, deviceName.ifBlank { repository.defaultName }) } },
                enabled = !busy) { Text(if (code == null) "Generate pairing code" else "New code") }
        }

        DashCard {
            Text("Authorized viewers", style = MaterialTheme.typography.titleMedium)
            if (viewers.isEmpty()) Text("Nobody is paired yet.", color = CamColors.muted)
            viewers.forEach { viewer ->
                Text(viewer.email.ifBlank { viewer.uid })
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusChip(if (viewer.approved) "Approved" else "Waiting for your approval",
                        if (viewer.approved) CamColors.ok else CamColors.warn)
                    if (!viewer.approved) Button(onClick = { repository.approve(id, viewer.uid) }) { Text("Approve") }
                    TextButton(onClick = { repository.revoke(id, viewer.uid) }) {
                        Text(if (viewer.approved) "Remove" else "Reject")
                    }
                }
            }
        }
    }
}

private fun qrBitmap(payload: String, size: Int = 512): Bitmap {
    val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) {
        if (matrix.get(it % size, it / size)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
}
