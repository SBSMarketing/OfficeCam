package com.officecam.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.officecam.camera.CameraRepository

/**
 * A push only ever shows a notification. It never opens the camera: a person has to open the
 * app and press Start.
 */
class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        if (FirebaseAuth.getInstance().currentUser == null) return
        val repository = CameraRepository(this)
        repository.deviceId?.let(repository::publishPushToken)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] != "view_request") return
        val manager = NotificationManagerCompat.from(this)
        manager.createNotificationChannel(
            NotificationChannel("requests", "Viewing requests", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, "requests")
            .setSmallIcon(com.officecam.camera.R.drawable.ic_stat_camera)
            .setContentTitle("A paired viewer wants to watch")
            .setContentText("Open OfficeCam and press Start streaming to allow it.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        if (manager.areNotificationsEnabled()) {
            runCatching { manager.notify(2, notification) }
        }
    }
}
