import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

/**
 * 正式包签名：
 * 1. 如果项目根目录存在 keystore.properties，就用里面配置的正式签名；
 * 2. 没有配置时回退到本机 Android 调试签名，这样 `:app:assembleRelease`
 *    产出的 app-release.apk 是可以直接安装（也能覆盖调试包）的。
 */
val releaseKeystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun androidDebugKeystore(): File {
    val home = System.getenv("USERPROFILE") ?: System.getProperty("user.home")
    return File(home, ".android/debug.keystore")
}

android {
    namespace = "com.qymusic.player"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.qymusic.myapplication"
        minSdk = 24
        targetSdk = 37
        versionCode = 68
        versionName = "1.7.20"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // debug 包固定用本机 Android 调试签名（~/.android/debug.keystore），
        // 这样 app-debug.apk 和 Android Studio 里跑出来的包签名一致，可以直接覆盖安装。
        create("debugSign") {
            storeFile = androidDebugKeystore()
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            if (releaseKeystoreProperties.isNotEmpty()) {
                storeFile = rootProject.file(releaseKeystoreProperties.getProperty("storeFile"))
                storePassword = releaseKeystoreProperties.getProperty("storePassword")
                keyAlias = releaseKeystoreProperties.getProperty("keyAlias")
                keyPassword = releaseKeystoreProperties.getProperty("keyPassword")
            } else {
                storeFile = androidDebugKeystore()
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debugSign")
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            optimization {
                enable = false
            }
        }
    }

    // 正式发布同时产出各 ABI 分包和通用包，所有包共用同一发布签名。
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// 关于页更新说明必须与安装包版本一致，防止升版后仍展示旧版内容。
val releaseNotesFile = layout.projectDirectory.file("src/main/res/values/release_notes.xml")
val releaseVersionName = android.defaultConfig.versionName.orEmpty()
val verifyReleaseNotes by tasks.registering {
    val notesFile = releaseNotesFile.asFile
    val expectedVersionName = releaseVersionName
    inputs.file(notesFile)
    inputs.property("versionName", expectedVersionName)
    doLast {
        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val strings = factory.newDocumentBuilder().parse(notesFile)
            .getElementsByTagName("string")
        val values = (0 until strings.length).associate { index ->
            val element = strings.item(index) as org.w3c.dom.Element
            element.getAttribute("name") to element.textContent.trim()
        }
        check(values["about_release_notes_version"] == expectedVersionName) {
            "关于页更新说明版本与 versionName ($expectedVersionName) 不一致，请更新 release_notes.xml"
        }
        check(!values["about_release_notes"].isNullOrBlank()) {
            "关于页更新说明不能为空，请更新 release_notes.xml"
        }
    }
}
tasks.named("preBuild") {
    dependsOn(verifyReleaseNotes)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jaudiotagger)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
