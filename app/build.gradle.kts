plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nightwise.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.nightwise.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 68
        versionName = "1.4.3"
    }
    // Release signing: the upload key comes from environment variables (set as GitHub secrets by the workflow).
    // Without them the release build is left unsigned and the debug build still works.
    val ksFile = System.getenv("NW_KEYSTORE_FILE")
    signingConfigs {
        if (ksFile != null && file(ksFile).exists()) {
            create("upload") {
                storeFile = file(ksFile)
                storePassword = System.getenv("NW_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NW_KEY_ALIAS")
                keyPassword = System.getenv("NW_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        // The test build is signed with the same key when it's available, so either APK updates the other.
        debug { signingConfigs.findByName("upload")?.let { signingConfig = it } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("upload")?.let { signingConfig = it }
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.health.connect:connect-client:1.1.0")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}
