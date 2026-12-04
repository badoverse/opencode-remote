plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "space.badoverse.opencode"
    compileSdk = 35

    defaultConfig {
        applicationId = "space.badoverse.opencode"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.2.6"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
