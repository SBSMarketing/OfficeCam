package com.officecam.camera

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.ListenerRegistration
import com.officecam.core.Facing
import com.officecam.core.Rtc
import com.officecam.core.Schema
import com.officecam.core.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

private const val TAG = "OfficeCamCamera"
private const val MAX_VIEWERS = 4

/**
 * Foreground service that owns the camera while streaming. It is only ever started by the
 * person holding the phone pressing Start, and is never restarted automatically.
 */
class CameraStreamService : LifecycleService() {
    private var source: CameraXSource? = null
    private var videoSource: VideoSource? = null
    private var track: VideoTrack? = null
    private var deviceId: String? = null
    private val listeners = mutableListOf<ListenerRegistration>()
    private val peers = mutableMapOf<String, ViewerPeer>()
    private var approvedViewers = emptySet<String>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var heartbeat: Job? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> start(intent.getStringExtra(EXTRA_DEVICE_ID))
            ACTION_SWITCH -> source?.let { switchTo(it.facing.other()) }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(id: String?) {
        if (source != null) return
        val permitted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (id == null || !permitted || FirebaseAuth.getInstance().currentUser == null) {
            return fail("Camera permission and sign-in are required")
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(0),
                if (android.os.Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0,
            )
            deviceId = id
            val factory = Rtc.factory(this)
            val video = factory.createVideoSource(false)
            videoSource = video
            track = factory.createVideoTrack("camera", video).also { it.addSink(CameraStream.preview) }
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "officecam:stream")
                .also { it.acquire() }
            CameraStream.state.value = StreamState(active = true)
            source = CameraXSource(this, this, video.capturerObserver, ::fail).also {
                it.start(Facing.BACK) { facing ->
                    CameraStream.state.update { s -> s.copy(cameraOpen = true, facing = facing) }
                    goOnline(id)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Start failed", e)
            fail(e.message ?: "Could not start the camera")
        }
    }

    private fun goOnline(id: String) {
        heartbeat = lifecycleScope.launch {
            while (isActive) {
                Schema.device(id).update(
                    mapOf(
                        "streaming" to true,
                        "facing" to CameraStream.state.value.facing.wire,
                        "lastSeen" to FieldValue.serverTimestamp(),
                    )
                ).addOnFailureListener { fail(it.userMessage()) }
                delay(30_000)
            }
        }
        listeners += Schema.viewers(id).whereEqualTo("status", "approved")
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener fail(error.userMessage())
                approvedViewers = snapshot?.documents?.map { it.id }?.toSet() ?: emptySet()
                // Revocation takes effect immediately, including on live connections.
                peers.values.filter { it.viewerUid !in approvedViewers }.forEach { it.close() }
                if (listeners.size == 1) listenForSessions(id)
            }
        authListener = FirebaseAuth.AuthStateListener { if (it.currentUser == null) stopSelf() }
            .also { FirebaseAuth.getInstance().addAuthStateListener(it) }
    }

    private fun listenForSessions(id: String) {
        listeners += Schema.sessions(id).whereEqualTo("status", "requested")
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener fail(error.userMessage())
                snapshot?.documentChanges?.filter { it.type == DocumentChange.Type.ADDED }?.forEach {
                    val doc = it.document
                    val viewer = doc.getString("viewerUid") ?: return@forEach
                    val offer = doc.getString("offer") ?: return@forEach
                    val created = doc.getTimestamp("createdAt")?.toDate()?.time
                        ?: System.currentTimeMillis()
                    // Ignore leftovers from long ago.
                    if (System.currentTimeMillis() - created > 5 * 60_000) {
                        doc.reference.delete()
                        return@forEach
                    }
                    accept(id, doc.id, viewer, offer)
                }
            }
    }

    private fun accept(id: String, sessionId: String, viewerUid: String, offer: String) {
        val video = track ?: return
        if (viewerUid !in approvedViewers || sessionId in peers) return
        // One live session per viewer: a reconnect replaces the old one.
        peers.values.filter { it.viewerUid == viewerUid }.forEach { it.close() }
        if (peers.size >= MAX_VIEWERS) return
        val peer = ViewerPeer(
            lifecycleScope, Rtc.factory(this), id, sessionId, viewerUid, video,
            onFacingRequest = ::switchTo,
            onStateChanged = ::publishViewerCount,
            onClosed = { peers.remove(it.sessionId); publishViewerCount() },
        )
        peers[sessionId] = peer
        peer.open(offer)
    }

    private fun switchTo(facing: Facing) {
        val camera = source ?: return
        if (camera.facing == facing) return
        val switched = runCatching { camera.bind(facing) }.getOrDefault(false)
        if (!switched) return
        CameraStream.state.update { it.copy(facing = facing) }
        deviceId?.let { Schema.device(it).update("facing", facing.wire) }
    }

    private fun publishViewerCount() {
        if (source == null) return
        val count = peers.values.count { it.connected }
        CameraStream.state.update { it.copy(connectedViewers = count) }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(count))
    }

    private fun notification(viewers: Int): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Camera streaming", NotificationManager.IMPORTANCE_LOW)
        )
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CameraStreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_camera)
            .setContentTitle("OfficeCam camera is ACTIVE")
            .setContentText("Streaming enabled • $viewers viewer(s) watching")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop camera", stop)
            .build()
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        shutdown(message)
        stopSelf()
    }

    private fun shutdown(error: String?) {
        heartbeat?.cancel()
        listeners.forEach { it.remove() }
        listeners.clear()
        authListener?.let { FirebaseAuth.getInstance().removeAuthStateListener(it) }
        authListener = null
        peers.values.toList().forEach { it.close() }
        source?.stop()
        source = null
        track?.dispose()
        track = null
        videoSource?.dispose()
        videoSource = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        if (FirebaseAuth.getInstance().currentUser != null) {
            deviceId?.let { Schema.device(it).update("streaming", false) }
        }
        deviceId = null
        CameraStream.state.update { StreamState(facing = it.facing, error = error ?: it.error) }
    }

    override fun onDestroy() {
        shutdown(null)
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "com.officecam.action.START"
        private const val ACTION_STOP = "com.officecam.action.STOP"
        private const val ACTION_SWITCH = "com.officecam.action.SWITCH"
        private const val EXTRA_DEVICE_ID = "deviceId"
        private const val CHANNEL = "camera_stream"
        private const val NOTIFICATION_ID = 1

        /** Must be called while the app is visible (Android forbids background camera starts). */
        fun start(context: Context, deviceId: String) = ContextCompat.startForegroundService(
            context,
            Intent(context, CameraStreamService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_DEVICE_ID, deviceId),
        )

        fun switchCamera(context: Context) {
            context.startService(
                Intent(context, CameraStreamService::class.java).setAction(ACTION_SWITCH)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CameraStreamService::class.java))
        }
    }
}
