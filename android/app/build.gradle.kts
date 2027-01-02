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
        versionCode = 20907
        versionName = "0.2.9.7 Spyware"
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

// No third-party JAR dependencies. Discord sign-in and Rich Presence are
// implemented in Kotlin in the main process.
