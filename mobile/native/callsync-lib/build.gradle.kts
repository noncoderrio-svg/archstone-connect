// CRM Call Sync, built into the Archstone Connect app so staff install one app.
// The code is the standalone app's (callsync/ at the top of the repository): there is one copy to maintain.
// Same library settings as the 1.5 app's mobile/android/callsync-lib/build.gradle, so behaviour is unchanged.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Where the shared Call Sync source lives, from this project's root: REPO/mobile/native -> REPO/callsync.
// A space-free build copy at D:\crmapp\native uses D:\callsync, which is the same relative path.
val callSyncSrc = rootDir.resolve("../../callsync/app/src/main").canonicalFile

android {
    namespace = "com.archstone.callsync"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        // What the CRM is told about this phone's call sync (unchanged from app 1.5).
        buildConfigField("String", "VERSION_NAME", "\"2.6-in-crm-app\"")
        buildConfigField("int", "VERSION_CODE", "8")
        buildConfigField("String", "DEFAULT_SERVER", "\"https://crm.pyunoraomkar.com\"")
        // Built into the CRM app: updates come with the CRM app, never the separate Call Sync app.
        buildConfigField("boolean", "IN_CRM_APP", "true")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            java.setSrcDirs(listOf(callSyncSrc.resolve("java")))
            res.setSrcDirs(listOf(callSyncSrc.resolve("res"), file("res")))
            // Its own manifest: no launcher icon, no app-wide settings (the CRM app owns those).
            manifest.srcFile("AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
}
