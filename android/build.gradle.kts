// AGP 9 has built-in Kotlin support, so the org.jetbrains.kotlin.android plugin is NOT applied.
// The Compose compiler plugin version must match the Kotlin version AGP uses (2.2.10 for AGP 9.0.x).
plugins {
    id("com.android.application") version "9.0.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
