package com.officecam.core

import android.content.Context
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Process-wide WebRTC objects. Media is always DTLS-SRTP encrypted between the two peers. */
object Rtc {
    val eglBase: EglBase by lazy { EglBase.create() }
    private var factoryInstance: PeerConnectionFactory? = null

    @Synchronized
    fun factory(context: Context): PeerConnectionFactory = factoryInstance ?: run {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
            .also { factoryInstance = it }
    }

    fun configuration(): PeerConnection.RTCConfiguration {
        val servers = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
        if (BuildConfig.TURN_URL.isNotBlank()) {
            servers += PeerConnection.IceServer.builder(BuildConfig.TURN_URL)
                .setUsername(BuildConfig.TURN_USERNAME)
                .setPassword(BuildConfig.TURN_PASSWORD)
                .createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
    }
}

/** A stable sink whose on-screen renderer can attach and detach independently of the track. */
class ProxyVideoSink : VideoSink {
    @Volatile var target: VideoSink? = null
    @Volatile var frameCount = 0L
        private set

    override fun onFrame(frame: VideoFrame) {
        frameCount++
        target?.onFrame(frame)
    }
}

open class PeerObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
    override fun onAddStream(stream: org.webrtc.MediaStream) {}
    override fun onRemoveStream(stream: org.webrtc.MediaStream) {}
    override fun onDataChannel(channel: org.webrtc.DataChannel) {}
    override fun onRenegotiationNeeded() {}
}

private suspend fun sdp(call: (SdpObserver) -> Unit): SessionDescription? =
    suspendCoroutine { continuation ->
        call(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) =
                continuation.resume(description)
            override fun onSetSuccess() = continuation.resume(null)
            override fun onCreateFailure(error: String) =
                continuation.resumeWithException(IllegalStateException(error))
            override fun onSetFailure(error: String) =
                continuation.resumeWithException(IllegalStateException(error))
        })
    }

suspend fun PeerConnection.offer() = sdp { createOffer(it, MediaConstraints()) }!!
suspend fun PeerConnection.answer() = sdp { createAnswer(it, MediaConstraints()) }!!
suspend fun PeerConnection.setLocal(d: SessionDescription) { sdp { setLocalDescription(it, d) } }
suspend fun PeerConnection.setRemote(d: SessionDescription) { sdp { setRemoteDescription(it, d) } }

fun IceCandidate.toMap() =
    mapOf("sdpMid" to sdpMid, "sdpMLineIndex" to sdpMLineIndex, "candidate" to sdp)

fun candidateFrom(data: Map<String, Any?>) = IceCandidate(
    data["sdpMid"] as? String,
    (data["sdpMLineIndex"] as? Number)?.toInt() ?: 0,
    data["candidate"] as? String ?: "",
)
