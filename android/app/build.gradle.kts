import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * Release signing key, never in git: CI passes it in environment variables (GitHub Secrets),
 * a local build reads ~/.pocketdeck-release/keystore.properties. Without either, release builds
 * fall back to the debug key (fine for trying things out, not for publishing).
 */
val releaseSigning: Map<String, String>? = run {
    val env = System.getenv()
    if (!env["POCKETDECK_KEYSTORE"].isNullOrBlank()) {
        mapOf(
            "storeFile" to env.getValue("POCKETDECK_KEYSTORE"),
            "storePassword" to env["POCKETDECK_STORE_PASSWORD"].orEmpty(),
            "keyAlias" to env["POCKETDECK_KEY_ALIAS"].orEmpty(),
            "keyPassword" to env["POCKETDECK_KEY_PASSWORD"].orEmpty(),
        )
    } else {
        val f = File(System.getProperty("user.home"), ".pocketdeck-release/keystore.properties")
        if (!f.isFile) null else Properties().apply { f.inputStream().use { load(it) } }
            .let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
    }
}

android {
    namespace = "io.github.qdimap0.pocketdeck"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.qdimap0.pocketdeck"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.1"
    }

    signingConfigs {
        releaseSigning?.let { k ->
            create("release") {
                storeFile = file(k.getValue("storeFile"))
                storePassword = k["storePassword"]
                keyAlias = k["keyAlias"]
                keyPassword = k["keyPassword"]
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // WebSocket link to the PC agent (desk screen).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Liquid-glass backdrop blur for desk tiles (RenderEffect on Android 12+).
    implementation("dev.chrisbanes.haze:haze:1.6.10")
    // QR pairing with the PC: Google code scanner UI, no camera permission needed.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    testImplementation("junit:junit:4.13.2")
}
