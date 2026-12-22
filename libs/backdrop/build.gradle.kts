import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// 本地 fork 自 io.github.kyant0:backdrop 2.0.1(Apache-2.0,见 NOTICE),
// 目的:高光/阴影/内阴影层"参数未变跳过 record"等内部性能优化 + HighlightStyle.Ambient 加 angle 参数
// + AmbientHighlightShaderString 背光侧改全透明;上游升级需手工合并。
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.kyant.backdrop"
    compileSdk = libs.versions.compileSdk.get().toInt()
    // ⚠️ 必须跟 app 一样带上 minor：只给 `compileSdk = 37` 时编译目标是 android-37.0，
    // 而 Compose 1.13.0 的 foundation-layout 要求依赖方至少编译到 37.1，
    // `assembleRelease` 会在 `:libs:backdrop:checkReleaseAarMetadata` 直接失败。
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation("androidx.compose.ui:ui-graphics")
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.annotation)
    compileOnly("org.jetbrains:annotations:26.1.0")
    implementation(libs.kyant.shapes)
}
