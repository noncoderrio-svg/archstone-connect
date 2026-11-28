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
        versionCode = 2
        versionName = "2.0"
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
    // Only for the checks in src/test, which run on this laptop. Not part of the app.
    testImplementation("junit:junit:4.13.2")
}
