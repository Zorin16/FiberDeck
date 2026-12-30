plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Stable release signing for OTA updates (same pattern as TapeDeck): CI decodes
// one long-lived keystore from repository secrets and passes it in via
// environment variables. Nothing secret lives in this repo. When KEYSTORE_PATH
// is unset (local builds), release stays unsigned and debug builds keep
// working exactly as before. The keystore itself is created in Batch 5.
val keystorePath: String? = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

android {
    namespace = "app.fiberdeck"
    // Local toolchain ships android-36/37 platforms only; target stays 35.
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "app.fiberdeck"
        minSdk = 26
        targetSdk = 35
        versionCode = 22
        versionName = "2.2.0"
    }

    signingConfigs {
        create("release") {
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
                storeType = "pkcs12"
            }
        }
    }

    buildTypes {
        release {
            if (keystorePath != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            // No reflection-based libraries are used, so shrinking is safe
            // and keeps the APK small on low-resource phones.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        // OTA updater (Batch 4) compares BuildConfig.VERSION_NAME with the
        // latest GitHub Release tag (v<versionName>).
        buildConfig = true
    }
    lint {
        // Local toolchain only: AGP 8.10 lint crashes parsing the local
        // SDK's "android-37.2" platform directory. CI keeps lint vital on.
        checkReleaseBuilds = System.getenv("FIBERDECK_SKIP_LINT_VITAL") != "1"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Wi-Fi QR codes (Batch 3). Core only; R8 strips all but the QR
    // writer path, keeping the release APK small.
    implementation("com.google.zxing:core:3.5.3")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
