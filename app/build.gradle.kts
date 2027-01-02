plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.neon.launcher"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.neon.launcher"
        minSdk = 30
        targetSdk = 34
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1
        versionName = "2.0"
        ndk { abiFilters += "arm64-v8a" }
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
    // Reconoce la palabra «Jarvis» sin internet.
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    // Saca el texto de los PDF.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // Motor de Google para modelos de lenguaje dentro del teléfono.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
}
