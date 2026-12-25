plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "calmroute.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "calmroute.app"
        minSdk = 30
        targetSdk = 35
        val build = System.getenv("BUILD_NUMBER")?.toInt() ?: 1
        versionCode = build
        versionName = "0.1.$build"
    }
    // CI supplies a permanent key. Without one, sign with the local debug key so the APK still installs.
    val keystore = System.getenv("KEYSTORE_FILE")
    if (keystore != null) signingConfigs.create("release") {
        storeFile = file(keystore)
        storePassword = System.getenv("KEYSTORE_PASSWORD")
        keyAlias = "calmroute"
        keyPassword = System.getenv("KEYSTORE_PASSWORD")
    }
    buildTypes {
        release { signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { implementation(project(":router")) }
