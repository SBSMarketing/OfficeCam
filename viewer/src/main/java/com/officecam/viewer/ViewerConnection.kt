package com.officecam.viewer

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.ListenerRegistration
import com.officecam.core.Facing
import com.officecam.core.PeerObserver
import com.officecam.core.ProxyVideoSink
import com.officecam.core.ReconnectPolicy
import com.officecam.core.Rtc
import com.officecam.core.Schema
import com.officecam.core.candidateFrom
import com.officecam.core.isPermissionDenied
import com.officecam.core.offer
import com.officecam.core.setLocal
import com.officecam.core.setRemote
import com.officecam.core.toMap
import com.officecam.core.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.webrtc.IceCandidate
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack

private const val TAG = "OfficeCamViewer"

enum class LinkStatus { STOPPED, CONNECTING, CONNECTED, RECONNECTING, WAITING_FOR_CAMERA }

data class ViewerState(
    val status: LinkStatus = LinkStatus.STOPPED,
    val cameraStreaming: Boolean = false,
    val facing: Facing = Facing.BACK,
    val framesPerSecond: Int = 0,
    val error: String? = null,
)

/**
 * The viewer's end of a stream: signals through Firestore, plays the remote track and rebuilds
 * the peer connection when it drops. Use from the main thread only.
 */
