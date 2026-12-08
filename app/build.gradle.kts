import java.util.Properties

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Release signing credentials live in local.properties (gitignored):
//   noticlaw.release.storeFile / storePassword / keyAlias / keyPassword
// When absent, release builds stay unsigned; debug builds always use the
// automatic debug keystore.
val signingProperties = Properties().apply {
    val propertiesFile = rootProject.file("local.properties")
    if (propertiesFile.exists()) {
        propertiesFile.inputStream().use { load(it) }
    }
}
val releaseStoreFilePath: String? = signingProperties.getProperty("noticlaw.release.storeFile")
val enableAbiSplits: Boolean = providers.gradleProperty("noticlaw.abiSplits").orNull == "true"

android {
    namespace = "dev.ian.noticlaw"
    compileSdk {
        version = release(36)
    }

    splits {
        abi {
            isEnable = enableAbiSplits
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    defaultConfig {
        applicationId = "dev.ian.noticlaw"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("dev") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"dev\"")
            buildConfigField("boolean", "REMOTE_AI_ENABLED", "true")
            buildConfigField("boolean", "SMS_BROADCAST_ENABLED", "true")
            buildConfigField("boolean", "TELEMETRY_ENABLED", "false")
        }
        create("oss") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"oss\"")
            buildConfigField("boolean", "REMOTE_AI_ENABLED", "false")
            buildConfigField("boolean", "SMS_BROADCAST_ENABLED", "false")
            buildConfigField("boolean", "TELEMETRY_ENABLED", "false")
        }
    }

    signingConfigs {
        if (releaseStoreFilePath != null) {
            create("noticlawRelease") {
                storeFile = file(releaseStoreFilePath)
                storePassword = signingProperties.getProperty("noticlaw.release.storePassword")
                keyAlias = signingProperties.getProperty("noticlaw.release.keyAlias")
                keyPassword = signingProperties.getProperty("noticlaw.release.keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Applies to every flavor's release variant; flavors do not override
            // signing configs, so dev/oss releases share one identity.
            if (releaseStoreFilePath != null) {
                signingConfig = signingConfigs.getByName("noticlawRelease")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Core Android
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Compose
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.animation)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // Logging
    implementation(libs.timber)

    // Navigation Compose
    implementation(libs.navigation.compose)

    // Conditional forwarding
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)

    // On-device language model runtime
    implementation(libs.litertlm.android)

    // Testing
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}