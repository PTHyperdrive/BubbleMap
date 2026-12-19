import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.bubblemap"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.bubblemap"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Your own key, from keystore.properties (not in git): storeFile, storePassword, keyAlias, keyPassword.
    // The patched OPPO Bubble app must be signed with the SAME key (patch/build_patched.ps1 reads the same file),
    // because BubbleMap's link service only accepts apps signed like itself.
    val keyProps = Properties().apply {
        val f = rootProject.file("keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }
    val hasKey = keyProps.getProperty("storeFile") != null
    signingConfigs {
        if (hasKey) create("bubblemap") {
            storeFile = rootProject.file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug { if (hasKey) signingConfig = signingConfigs.getByName("bubblemap") }
        release {
            isMinifyEnabled = false
            signingConfig = if (hasKey) signingConfigs.getByName("bubblemap") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { viewBinding = false }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("org.maplibre.gl:android-sdk:11.8.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.12.0")

    // In-app patcher (Magisk-style): dex rewriting, split merge + binary manifest edit, APK signing
    implementation("com.android.tools.smali:smali-dexlib2:3.0.9")
    implementation("io.github.reandroid:ARSCLib:1.3.8")
    implementation("com.android.tools.build:apksig:8.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
