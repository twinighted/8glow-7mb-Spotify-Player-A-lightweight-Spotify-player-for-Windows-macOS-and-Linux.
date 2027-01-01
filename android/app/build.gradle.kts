import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.twinighted.rustifymobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.twinighted.rustifymobile"
        minSdk = 33
        targetSdk = 36
        versionCode = 20702
        versionName = "0.2.7.2"
        androidResources {
            localeFilters += listOf("en")
        }
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("rustify-mobile.keystore")
            storePassword = "rustify-mobile"
            keyAlias = "rustify-mobile"
            keyPassword = "rustify-mobile"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf("META-INF/**", "**/*.kotlin_metadata", "**/*.kotlin_module")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-jvm-default=no-compatibility")
    }
}

// The official Discord Social SDK wrapper jar and the WebRTC helper classes
// from the same official AAR (libwebrtc.jar; JNI_OnLoad looks them up). Its
// native arm64 library lives in src/main/jniLibs/arm64-v8a/libdiscord_partner_sdk.so.
// No other third-party libraries are used.
dependencies {
    implementation(files("libs/discord_partner_sdk.jar"))
    implementation(files("libs/libwebrtc.jar"))
}
