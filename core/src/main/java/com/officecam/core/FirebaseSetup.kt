package com.officecam.core

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import org.json.JSONObject

/**
 * Initialises Firebase from, in order: resources generated from google-services.json at build
 * time, config pasted into the app, or (debug builds) the local Firebase Emulator Suite.
 */
object FirebaseSetup {
    private const val PREFS = "firebase_setup"

    fun initialize(context: Context): Boolean {
        if (FirebaseApp.getApps(context).isNotEmpty()) return true
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val emulatorHost = prefs.getString("emulatorHost", null)
        if (emulatorHost != null && isDebuggable(context)) {
            val options = FirebaseOptions.Builder()
                .setProjectId("demo-officecam")
                .setApplicationId("1:1234567890:android:0123456789abcdef")
                .setApiKey("AIzaSyDemoKeyForLocalEmulatorOnly000000")
                .setGcmSenderId("1234567890")
                .build()
            FirebaseApp.initializeApp(context, options)
            FirebaseAuth.getInstance().useEmulator(emulatorHost, 9099)
            FirebaseFirestore.getInstance().useEmulator(emulatorHost, 8080)
            return true
        }
        prefs.getString("json", null)?.let { json ->
            runCatching { parse(json, context.packageName) }.getOrNull()?.let {
                FirebaseApp.initializeApp(context, it)
                return true
            }
        }
        return FirebaseApp.initializeApp(context) != null
    }

    fun isDebuggable(context: Context) =
        context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0

    /** Parses the contents of google-services.json. Throws with a readable message. */
    private fun parse(json: String, packageName: String): FirebaseOptions {
        val root = JSONObject(json)
        val project = root.getJSONObject("project_info")
        val clients = root.getJSONArray("client")
        val client = (0 until clients.length()).map { clients.getJSONObject(it) }.firstOrNull {
            it.getJSONObject("client_info").getJSONObject("android_client_info")
                .getString("package_name") == packageName
        } ?: throw IllegalArgumentException("No Android app with package $packageName in this file")
        return FirebaseOptions.Builder()
            .setProjectId(project.getString("project_id"))
            .setGcmSenderId(project.getString("project_number"))
            .setApplicationId(client.getJSONObject("client_info").getString("mobilesdk_app_id"))
            .setApiKey(client.getJSONArray("api_key").getJSONObject(0).getString("current_key"))
            .build()
    }

    fun saveJson(context: Context, json: String): Result<Unit> = runCatching {
        parse(json, context.packageName)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .clear().putString("json", json).commit()
        Unit
    }

    fun saveEmulator(context: Context, host: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .clear().putString("emulatorHost", host.trim()).commit()
    }
}
