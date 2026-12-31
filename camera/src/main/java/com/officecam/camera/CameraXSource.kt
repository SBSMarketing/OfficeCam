package com.officecam.camera

import android.content.Context
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.officecam.core.Facing
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Feeds CameraX frames into a WebRTC video source. */
class CameraXSource(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val observer: CapturerObserver,
    private val onError: (String) -> Unit,
) {
    private val executor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var stopped = false
    var facing = Facing.BACK
        private set

    private val orientation = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            analysis?.targetRotation = when (degrees) {
                in 45..134 -> Surface.ROTATION_270
                in 135..224 -> Surface.ROTATION_180
                in 225..314 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
        }
    }

    fun start(initial: Facing, onReady: (Facing) -> Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            runCatching {
                provider = future.get()
                observer.onCapturerStarted(true)
                orientation.enable()
                check(bind(initial) || bind(initial.other())) { "This device has no usable camera" }
                onReady(facing)
            }.onFailure { onError(it.message ?: "Camera could not be opened") }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Binds the requested camera. Returns false if it does not exist. */
    fun bind(target: Facing): Boolean {
        val cameras = provider ?: return false
        val selector = if (target == Facing.FRONT) CameraSelector.DEFAULT_FRONT_CAMERA
        else CameraSelector.DEFAULT_BACK_CAMERA
        if (!runCatching { cameras.hasCamera(selector) }.getOrDefault(false)) return false
        val useCase = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1280, 720),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )
                ).build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        useCase.setAnalyzer(executor, ::onImage)
        // Only release our own use case: the QR scanner shares the camera provider.
        analysis?.let { old -> cameras.unbind(old) }
        cameras.bindToLifecycle(owner, selector, useCase)
        analysis = useCase
        facing = target
        return true
    }

    private fun onImage(image: ImageProxy) {
        image.use {
            val width = it.width
            val height = it.height
            val buffer = JavaI420Buffer.allocate(width, height)
            val (y, u, v) = it.planes
            copyPlane(y, width, height, buffer.dataY, buffer.strideY)
            copyPlane(u, (width + 1) / 2, (height + 1) / 2, buffer.dataU, buffer.strideU)
            copyPlane(v, (width + 1) / 2, (height + 1) / 2, buffer.dataV, buffer.strideV)
            val frame = VideoFrame(buffer, it.imageInfo.rotationDegrees, it.imageInfo.timestamp)
            observer.onFrameCaptured(frame)
            frame.release()
        }
    }

    private fun copyPlane(
        plane: ImageProxy.PlaneProxy,
        width: Int,
        height: Int,
        out: ByteBuffer,
        outStride: Int,
    ) {
        val input = plane.buffer
        for (row in 0 until height) {
            val inStart = row * plane.rowStride
            val outStart = row * outStride
            if (plane.pixelStride == 1) {
                val line = input.duplicate()
                line.limit(inStart + width)
                line.position(inStart)
                val target = out.duplicate()
                target.position(outStart)
                target.put(line)
            } else {
                for (col in 0 until width) {
                    out.put(outStart + col, input.get(inStart + col * plane.pixelStride))
                }
            }
        }
    }

    fun stop() {
        stopped = true
        orientation.disable()
        analysis?.let { provider?.unbind(it) }
        analysis?.clearAnalyzer()
        // Let an in-flight frame finish before the caller disposes the video source.
        executor.shutdown()
        runCatching { executor.awaitTermination(1, java.util.concurrent.TimeUnit.SECONDS) }
        observer.onCapturerStopped()
    }
}
