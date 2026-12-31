package com.officecam.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.google.firebase.auth.FirebaseAuth
import com.officecam.core.CamColors
import com.officecam.core.DashCard
import com.officecam.core.FirebaseSetup
import com.officecam.core.ScreenColumn

@Composable
fun LoginScreen() {
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun submit(create: Boolean) {
        busy = true
        message = null
        val auth = FirebaseAuth.getInstance()
        val task = if (create) auth.createUserWithEmailAndPassword(email.trim(), password)
        else auth.signInWithEmailAndPassword(email.trim(), password)
        task.addOnCompleteListener {
            busy = false
            message = it.exception?.localizedMessage
        }
    }
    val ready = !busy && email.isNotBlank() && password.length >= 6

    ScreenColumn("OfficeCam") {
        Text("Remote CCTV for devices you are authorized to use.", color = CamColors.muted)
        DashCard {
            Text("Secure sign in", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(password, { password = it }, label = { Text("Password (6+ characters)") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Button(onClick = { submit(false) }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "Please wait…" else "Sign in")
            }
            OutlinedButton(onClick = { submit(true) }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                Text("Create account")
            }
            TextButton(onClick = {
                if (email.isBlank()) message = "Enter your email first"
                else FirebaseAuth.getInstance().sendPasswordResetEmail(email.trim())
                    .addOnCompleteListener { message = it.exception?.localizedMessage ?: "Reset email sent" }
            }) { Text("Forgot password") }
            message?.let { Text(it, color = CamColors.warn) }
        }
    }
}

@Composable
fun ModeScreen(email: String, onCamera: () -> Unit, onViewer: () -> Unit, onSignOut: () -> Unit) {
    ScreenColumn("OfficeCam") {
        Text("Signed in as $email", color = CamColors.muted)
        DashCard {
            Text("Camera device", style = MaterialTheme.typography.titleLarge)
            Text("Use this phone as a CCTV camera. It streams only while you have it switched on.")
            Button(onClick = onCamera) { Text("Open camera mode") }
        }
        DashCard {
            Text("Remote viewer", style = MaterialTheme.typography.titleLarge)
            Text("Watch cameras you have been paired with and approved for.")
            Button(onClick = onViewer) { Text("Open viewer mode") }
        }
        TextButton(onClick = onSignOut) { Text("Sign out") }
    }
}

/** Shown when the APK was built without google-services.json and none has been pasted yet. */
@Composable
fun SetupScreen() {
    val context = LocalContext.current
    var json by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("10.0.2.2") }
    var message by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }

    ScreenColumn("Connect Firebase") {
        if (saved) {
            Text("Saved. Close the app and open it again.", color = CamColors.ok)
            Button(onClick = { android.os.Process.killProcess(android.os.Process.myPid()) }) { Text("Close app") }
            return@ScreenColumn
        }
        DashCard {
            Text("Paste the contents of google-services.json for the Android app com.officecam.app. See README.md.")
            OutlinedTextField(json, { json = it }, label = { Text("google-services.json") },
                minLines = 4, maxLines = 8, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                FirebaseSetup.saveJson(context, json)
                    .onSuccess { saved = true }
                    .onFailure { message = "Invalid file: ${it.message}" }
            }, enabled = json.isNotBlank()) { Text("Save") }
            message?.let { Text(it, color = CamColors.warn) }
        }
        if (FirebaseSetup.isDebuggable(context)) DashCard {
            Text("Developer: local Firebase Emulator Suite", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { FirebaseSetup.saveEmulator(context, host); saved = true },
                enabled = host.isNotBlank()) { Text("Use local emulator") }
        }
    }
}
