plugins {
    id("com.android.application") version "8.7.2"
    id("org.jetbrains.kotlin.android") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}

android {
    namespace = "com.vinyas.irenocam"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ss.android.ugc.aweme"
        minSdk = 28
        targetSdk = 35
        versionCode = 103
        versionName = "1.3.0"
        vectorDrawables.useSupportLibrary = true
    }

    flavorDimensions += "halUnlock"
    productFlavors {
        create("aweme") {
            dimension = "halUnlock"
            // Oppo/OnePlus/Realme ColorOS #1 telephoto & periscope whitelist ID
            applicationId = "com.ss.android.ugc.aweme"
        }
        create("meitu") {
            dimension = "halUnlock"
            // ColorOS #2 telephoto & periscope whitelist ID
            applicationId = "com.meitu.meiyancamera"
        }
        create("snapcam") {
            dimension = "halUnlock"
            // Qualcomm Snapdragon camera whitelist ID
            applicationId = "org.codeaurora.snapcam"
        }
    }

    val keystorePath = System.getenv("KEYSTORE_FILE")
    val keystorePass = System.getenv("KEYSTORE_PASSWORD")
    val keyAliasEnv = System.getenv("KEY_ALIAS")
    val keyPassEnv = System.getenv("KEY_PASSWORD")
    val hasEnvSigning = !keystorePath.isNullOrBlank() &&
        !keystorePass.isNullOrBlank() &&
        !keyAliasEnv.isNullOrBlank() &&
        !keyPassEnv.isNullOrBlank() &&
        file(keystorePath).exists()

    signingConfigs {
        if (hasEnvSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePass
                keyAlias = keyAliasEnv
                keyPassword = keyPassEnv
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasEnvSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
