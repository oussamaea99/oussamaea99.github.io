plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.oussama.arbrowser"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.oussama.arbrowser"
        minSdk = 26
        targetSdk = 34
        versionCode = 13
        versionName = "2.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }   // phones only: smaller app
    }

    androidResources { noCompress += "task" }   // the hand model is read straight from the app file

    // One fixed key so each new build installs over the previous one.
    signingConfigs {
        create("fixed") {
            storeFile = file("fixed.keystore")
            storePassword = "arbrowser"
            keyAlias = "arbrowser"
            keyPassword = "arbrowser"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
}
