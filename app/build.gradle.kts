plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.chi828.callrec"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.chi828.callrec"
        minSdk = 31
        targetSdk = 34
        versionCode = 21
        versionName = "1.3.10"
    }

    // 簽章金鑰不放在 repo 裡：GitHub Actions 從 Secrets 還原 app/chi828-release.jks，密碼放在 KS_PASS
    val ksFile = file("chi828-release.jks")
    val ksPass = System.getenv("KS_PASS") ?: ""
    val hasKey = ksFile.exists() && ksPass.isNotEmpty()

    signingConfigs {
        create("release") {
            if (hasKey) {
                storeFile = ksFile
                storePassword = ksPass
                keyAlias = "chi828"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    buildFeatures { buildConfig = true }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // 耳機通話錄對方聲音（實驗）用
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
