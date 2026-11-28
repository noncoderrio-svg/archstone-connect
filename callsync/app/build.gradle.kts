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
        versionCode = 1
        versionName = "1.0"
        // The CRM address staff sign in to. They can change it on the sign-in screen.
        buildConfigField("String", "DEFAULT_SERVER", "\"https://crm.pyunoraomkar.com\"")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key until you create your own release key. See callsync/README.md.
            signingConfig = signingConfigs.getByName("debug")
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
    implementation("androidx.documentfile:documentfile:1.1.0")
}
