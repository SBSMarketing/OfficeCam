package com.officecam.viewer

import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.officecam.core.PairingCode
import java.util.concurrent.Executors

/** Calls [onCode] once, when a valid OfficeCam pairing code is in view. */
@Composable
internal fun QrScanner(onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val callback by rememberUpdatedState(onCode)
    val preview = remember {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }

    DisposableEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val view = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var found = false
        var disposed = false
        val reader = QRCodeReader()
        analysis.setAnalyzer(executor) { image ->
            image.use {
                val plane = it.planes[0]
                val data = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
                val source = PlanarYUVLuminanceSource(
                    data, plane.rowStride, it.height, 0, 0, it.width, it.height, false
                )
                val text = runCatching { reader.decode(BinaryBitmap(HybridBinarizer(source))).text }.getOrNull()
                val code = text?.let(PairingCode::parse)
                if (code != null && !found) {
                    found = true
                    main.execute { if (!disposed) callback(code) }
                }
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                view.setSurfaceProvider(preview.surfaceProvider)
                future.get().bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, view, analysis)
            }
        }, main)
        onDispose {
            disposed = true
            if (future.isDone) runCatching { future.get().unbind(view, analysis) }
            executor.shutdown()
        }
    }
    AndroidView(factory = { preview }, modifier = modifier)
}
