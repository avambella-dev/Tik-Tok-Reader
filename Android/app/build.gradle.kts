plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.myclivebot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tiktokreader"
        minSdk = 26
        targetSdk = 35
        versionCode = 41
        versionName = "0.13.24"
    }

    signingConfigs {
        create("release") {
            storeFile = System.getenv("ANDROID_KEYSTORE_PATH")?.let { file(it) }
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("ANDROID_KEY_ALIAS")
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("debug") {
            // Install debug builds alongside the signed production app.
            applicationIdSuffix = ".debug"
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }

    // Piper and sherpa-onnx both bundle ONNX Runtime's shared library.
    // Package one copy to avoid duplicate JNI entries during APK merging.
    packaging {
        jniLibs {
            pickFirsts += "**/libonnxruntime.so"
        }
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Android-native HTTPS and WebSocket transport; no JVM-only TikTok client.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.27.1")

    // WebSocket bridge hosted locally inside this APK.
    implementation("org.java-websocket:Java-WebSocket:1.5.5")

    // Offline neural Piper engine; native dependencies are prepared by CI.
    implementation("dev.ihorshevchuk.piper:piper-engine")
    // Offline multilingual neural TTS provider (Supertonic 3 through sherpa-onnx).
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.1")
    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
