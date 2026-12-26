plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("io.github.takahirom.roborazzi")
}

// The CRM this app talks to. Production by default (the shipped APK is the debug build, signed with the machine's
// debug key exactly like app 1.5). For the local sandbox in the emulator: -Parchstone.server=http://10.0.2.2:4100
val crmServer = (findProperty("archstone.server") as String?)?.trimEnd('/') ?: "https://crm.pyunoraomkar.com"

android {
    namespace = "com.archstone.connect"
    compileSdk = 36

    defaultConfig {
        // Same id as the Capacitor app 1.5, so 2.0 installs over it.
        applicationId = "com.archstone.connect"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "3.2"
        buildConfigField("String", "CRM_SERVER", "\"$crmServer\"")
        buildConfigField("String", "PRODUCTION_SERVER", "\"https://crm.pyunoraomkar.com\"")
        // Plain HTTP only for a local sandbox build (-Parchstone.server=http://...); the normal APK allows none.
        manifestPlaceholders["cleartext"] = crmServer.startsWith("http://").toString()
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric screenshot tests need the app's resources (fonts, drawables, theme).
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.maxHeapSize = "3g" }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/9/previous-compilation-data.bin")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":callsync"))

    val composeBom = platform("androidx.compose:compose-bom:2025.09.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-process:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    // Follow-up alarms sync every 15 min (alerts); same version as the call sync module.
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // Saved login through the phone's password manager (Credential Manager); the app never stores the password.
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-sse:4.12.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation("com.google.firebase:firebase-messaging:24.1.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // Screenshot tests: every main screen with fake data, light and dark, recorded into app/screenshots/.
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.82.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-junit-rule:1.82.0")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.ext:junit:1.3.0")
    // No ui-test-manifest: the shipped APK is the debug build, and it would add an exported test activity to it.
    // The screenshot tests register their host activity with Robolectric instead.
}

roborazzi {
    outputDir.set(file("screenshots"))
}
