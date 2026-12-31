package com.officecam.camera

import android.content.Context
import android.os.Build
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.officecam.core.PairingCode
import com.officecam.core.Schema
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.Date

data class ViewerEntry(val uid: String, val email: String, val approved: Boolean)

/** Camera-device side of the Firestore model. */
class CameraRepository(private val context: Context) {
    private val prefs = context.getSharedPreferences("camera_device", Context.MODE_PRIVATE)
    private fun key() = "deviceId_${Schema.uid}"

    val deviceId: String? get() = prefs.getString(key(), null)
    val defaultName: String get() = "${Build.MANUFACTURER} ${Build.MODEL}".take(40)

    /** Creates this phone's device record, owned by the signed-in account. */
    suspend fun register(name: String): String = withTimeout(20_000) {
        val ref = Schema.db.collection("devices").document()
        ref.set(
            mapOf(
                "ownerUid" to Schema.uid,
                "name" to name.trim().take(40).ifBlank { defaultName },
                "streaming" to false,
                "facing" to "back",
                "createdAt" to FieldValue.serverTimestamp(),
                "lastSeen" to FieldValue.serverTimestamp(),
            )
        ).await()
        prefs.edit().putString(key(), ref.id).commit()
        publishPushToken(ref.id)
        ref.id
    }

    fun forget() = prefs.edit().remove(key()).apply()

    /** Stores the FCM token where only the owner (and Cloud Functions) can read it. */
    fun publishPushToken(deviceId: String) {
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
            if (FirebaseAuth.getInstance().currentUser != null) {
                Schema.pushToken(deviceId).set(mapOf("token" to token), SetOptions.merge())
            }
        }
    }

    suspend fun createPairingCode(deviceId: String, deviceName: String): String =
        withTimeout(20_000) {
            val previous = prefs.getString("code", null)
            if (previous != null) runCatching { Schema.pairingCode(previous).delete().await() }
            val code = PairingCode.generate()
            // Slightly under the 15 minute ceiling in the rules, to tolerate clock skew.
            val expires = Timestamp(Date(System.currentTimeMillis() + PairingCode.TTL_MILLIS))
            Schema.pairingCode(code).set(
                mapOf(
                    "deviceId" to deviceId,
                    "deviceName" to deviceName,
                    "ownerUid" to Schema.uid,
                    "expiresAt" to expires,
                    "claimedBy" to null,
                )
            ).await()
            prefs.edit().putString("code", code).apply()
            code
        }

    fun approve(deviceId: String, viewerUid: String) =
        Schema.viewers(deviceId).document(viewerUid).update("status", "approved")

    fun revoke(deviceId: String, viewerUid: String) =
        Schema.viewers(deviceId).document(viewerUid).delete()
}
