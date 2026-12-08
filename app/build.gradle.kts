plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

private val stableSigningStore = System.getenv("ANDROID_SIGNING_KEYSTORE")
private val stableSigningPassword = System.getenv("ANDROID_SIGNING_PASSWORD")
private val stableSigningAlias = System.getenv("ANDROID_SIGNING_KEY_ALIAS") ?: "animeon-afk"
private val workflowRunNumber = System.getenv("ANDROID_VERSION_CODE")?.toIntOrNull()
private val apkVersionCode = (workflowRunNumber ?: 2).coerceAtLeast(2)
private val apkVersionName = workflowRunNumber?.let { "1.1.$it" } ?: "1.1.0"

android {
    namespace = "co.animeon.afk"
    compileSdk = 35

    defaultConfig {
        applicationId = "co.animeon.afk"
        minSdk = 23
        targetSdk = 35
        versionCode = apkVersionCode
        versionName = apkVersionName
    }

    signingConfigs {
        if (stableSigningStore != null && stableSigningPassword != null) {
            create("stable") {
                storeFile = file(stableSigningStore)
                storePassword = stableSigningPassword
                keyAlias = stableSigningAlias
                keyPassword = stableSigningPassword
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (stableSigningStore != null && stableSigningPassword != null) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
}
