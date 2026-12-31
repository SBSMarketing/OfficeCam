package com.officecam.camera

import com.officecam.core.Facing
import com.officecam.core.ProxyVideoSink
import kotlinx.coroutines.flow.MutableStateFlow

data class StreamState(
    val active: Boolean = false,
    val cameraOpen: Boolean = false,
    val facing: Facing = Facing.BACK,
    val connectedViewers: Int = 0,
    val error: String? = null,
)

/** In-process state shared between the service and the camera screen. */
object CameraStream {
    val state = MutableStateFlow(StreamState())
    val preview = ProxyVideoSink()
}
