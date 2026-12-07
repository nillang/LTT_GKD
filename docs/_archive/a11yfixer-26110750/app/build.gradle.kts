import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

// ---------------- 构建身份（B5 / D-M3） ----------------
// versionCode = yyMMdd * 100 + 当天序号；与 app/src/main/kotlin/com/ltt/gkd/build/BuildVersion.kt 同公式。
// 序号来源：CI 传 BUILD_SEQ（run number % 100），本地取 git 提交数 % 100。
fun execGit(vararg args: String): String = try {
    providers.exec { commandLine("git", *args) }.standardOutput.asText.get().trim()
} catch (e: Exception) {
    ""
}

val gitSha = execGit("rev-parse", "--short=12", "HEAD").ifBlank { "nogit" }
val gitDirty = execGit("status", "--porcelain").isNotEmpty()
val gitCount = execGit("rev-list", "--count", "HEAD").toIntOrNull() ?: 0
val buildSeq = (System.getenv("BUILD_SEQ")?.toIntOrNull() ?: gitCount) % 100
val buildDate = SimpleDateFormat("yyMMdd", Locale.US).format(Date()).toInt()
// 与 BuildVersion.versionCode(yyMMdd, seq) 保持一致；超 99 由 CI 拒绝，本地取模保证不越界
val computedVersionCode = buildDate * 100 + buildSeq

/** 源码指纹：用于把 APK 对回具体工作区内容（避免"只靠 versionName"无法定位脏构建）。 */
fun sourceFingerprint(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    listOf(project.file("src/main"), project.file("build.gradle.kts")).forEach { root ->
        val files = if (root.isDirectory) {
            root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList()
        } else {
            listOf(root)
        }
        files.forEach { file ->
            digest.update(file.relativeTo(project.projectDir).path.toByteArray())
            digest.update(file.readBytes())
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }.take(16)
}

val sourceFingerprintValue = sourceFingerprint()

// 本地发布签名：keystore.properties 不入库，缺失时回退 debug 签名（仅用于本地验证）
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) keystorePropertiesFile.inputStream().use { load(it) }
}
val hasReleaseKeystore = keystorePropertiesFile.exists() &&
    keystoreProperties.getProperty("storeFile") != null

android {
    namespace = "com.ltt.gkd"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ltt.gkd"
        minSdk = 26
        targetSdk = 35
        // 版本号即构建身份：yyMMdd*100 + 当天序号（本地/CI 均可反推构建日期）
        versionCode = computedVersionCode
        versionName = "1.0.0.$computedVersionCode"
        vectorDrawables.useSupportLibrary = true
        // D-M3：把构建身份写进 BuildConfig，便于崩溃报告/日志/诊断包关联到源码状态
        buildConfigField("String", "BUILD_GIT_SHA", "\"$gitSha\"")
        buildConfigField("boolean", "BUILD_GIT_DIRTY", gitDirty.toString())
        buildConfigField("String", "BUILD_SOURCE_HASH", "\"$sourceFingerprintValue\"")
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
        buildConfigField("int", "BUILD_SEQ", buildSeq.toString())
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 有本地发布签名则使用，否则回退 debug 签名（仅用于无密钥环境的冒烟构建）
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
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
        compose = true
        // 构建身份字段（版本/源码指纹）需要 BuildConfig
        buildConfig = true
        // §10.6 P2-3：Shizuku UserService 需要 AIDL 编译
        aidl = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }

    testOptions {
        unitTests {
            // android.util.Log 等 Android stub 方法默认返回 0/null 而非抛 RuntimeException
            isReturnDefaultValues = true
            // Robolectric 测试需要加载 APK 的 assets/rules/*.json（内置规则文件）
            // 否则 context.assets.list("rules") 返回空，所有规则加载静默失败
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    // AndroidX 基础
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Material Components（XML Theme.Material3.DayNight 宿主主题）
    implementation("com.google.android.material:material:1.12.0")

    // 数据存储
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // 协程
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // JSON 解析（规则文件，使用 KSP codegen）
    implementation("com.squareup.moshi:moshi:1.15.1")
    ksp("com.squareup.moshi:moshi-kotlin-codegen:1.15.1")

    // 网络订阅
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // 订阅自动更新（周期任务，系统调度，替代常驻前台服务）
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // MLKit 端侧 OCR（不依赖 Google Play 服务）
    implementation("com.google.mlkit:text-recognition-chinese:16.0.0")

    // Shizuku 特权模式（§10.6 P2-3）：免 PC/免 root 执行 settings 命令，掉绑自恢复的备用授权路径
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // 调试
    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.14")

    // 单元测试
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.mockk:mockk:1.13.12")
    // Coroutines 测试支持
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    // Robolectric：让需要 Android Context/Keystore 的单元测试在 JVM 跑
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")  // ApplicationProvider 依赖
    // Compose 交互回归测试（Robolectric 下运行，验证点击手势确实绑定到回调）
    testImplementation(platform("androidx.compose:compose-bom:2024.09.02"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // AndroidX Instrumented Test（androidTest）依赖
    androidTestImplementation("androidx.test.ext:junit:1.2.1")  // AndroidJUnit4 runner
    androidTestImplementation("androidx.test:runner:1.6.2")    // AndroidJUnitRunner
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")  // 协程测试支持（Dispatchers.setMain 等）
}
