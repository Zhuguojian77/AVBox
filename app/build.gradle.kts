import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.zpro.avbox"
    // Compose 1.13 的 foundation-layout 要求 compileSdk >= 37.1（本机装的是 37.2）
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "com.zpro.avbox"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 38
        versionName = "1.3.5"
        multiDexEnabled = true
        ndk {
            abiFilters += setOf("arm64-v8a")
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/beans.xml")
        }
    }

    androidResources {
        localeFilters += listOf("en", "zh", "zh-rCN", "b+zh+Hant", "zh-rTW", "zh-rHK")
    }

    sourceSets {
        getByName("main") {
            java.directories += "src/python/java"
        }
    }

    signingConfigs {
        val storeFilePath = project.findProperty("RELEASE_STORE_FILE") as String? ?: ".key/app-release.jks"
        val storeFileResolved = rootProject.file(storeFilePath)
        if (storeFileResolved.exists()) {
            create("release") {
                storeFile = storeFileResolved
                storePassword = project.findProperty("RELEASE_STORE_PASSWORD") as String
                keyAlias = project.findProperty("RELEASE_KEY_ALIAS") as String
                keyPassword = project.findProperty("RELEASE_KEY_PASSWORD") as String
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            // 用 release 证书签 debug 包：否则 debug（~/.android/debug.keystore）与 release
            //（.key/app-release.jks）证书不同，装过 release 的机器上 debug 包会报
            // INSTALL_FAILED_UPDATE_INCOMPATIBLE，只能卸载重装 ⇒ 应用数据（Room 库、
            // MMKV、离线缓存）全丢。证书存在时复用，不存在（如 CI 无 .key）时回落到默认 debug key。
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfigs.findByName("release")?.let { signingConfig = it }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro", "proguard-python.pro")
        }
    }
    splits {
        abi {
            isEnable = false
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("AVBox_${variant.buildType}.apk")
        }
    }
}

dependencies {
    api(fileTree("libs") { include("*.jar", "*.aar") })

    implementation(libs.nanohttpd)
    implementation(libs.cling.core)
    implementation(libs.cling.support)
    compileOnly(libs.cdi.api)
    compileOnly(libs.javax.inject)
    compileOnly(libs.javax.annotation.api)
    compileOnly(libs.javax.servlet.api)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.media)
    implementation(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)
    implementation(libs.kotlinx.coroutines.android)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.sqlite.bundled)
    implementation(libs.okio)
    implementation(libs.gson)
    implementation(libs.autosize)
    implementation(libs.xstream) {
        exclude(group = "xmlpull", module = "xmlpull")
        exclude(group = "xpp3", module = "xpp3_min")
    }
    implementation(libs.mmkv)
    implementation(libs.danmaku.flame.master)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.media3.datasource)
    implementation(libs.media3.datasource.rtmp)
    implementation(libs.media3.database)
    implementation(libs.media3.ui)
    implementation(libs.media3.ffmpeg.decoder)
    implementation(libs.media3.effect)
    implementation(project(":quickjs"))
    implementation(project(":pyramid"))

    implementation(libs.xx.permissions)
    implementation(libs.jsoup)
    implementation(libs.commons.io)
    implementation(libs.juniversalchardet)
    implementation(libs.zxing.core)
    implementation(libs.sardine) {
        exclude(group = "xpp3", module = "xpp3")
    }

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.reorderable) {
        // 该库是 Compose Multiplatform 产物，Android 侧复用项目自己的 androidx.compose，
        // 排除它传递的 org.jetbrains.compose.* 避免与 BOM 版本打架
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.animation")
        exclude(group = "org.jetbrains.compose.foundation")
        exclude(group = "org.jetbrains.compose.ui")
    }
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.materialkolor)
    implementation(project(":libs:backdrop"))
    implementation(libs.capsule)

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
}

configurations.configureEach {
    exclude(group = "io.antmedia", module = "rtmp-client")
}

/**
 * `:app:installDebug` 只装到「adb 名称带 IP」的设备。
 *
 * 同一台手机同时以 `192.168.x.x:<port>`（无线 adb）和 `adb-xxx._adb-tls-connect._tcp`（mDNS）
 * 两条连接出现时，AGP 会把它们当两台设备各装一遍；接在 USB 上的其它设备也会被一起装上。
 * 所以这里停用 AGP 的安装动作，改由 adb 按序列号只装 IP 那一台：找不到带 IP 的设备就失败，
 * 绝不回落到别的设备上（想固定某台可照旧设 `ANDROID_SERIAL`）。
 */
val sdkDir = android.sdkDirectory
val debugApkFile = layout.buildDirectory.file("outputs/apk/debug/AVBox_debug.apk")
val ipv4 = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")

val installDebugOnIpDevice = tasks.register("installDebugOnIpDevice") {
    group = "install"
    description = "把 debug 包只安装到 adb 名称带 IP 地址的设备"
    dependsOn("assembleDebug")
    doLast {
        val adbName = if (System.getProperty("os.name").lowercase().contains("windows")) "adb.exe" else "adb"
        val adb = File(sdkDir, "platform-tools/$adbName")
        if (!adb.exists()) {
            throw GradleException("installDebug: 找不到 adb（${adb.absolutePath}），检查 local.properties 的 sdk.dir")
        }

        val devices = ProcessBuilder(adb.absolutePath, "devices")
            .redirectErrorStream(true)
            .start()
            .let { process ->
                val text = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                text.lineSequence()
                    .map { it.trim() }
                    .map { it.split(' ', '\t').filter { part -> part.isNotBlank() } }
                    .filter { it.size >= 2 && it[1] == "device" }
                    .map { it[0] }
                    .toList()
            }

        val serial = System.getenv("ANDROID_SERIAL")?.takeIf { it.isNotBlank() }
            ?: devices.firstOrNull { ipv4.containsMatchIn(it) }
            ?: throw GradleException(
                "installDebug: 未找到名称带 IP 的设备（当前连接：${devices.ifEmpty { listOf("无") }.joinToString()}）"
            )
        if (serial !in devices) {
            throw GradleException("installDebug: ANDROID_SERIAL=$serial 未连接（当前连接：${devices.joinToString()}）")
        }

        val apk = debugApkFile.get().asFile
        if (!apk.exists()) {
            throw GradleException("installDebug: 未找到 ${apk.absolutePath}，assembleDebug 未产出 APK")
        }

        println("installDebug: 只安装到 $serial（跳过 ${devices - serial}）")
        val exitCode = ProcessBuilder(adb.absolutePath, "-s", serial, "install", "-r", "-t", apk.absolutePath)
            .inheritIO()
            .start()
            .waitFor()
        if (exitCode != 0) throw GradleException("installDebug: adb install 失败，退出码 $exitCode")
    }
}

tasks.matching { it.name == "installDebug" }.configureEach {
    // AGP 的安装动作会给所有连接设备各装一遍，这里交给 installDebugOnIpDevice 单装 IP 设备
    enabled = false
    finalizedBy(installDebugOnIpDevice)
}

