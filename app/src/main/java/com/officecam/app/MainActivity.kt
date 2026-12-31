package com.officecam.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.google.firebase.auth.FirebaseAuth
import com.officecam.camera.CameraScreen
import com.officecam.camera.CameraStreamService
import com.officecam.core.OfficeCamTheme
import com.officecam.viewer.ViewerFlow

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val ready = (application as OfficeCamApp).firebaseReady
        setContent { OfficeCamTheme { if (ready) Root() else SetupScreen() } }
    }
}

private enum class Mode { CHOOSE, CAMERA, VIEWER }

@Composable
private fun Root() {
    val auth = remember { FirebaseAuth.getInstance() }
    var user by remember { mutableStateOf(auth.currentUser) }
    val context = LocalContext.current.applicationContext
    var mode by rememberSaveable { mutableStateOf(Mode.CHOOSE) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { user = it.currentUser }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    val current = user
    if (current == null) {
        mode = Mode.CHOOSE
        LoginScreen()
        return
    }
    BackHandler(enabled = mode != Mode.CHOOSE) { mode = Mode.CHOOSE }
    when (mode) {
        Mode.CHOOSE -> ModeScreen(
            email = current.email.orEmpty(),
            onCamera = { mode = Mode.CAMERA },
            onViewer = { mode = Mode.VIEWER },
            onSignOut = {
                CameraStreamService.stop(context)
                auth.signOut()
            },
        )
        Mode.CAMERA -> CameraScreen(onBack = { mode = Mode.CHOOSE })
        Mode.VIEWER -> ViewerFlow(onBack = { mode = Mode.CHOOSE })
    }
}