class ViewerConnection(
    private val context: Context,
    private val scope: CoroutineScope,
    private val deviceId: String,
) {
    val state = MutableStateFlow(ViewerState())
    val video = ProxyVideoSink()

    private val policy = ReconnectPolicy()
    private var wanted = false
    private var peer: PeerConnection? = null
    private var sessionId: String? = null
    private var generation = 0
    private var openJob: Job? = null
    private var retryJob: Job? = null
    private var watchJob: Job? = null
    private var lastSeen = 0L
    private var streamingFlag = false
    private val sessionListeners = mutableListOf<ListenerRegistration>()
    private var deviceListener: ListenerRegistration? = null

    fun start() {
        if (wanted) return
        wanted = true
        policy.reset()
        state.value = ViewerState(status = LinkStatus.CONNECTING)
        var first = true
        deviceListener = Schema.device(deviceId).addSnapshotListener { doc, error ->
            if (error != null) return@addSnapshotListener abort(
                if (error.isPermissionDenied()) "Access to this camera was removed or not yet approved."
                else error.userMessage()
            )
            if (doc == null || !doc.exists()) return@addSnapshotListener
            streamingFlag = doc.getBoolean("streaming") == true
            lastSeen = doc.getTimestamp("lastSeen")?.toDate()?.time ?: System.currentTimeMillis()
            state.update { it.copy(facing = Facing.from(doc.getString("facing")) ?: it.facing) }
            val wasStreaming = state.value.cameraStreaming
            refreshAvailability()
            val isStreaming = state.value.cameraStreaming
            if (first) {
                first = false
                // Sent even when the camera is off: it is the "please start" request.
                open()
            } else if (isStreaming && !wasStreaming) {
                policy.reset()
                open()
            }
        }
        watchJob = scope.launch {
            var previous = video.frameCount
            var ticks = 0
            while (isActive) {
                delay(1_000)
                val frames = video.frameCount
                state.update { it.copy(framesPerSecond = (frames - previous).toInt()) }
                previous = frames
                if (++ticks % 10 == 0) refreshAvailability()
            }
        }
    }

    /** A camera that stopped sending heartbeats is offline even if it never said so. */
    private fun refreshAvailability() {
        val fresh = System.currentTimeMillis() - lastSeen < 150_000
        val streaming = streamingFlag && fresh
        state.update {
            val status = when {
                !streaming && it.status != LinkStatus.CONNECTED -> LinkStatus.WAITING_FOR_CAMERA
                streaming && it.status == LinkStatus.WAITING_FOR_CAMERA -> LinkStatus.CONNECTING
                else -> it.status
            }
            it.copy(cameraStreaming = streaming, status = status)
        }
    }

    private fun open() {
        closeSession()
        if (!wanted) return
        val current = generation
        val session = Schema.sessions(deviceId).document()
        sessionId = session.id
        state.update {
            it.copy(
                status = if (!it.cameraStreaming) LinkStatus.WAITING_FOR_CAMERA
                else if (policy.attempts > 0) LinkStatus.RECONNECTING else LinkStatus.CONNECTING,
                error = null,
            )
        }
        var sessionWritten = false
        val early = mutableListOf<IceCandidate>()
        val pc = Rtc.factory(context).createPeerConnection(Rtc.configuration(), object : PeerObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                scope.launch {
                    if (current != generation) return@launch
                    if (sessionWritten) session.collection("offerCandidates").add(candidate.toMap())
                    else early += candidate
                }
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                (transceiver.receiver.track() as? VideoTrack)?.addSink(video)
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                scope.launch { if (current == generation) onConnectionState(newState) }
            }
        }) ?: return abort("WebRTC is not available on this device")
        peer = pc

        openJob = scope.launch {
            try {
                pc.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
                )
                val offer = pc.offer()
                pc.setLocal(offer)
                withTimeout(15_000) {
                    session.set(
                        mapOf(
                            "viewerUid" to Schema.uid,
                            "offer" to offer.description,
                            "status" to "requested",
                            "createdAt" to FieldValue.serverTimestamp(),
                        )
                    ).await()
                }
                if (current != generation) return@launch
                sessionWritten = true
                early.forEach { session.collection("offerCandidates").add(it.toMap()) }
                early.clear()
                listenForAnswer(current, pc)
                delay(25_000)
                if (state.value.status != LinkStatus.CONNECTED && state.value.cameraStreaming) reconnect()
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                state.update { it.copy(error = "No response from the server. Check your connection.") }
                reconnect()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not open session", e)
                if (e.isPermissionDenied()) abort("You are not approved to view this camera.")
                else {
                    state.update { it.copy(error = e.userMessage()) }
                    reconnect()
                }
            }
        }
    }

    private fun listenForAnswer(current: Int, pc: PeerConnection) {
        val session = Schema.sessions(deviceId).document(sessionId ?: return)
        var answered = false
        sessionListeners += session.addSnapshotListener { doc, error ->
            if (error != null || current != generation || doc == null) return@addSnapshotListener
            if (!doc.exists() || doc.getString("status") == "ended") {
                if (!doc.metadata.isFromCache) reconnect()
                return@addSnapshotListener
            }
            val answer = doc.getString("answer")
            if (answer == null || answered) return@addSnapshotListener
            answered = true
            scope.launch {
                if (current != generation) return@launch
                runCatching {
                    pc.setRemote(SessionDescription(SessionDescription.Type.ANSWER, answer))
                }.onFailure { reconnect() }.onSuccess {
                    if (current != generation) return@launch
                    sessionListeners += session.collection("answerCandidates")
                        .addSnapshotListener { snapshot, _ ->
                            if (current != generation) return@addSnapshotListener
                            snapshot?.documentChanges
                                ?.filter { it.type == DocumentChange.Type.ADDED }
                                ?.forEach { pc.addIceCandidate(candidateFrom(it.document.data)) }
                        }
                }
            }
        }
    }

    private fun onConnectionState(newState: PeerConnection.PeerConnectionState) {
        Log.i(TAG, "Connection: $newState")
        when (newState) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                policy.reset()
                retryJob?.cancel()
                state.update { it.copy(status = LinkStatus.CONNECTED, error = null) }
            }
            PeerConnection.PeerConnectionState.DISCONNECTED -> {
                state.update { it.copy(status = LinkStatus.RECONNECTING) }
                val current = generation
                // ICE often recovers by itself, so give it a moment first.
                scope.launch {
                    delay(6_000)
                    if (current == generation && state.value.status != LinkStatus.CONNECTED) reconnect()
                }
            }
            PeerConnection.PeerConnectionState.FAILED -> {
                if (state.value.cameraStreaming) {
                    state.update { it.copy(error = "Could not reach the camera. Networks may need a TURN server.") }
                }
                reconnect()
            }
            else -> {}
        }
    }

    private fun reconnect() {
        if (!wanted || retryJob?.isActive == true) return
        retryJob = scope.launch {
            closeSession()
            refreshStatusAfterClose()
            if (!state.value.cameraStreaming) return@launch
            delay(policy.nextDelayMillis())
            open()
        }
    }

    private fun refreshStatusAfterClose() = state.update {
        it.copy(status = if (it.cameraStreaming) LinkStatus.RECONNECTING else LinkStatus.WAITING_FOR_CAMERA)
    }

    fun switchCamera() {
        val id = sessionId ?: return
        val target = state.value.facing.other().wire
        Schema.sessions(deviceId).document(id)
            .update("requestedFacing", "$target:${System.currentTimeMillis()}")
    }

    private fun closeSession() {
        generation++
        openJob?.cancel()
        openJob = null
        sessionListeners.forEach { it.remove() }
        sessionListeners.clear()
        sessionId?.let { Schema.sessions(deviceId).document(it).update("status", "ended") }
        sessionId = null
        peer?.dispose()
        peer = null
    }

    private fun abort(message: String) {
        stop()
        state.update { it.copy(error = message) }
    }

    fun stop() {
        wanted = false
        retryJob?.cancel()
        watchJob?.cancel()
        deviceListener?.remove()
        deviceListener = null
        closeSession()
        state.value = ViewerState()
    }
}
