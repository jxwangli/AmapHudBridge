plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.amaphud.bridge"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.amaphud.bridge"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // 双包：full = 车机采集/一体（Android 8+）；disp5 = 车萝卜等老安卓 5 系 HUD 显示端专用
    flavorDimensions += "device"
    productFlavors {
        create("full") {
            dimension = "device"
            minSdk = 26
        }
        create("disp5") {
            dimension = "device"
            minSdk = 21
            applicationIdSuffix = ".disp5"
            versionNameSuffix = "-disp5"
        }
    }

    buildTypes {
        release {
            // R8 压缩 + 资源收缩：full/disp5 双包共同瘦身
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
