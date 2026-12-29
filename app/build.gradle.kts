plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    // Change this to your own unique ID before publishing on Google Play.
    namespace = "com.pictrim.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pictrim.app"
        minSdk = 24          // Android 7.0: nearly every phone and tablet in use
        targetSdk = 36       // Android 16: required by Google Play
        versionCode = 2
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            // The APK on GitHub carries the test signature. The Play Store file is signed again
            // with the owner's own key, which must never be put in this repository.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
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

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.webkit:webkit:1.13.0")
}
