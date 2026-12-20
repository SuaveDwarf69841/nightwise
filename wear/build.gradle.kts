plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The watch app shares the phone app's version, so a version bump in app/build.gradle.kts covers both.
val phoneGradle = rootProject.file("app/build.gradle.kts").readText()
val phoneCode = Regex("""versionCode\s*=\s*(\d+)""").find(phoneGradle)!!.groupValues[1].toInt()
val phoneName = Regex("""versionName\s*=\s*"([^"]+)"""").find(phoneGradle)!!.groupValues[1]

android {
    namespace = "com.nightwise.wear"
    compileSdk = 36
    defaultConfig {
        // Must match the phone app: the Wearable Data Layer only connects apps with the same package name and key.
        applicationId = "com.nightwise.app"
        minSdk = 30
        targetSdk = 36
        versionCode = phoneCode
        versionName = phoneName
    }
    // Signed with the same upload key as the phone app (from the same environment variables).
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
        debug { signingConfigs.findByName("upload")?.let { signingConfig = it } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfigs.findByName("upload")?.let { signingConfig = it }
        }
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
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
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}
