plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// Every build (local or CI) is signed with the same committed key, so new APKs
// always install over older ones.
android {
    namespace = "com.ringme"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.ringme"
        minSdk = 26
        targetSdk = 34
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("versionName") as String?)?.removePrefix("v") ?: "1.0"
    }
    signingConfigs {
        create("shared") {
            storeFile = rootProject.file("keystore/ringme.jks")
            storePassword = "android"
            keyAlias = "ringme"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("shared") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
