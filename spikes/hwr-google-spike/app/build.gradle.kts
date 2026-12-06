plugins {
    id("com.android.application")
}

android {
    namespace = "com.feelime.hwrspike"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.feelime.hwrspike"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "spike"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug").apply {
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Google 的 .so 在 jniLibs/arm64-v8a（不入库，见 README / fetch-libs.sh）。
    // legacy packaging：让 .so 解压到 nativeLibraryDir，行为贴近原版安装方式。
    packaging { jniLibs { useLegacyPackaging = true } }
}
