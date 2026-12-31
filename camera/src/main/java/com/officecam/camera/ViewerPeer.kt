package com.officecam.camera

import android.util.Log
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.ListenerRegistration
import com.officecam.core.Facing
import com.officecam.core.PeerObserver
import com.officecam.core.Rtc
import com.officecam.core.Schema
import com.officecam.core.answer
import com.officecam.core.candidateFrom
import com.officecam.core.setLocal
import com.officecam.core.setRemote
import com.officecam.core.toMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack

private const val TAG = "OfficeCamCamera"

/** The camera's end of one viewer session. All methods run on the main thread. */
class ViewerPeer(
    private val scope: CoroutineScope,
    private val factory: PeerConnectionFactory,
    private val deviceId: String,
    val sessionId: String,
    val viewerUid: String,
    private val track: VideoTrack,
    private val onFacingRequest: (Facing) -> Unit,
    private val onStateChanged: () -> Unit,
    private val onClosed: (ViewerPeer) -> Unit,
) {
    private var connection: PeerConnection? = null
    private val listeners = mutableListOf<ListenerRegistration>()
    private val session = Schema.sessions(deviceId).document(sessionId)
    private var lastFacing: String? = null
    private var closed = false
    var connected = false
        private set

    fun open(offerSdp: String) {
        connection = factory.createPeerConnection(Rtc.configuration(), object : PeerObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                session.collection("answerCandidates").add(candidate.toMap())
            }

            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                scope.launch { onConnectionState(state) }
            }
        })
        val pc = connection ?: return close()
        scope.launch {
            runCatching {
                pc.setRemote(SessionDescription(SessionDescription.Type.OFFER, offerSdp))
                if (closed) return@launch
                // Attach the camera to the sender the viewer's receive-only offer created.
                val transceiver = pc.transceivers.first()
                transceiver.sender.setTrack(track, false)
                transceiver.direction = org.webrtc.RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                val answer = pc.answer()
                if (closed) return@launch
                pc.setLocal(answer)
                session.update(mapOf("answer" to answer.description, "status" to "answered")).await()
                if (closed) return@launch
                listenForViewer()
                // Give up on viewers that never complete the connection.
                delay(45_000)
                if (!connected) close()
            }.onFailure {
                Log.w(TAG, "Could not answer session", it)
                close()
            }
        }
    }

    private fun listenForViewer() {
        listeners += session.collection("offerCandidates").addSnapshotListener { snapshot, _ ->
            snapshot?.documentChanges?.filter { it.type == DocumentChange.Type.ADDED }?.forEach {
                connection?.addIceCandidate(candidateFrom(it.document.data))
            }
        }
        listeners += session.addSnapshotListener { doc: DocumentSnapshot?, error ->
            if (error != null) return@addSnapshotListener
            if (doc == null || !doc.exists() || doc.getString("status") == "ended") {
                close()
                return@addSnapshotListener
            }
            val requested = doc.getString("requestedFacing")
            if (requested != null && requested != lastFacing) {
                lastFacing = requested
                Facing.from(requested.substringBefore(':'))?.let(onFacingRequest)
            }
        }
    }

    private fun onConnectionState(state: PeerConnection.PeerConnectionState) {
        if (closed) return
        Log.i(TAG, "Viewer connection: $state")
        connected = state == PeerConnection.PeerConnectionState.CONNECTED
        onStateChanged()
        when (state) {
            PeerConnection.PeerConnectionState.FAILED,
            PeerConnection.PeerConnectionState.CLOSED -> close()
            PeerConnection.PeerConnectionState.DISCONNECTED -> scope.launch {
                delay(20_000)
                if (!connected) close()
            }
            else -> {}
        }
    }

    fun close() {
        if (closed) return
        closed = true
        connected = false
        listeners.forEach { it.remove() }
        connection?.dispose()
        connection = null
        cleanUp()
        onClosed(this)
    }

    /** Signalling data is only needed while connecting, so remove it afterwards. */
    private fun cleanUp() {
        session.update("status", "ended").addOnSuccessListener {
            listOf("offerCandidates", "answerCandidates").forEach { name ->
                session.collection(name).get().addOnSuccessListener { docs ->
                    docs.documents.forEach { it.reference.delete() }
                }
            }
        }
    }
}
