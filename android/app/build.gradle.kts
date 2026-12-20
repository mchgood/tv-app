plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

// 默认仅注入无害占位地址，禁止在仓库或默认构建中硬编码真实直播源或凭据
val configuredDefaultConfigUrl =
    (findProperty("hometvConfigUrl") as String?)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: "https://demo.invalid/config.json"

fun escapeForBuildConfig(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "com.hometv.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.hometv.app"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-p2"

        buildConfigField(
            "String",
            "DEFAULT_CONFIG_URL",
            "\"${escapeForBuildConfig(configuredDefaultConfigUrl)}\"",
        )
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    // Kotlin 与异步
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // AndroidX 基础与架构
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)

    // Media3 ExoPlayer 播放内核
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)

    // 网络与序列化（Retrofit / Room 保留在 libs.versions.toml 供 P3/P4 阶段按需启用）
    implementation(libs.okhttp)

    // 存储与图片
    implementation(libs.datastore.preferences)
    implementation(libs.coil)
    // 轻量纯矩阵二维码编码（仅 core，无相机或重型 UI 依赖）
    implementation(libs.zxing.core)

    // 单元测试
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.arch.core.testing)
}
