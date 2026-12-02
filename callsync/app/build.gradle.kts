import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.archstone.callsync"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.archstone.callsync"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "2.5"
        // The CRM address staff sign in to. They can change it on the sign-in screen.
        buildConfigField("String", "DEFAULT_SERVER", "\"https://crm.pyunoraomkar.com\"")
        // The separate app. Inside the CRM app (mobile/android/callsync-lib) this is true and updates come with the CRM app.
        buildConfigField("boolean", "IN_CRM_APP", "false")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    signingConfigs {
        // Release key: read from a properties file kept OUTSIDE the repo (see README, "Signing key").
        // Path comes from CALLSYNC_KEYSTORE_PROPS, else D:/AndroidDev/keys/keystore.properties.
        // If that file is missing the build falls back to the debug key and says so loudly.
        create("release") {
            val propsPath = System.getenv("CALLSYNC_KEYSTORE_PROPS") ?: "D:/AndroidDev/keys/keystore.properties"
            val propsFile = file(propsPath)
            if (propsFile.exists()) {
                val props = Properties()
                propsFile.inputStream().use { props.load(it) }
                storeFile = file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            } else {
                logger.warn("WARNING: release key file not found at $propsPath. Signing with the DEBUG key. Phones with a properly signed app will not accept this APK as an update.")
                initWith(getByName("debug"))
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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
    // Only for the checks in src/test, which run on this laptop. Not part of the app.
    testImplementation("junit:junit:4.13.2")
}
