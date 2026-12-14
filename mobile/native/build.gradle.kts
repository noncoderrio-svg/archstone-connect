// Archstone Connect 2.0, the native Android app. Same Kotlin and Android Gradle plugin versions as call sync (known-good pair).
plugins {
    id("com.android.application") version "8.13.0" apply false
    id("com.android.library") version "8.13.0" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.20" apply false
    // Screenshot tests (Robolectric, on the JVM): ./gradlew recordRoborazziDebug writes app/screenshots/*.png
    id("io.github.takahirom.roborazzi") version "1.82.0" apply false
}
