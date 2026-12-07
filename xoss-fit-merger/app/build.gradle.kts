plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yingsheng.hayloufun.hr"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.yingsheng.hayloufun.hr"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "4.0.1"
    }

    signingConfigs {
        getByName("debug") {
            val repoKeystore = listOf(
                file("../../keystore/debug.keystore"),
                file("../../../keystore/debug.keystore")
            ).firstOrNull { it.exists() }
            if (repoKeystore != null) {
                storeFile = repoKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            java.srcDirs("src/main/java", "../src")
            res.srcDirs("src/main/res", "../res")
        }
        getByName("test") {
            java.srcDirs("src/test/java", "../test")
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
    // Lean dependency set: Health Connect client + Coroutines for suspend HC APIs + Activity Result API.
    // Built-in Android SQLiteOpenHelper + LiquidGlass Canvas UI (no Room, no KSP, no WorkManager bloat).
    implementation("androidx.health.connect:connect-client:1.1.0-alpha11")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
}
