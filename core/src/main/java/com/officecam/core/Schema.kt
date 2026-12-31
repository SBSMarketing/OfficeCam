package com.officecam.core

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException

/** Firestore layout. Must stay in step with firebase/firestore.rules. */
object Schema {
    val db get() = FirebaseFirestore.getInstance()
    val uid get() = FirebaseAuth.getInstance().currentUser?.uid ?: error("Not signed in")

    fun device(deviceId: String) = db.collection("devices").document(deviceId)
    fun viewers(deviceId: String) = device(deviceId).collection("viewers")
    fun sessions(deviceId: String) = device(deviceId).collection("sessions")
    fun pushToken(deviceId: String) = device(deviceId).collection("private").document("push")
    fun pairingCode(code: String) = db.collection("pairingCodes").document(code)
    fun myDevices() = db.collection("users").document(uid).collection("devices")
}

enum class Facing(val wire: String) {
    BACK("back"), FRONT("front");

    fun other() = if (this == BACK) FRONT else BACK

    companion object {
        fun from(value: String?) = entries.firstOrNull { it.wire == value }
    }
}

fun Throwable.isPermissionDenied() =
    this is FirebaseFirestoreException &&
        code == FirebaseFirestoreException.Code.PERMISSION_DENIED

fun Throwable.userMessage(): String =
    if (isPermissionDenied()) "Access denied. Check pairing approval and the Firestore rules."
    else localizedMessage ?: "Something went wrong"
