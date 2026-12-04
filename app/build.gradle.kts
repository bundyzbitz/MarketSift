plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.leith.marketsift"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.leith.marketsift"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Signed with the debug key so the APK installs straight onto your phone.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        // don't let lint warnings stop the APK being built
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// No libraries: the app only uses what ships with Android.
dependencies {}
