import java.util.Properties
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * 本地工具链目录（JDK / Android SDK / Gradle 缓存）。
 *
 * 约定放在工作区根的 `tools/`，可用 `-Plit.tools.dir=...` 覆盖。
 * 目录不存在时**不写死任何绝对路径**，让 Robolectric 退回自己的默认缓存，
 * 这样别人 clone 下来即使没有这套工具链也能构建与跑单测。
 */
val litToolsDir: File? = run {
    val configured = (findProperty("lit.tools.dir") as String?)?.let { rootProject.file(it) }
    (configured ?: rootProject.file("../tools")).takeIf { it.isDirectory }
}

android {
    namespace = "com.luolit.app"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // 包名与 namespace 解耦：namespace 决定 R / BuildConfig 的包路径（代码里的
        // `com.luolit.app`），applicationId 只决定安装后的身份。改名不需要动代码，
        // 也不需要为老用户做数据迁移——旧包保持原样，新包是全新安装。
        applicationId = "com.luolit.lite"
        minSdk = 26
        targetSdk = 37
        // 版本号只在 gradle.properties 里定义一次，发布 tag 必须与之相同
        versionCode = providers.gradleProperty("luolit.versionCode").getOrElse("10101").toInt()
        versionName = providers.gradleProperty("luolit.versionName").getOrElse("1.1.1")

        /*
         * onnxruntime 的 AAR 带四个 ABI，全带上包体直接翻倍。对外发布的包只面向 arm64 真机，
         * 其余 ABI（armeabi-v7a / x86 / x86_64）一律裁掉，只保留 arm64-v8a。
         * debug 额外带 x86_64 给模拟器用，见下面 buildTypes.debug。
         */
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    /**
     * 签名配置：**密钥永远不进版本库**。
     *
     * 读取顺序：
     *  1. 环境变量 `LUOLIT_KEYSTORE_FILE` / `LUOLIT_KEYSTORE_PASSWORD` /
     *     `LUOLIT_KEY_ALIAS` / `LUOLIT_KEY_PASSWORD` —— Gitee Go 构建时把 .jks 解码到
     *     工作目录，用流水线变量注入，仓库里不留任何证书；
     *  2. 本机 `keystore.properties`（老位置，留着兼容）；
     *  3. 工作区根的 `../LocalDevelopment/secrets/keystore.properties` —— 密钥与密码都收在那。
     *
     * 三处都没有时退化为「不签名」的 release，仍能 assembleRelease 出未签名包，
     * 避免别人 clone 下来因为缺密钥直接构建失败。
     */
    val keystorePropsFile = listOf(
        rootProject.file("keystore.properties"),
        rootProject.file("../LocalDevelopment/secrets/keystore.properties"),
    ).firstOrNull { it.exists() }
    val keystoreProps = Properties().apply {
        keystorePropsFile?.inputStream()?.use { load(it) }
    }
    // 环境变量优先：CI 里密钥落在临时目录，给的是绝对路径
    val storeFilePath = System.getenv("LUOLIT_KEYSTORE_FILE")
        ?: keystoreProps.getProperty("storeFile")
    val hasKeystore = storeFilePath != null

    signingConfigs {
        if (hasKeystore) {
            create("local") {
                /*
                 * properties 里写的是相对路径（`keystore/luoli.jks` 或 `luoli.jks`），
                 * 必须相对 **properties 文件所在目录** 解析 —— 那两份 properties 在不同目录，
                 * 用 rootProject 解析会把移出仓库后的密钥指向一个不存在的位置。
                 */
                val raw = File(storeFilePath!!)
                storeFile = if (raw.isAbsolute) {
                    raw
                } else {
                    (keystorePropsFile?.parentFile ?: rootProject.projectDir).resolve(storeFilePath)
                }
                storePassword = System.getenv("LUOLIT_KEYSTORE_PASSWORD")
                    ?: keystoreProps.getProperty("storePassword")
                keyAlias = System.getenv("LUOLIT_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
                keyPassword = System.getenv("LUOLIT_KEY_PASSWORD")
                    ?: keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            /*
             * 也用同一把 key，不用系统默认的调试密钥。
             *
             * 手机/平板上早就装着 `keystore/luoli.jks` 签的包（那把也是 CN=Android Debug，
             * 只是不是本机 `~/.android/debug.keystore` 那把）。默认调试密钥签出来的包装不上去：
             * INSTALL_FAILED_UPDATE_INCOMPATIBLE —— 只能先卸载，登录态和缓存一起丢。
             * keystore.properties 里的说明本来就是"以后所有版本都必须用这一把签"。
             */
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("local")
            }

            /*
             * 模拟器调试：x86_64 的 AVD 装得上 arm64 的包（系统不校验），但
             * `System.loadLibrary("onnxruntime4j_jni")` 时找不到对应架构的 .so，
             * 进程直接 SIGSEGV（tombstone 里只有 `/memfd:exec` 一帧、无符号，
             * 看起来像玄学崩溃，其实只是 ABI 不对）。debug 多带一份 x86_64 解决。
             *
             * 代价：多一份 21.9MB 的 x86_64 库，debug 包约 40MB。release 不受影响，仍然只有 arm64-v8a。
             */
            ndk {
                abiFilters.clear()
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            // 开 R8：包体约省一半，顺带做标识符混淆；规则见 proguard-rules.pro
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasKeystore) {
                signingConfig = signingConfigs.getByName("local")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        // 设置页要显示版本号，用 BuildConfig 统一来源，避免两处写死后不同步
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
            all {
                it.maxHeapSize = "2g"
                // Robolectric 的依赖与缓存默认下到用户目录；有本地工具链时全部指到工作区内，
                // 既离线可用，也不往系统盘写东西。
                litToolsDir?.let { tools ->
                    val root = tools.resolve(".robolectric")
                    it.systemProperty("robolectric.dependency.dir", root.absolutePath)
                    it.systemProperty("robolectric.cache.dir", root.resolve("cache").absolutePath)
                    it.systemProperty("user.home", root.resolve("home").absolutePath)
                }
            }
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        /*
         * 让 .so 走传统打包（压缩进 APK、安装时解压）。
         * 默认的 uncompressed 模式会把 libonnxruntime.so 原样塞进包里（ORT 1.22 约 18MB），
         * 压缩后 6.6MB —— 这是 release 包能压到 13.4MiB 的关键一步。
         */
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    debugImplementation(project(":shared"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":core:model"))

    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.glance.appwidget)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}

/**
 * DocLinkTest 读仓库根文档；docs 不在 app 模块的默认输入里。
 * 显式声明为测试输入，改文档后测试才会重跑，而不是被 build cache 当成 UP-TO-DATE。
 */
tasks.withType<Test>().configureEach {
    inputs.dir(rootProject.file("docs"))
        .withPropertyName("docs")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(rootProject.file("README.md"), rootProject.file("AGENTS.md"), rootProject.file("CLAUDE.md"))
        .withPropertyName("rootDocs")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

/**
 * 打 release 包前先校验 tag 与 versionName 同源，避免发布后用户反复收到同一个版本。
 */
tasks.matching { it.name == "assembleRelease" }.configureEach {
    dependsOn(rootProject.tasks.named("checkVersionTag"))
}
