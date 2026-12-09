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
        versionCode = 3
        versionName = "0.3"
    }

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
