plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The signing key is never in this repository. Without it, a release build is
// left unsigned.
val keyFile: String? = System.getenv("APP_KEY_FILE")

android {
    namespace = "app.messageapp"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "app.messageapp"
        minSdk = 33
        targetSdk = 36
        versionCode = (findProperty("testVersion") as String?)?.toInt() ?: 14
        versionName = "0.14"
        // The folder with update.json and the app file of the latest version.
        buildConfigField(
            "String", "UPDATE_URL",
            "\"${findProperty("updateUrl") ?: "https://raw.githubusercontent.com/HenrikOrganiser/MessageApp/HEAD/release/"}\"",
        )
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (keyFile != null) create("release") {
            storeFile = file(keyFile)
            storePassword = System.getenv("APP_KEY_PASSWORD")
            keyAlias = "app"
            keyPassword = System.getenv("APP_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += (findProperty("abi") as String? ?: "arm64-v8a") }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { localeFilters += listOf("en-rGB") }
    // The list of libraries would otherwise be added in encrypted form for Google Play.
    dependenciesInfo { includeInApk = false }
    lint {
        warningsAsErrors = false
        // About FragmentActivity, which this app does not use. An old version comes with Firebase.
        disable += "InvalidFragmentVersionForActivityResult"
        // The app has one language, so its texts are written where they are used.
        disable += listOf("HardcodedText", "GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

dependencies {
    implementation(files("libs/core.aar"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.zxing:core:3.6.0")
    implementation("net.zetetic:sqlcipher-android:4.22.0@aar")
    implementation("androidx.sqlite:sqlite:2.7.1")
    implementation("com.google.firebase:firebase-messaging:26.0.3")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
