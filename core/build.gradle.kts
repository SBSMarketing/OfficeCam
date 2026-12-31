import java.util.Properties

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.officecam.core"
    compileSdk = 35
    defaultConfig { minSdk = 26 }

    // Optional TURN relay, set in local.properties (turn.url, turn.username, turn.password).
    val local = Properties().apply {
        val f = rootProject.file("local.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    defaultConfig {
        listOf("turn.url", "turn.username", "turn.password").forEach { key ->
            val value = local.getProperty(key, "").replace("\\", "\\\\").replace("\"", "\\\"")
            buildConfigField("String", key.uppercase().replace(".", "_"), "\"$value\"")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    api(libs.compose.icons)
    api(libs.activity.compose)
    api(libs.lifecycle.runtime.compose)
    api(libs.core.ktx)
    api(platform(libs.firebase.bom))
    api(libs.firebase.auth)
    api(libs.firebase.firestore)
    api(libs.firebase.messaging)
    api(libs.coroutines.android)
    api(libs.coroutines.play.services)
    api(libs.webrtc)
    testImplementation(libs.junit)
}
