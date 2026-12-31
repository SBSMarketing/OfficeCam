package com.officecam.viewer

import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import com.officecam.core.Schema
import com.officecam.core.isPermissionDenied
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

data class PairedDevice(val id: String, val name: String)

class ViewerRepository {
    /** Redeems a single-use code. The camera owner must still approve before video is possible. */
    suspend fun pair(code: String): PairedDevice = withTimeout(20_000) {
        val codeRef = Schema.pairingCode(code)
        val snapshot = codeRef.get(Source.SERVER).await()
        require(snapshot.exists()) { "Unknown pairing code" }
        val expires = snapshot.getTimestamp("expiresAt")
        require(expires != null && expires > Timestamp.now()) { "This pairing code has expired" }

        val device = PairedDevice(
            snapshot.getString("deviceId")!!,
            snapshot.getString("deviceName") ?: "Camera",
        )
        val mine = Schema.viewers(device.id).document(Schema.uid)
        val shortcut = Schema.myDevices().document(device.id)
        if (mine.get(Source.SERVER).await().exists()) {
            shortcut.set(mapOf("name" to device.name)).await()
            return@withTimeout device
        }
        require(snapshot.getString("claimedBy") == null) { "This pairing code was already used" }

        val batch = Schema.db.batch()
        batch.update(codeRef, "claimedBy", Schema.uid)
        batch.set(
            mine,
            mapOf(
                "viewerUid" to Schema.uid,
                "viewerEmail" to FirebaseAuth.getInstance().currentUser?.email.orEmpty(),
                "status" to "pending",
                "pairingCode" to code,
                "createdAt" to FieldValue.serverTimestamp(),
            ),
        )
        batch.set(shortcut, mapOf("name" to device.name))
        try {
            batch.commit().await()
        } catch (e: Exception) {
            if (e.isPermissionDenied()) error("Pairing was rejected. Generate a new code and retry.")
            throw e
        }
        device
    }

    fun unpair(deviceId: String) {
        Schema.viewers(deviceId).document(Schema.uid).delete()
        Schema.myDevices().document(deviceId).delete()
    }
}
