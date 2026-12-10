plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.a07.desktop"
    compileSdk = 34

    defaultConfig {
        // 默认包名。要让原厂巡航栏生效，包名必须落在 SystemUI 的
        // PackageListUtils.preInstalled 白名单里，用 -PappId=xxx 切换。
        applicationId = (project.findProperty("appId") as String?) ?: "com.a07.desktop"
        minSdk = 29
        targetSdk = 32
        versionCode = 215
        versionName = "0.29.6"
    }

    val localKeystore = rootProject.file("keys/a07-debug.keystore")
    val localSigning = if (localKeystore.isFile) {
        signingConfigs.create("a07") {
            storeFile = localKeystore
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    } else {
        null
    }
    signingConfigs.getByName("debug").let { defaultDebugSigning ->
        buildTypes {
            debug {
                signingConfig = localSigning ?: defaultDebugSigning
            }
            release {
                isMinifyEnabled = false
                signingConfig = localSigning ?: defaultDebugSigning
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        viewBinding = false
        aidl = true
    }
}

dependencies {
    // 悬浮窗方案：卡内不再自绘地图，也就没有高德 SDK 依赖。
    // 曾经的两个 aar（amap-navi / amap-search-slim）已移到 backup-20261206-nomap/libs。
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar", "*.aar"))))
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    // 后续接入 CarActivityView 时打开：
    // compileOnly(files("libs/android.car.jar"))
}
