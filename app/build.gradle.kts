import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    compileSdk = 36
    ndkVersion = "29.0.14206865"
    namespace = "com.andrerinas.openheadunit"

    buildFeatures {
        buildConfig = true
        aidl = true // needed for shizuku
    }

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    val copyRootAssets = tasks.register<Copy>("copyRootAssets") {
        from("${project.rootDir}/CHANGELOG.md", "${project.rootDir}/LICENSE")
        into("${project.layout.buildDirectory.get().asFile}/generated/assets/root")
    }

    // Scan available locales at configuration time and store as BuildConfig field
    val resDir = file("src/main/res")
    val availableLocales = resDir.listFiles { file ->
        file.isDirectory && file.name.startsWith("values-") &&
        // Filter out non-language qualifiers (night mode, screen size, etc.)
        !file.name.contains("night") &&
        !file.name.contains("land") &&
        !file.name.contains("port") &&
        !file.name.matches(Regex("values-[whsml]\\d+.*")) &&
        !file.name.matches(Regex("values-v\\d+")) &&
        // Check that it contains strings.xml (actual translation)
        file.resolve("strings.xml").exists()
    }?.map { dir ->
        // Extract locale code from directory name (e.g., "values-es" -> "es", "values-pt-rBR" -> "pt-rBR")
        dir.name.removePrefix("values-")
    }?.sorted() ?: emptyList()

    println("Detected available locales: $availableLocales")

    // Which commit an APK was built from. versionName and versionCode do not move between two
    // candidates of the same fix, so they cannot identify a build; this can. A "-dirty" suffix
    // means the tree had uncommitted changes, which is the other thing worth knowing.
    val gitDescription: String = try {
        fun git(vararg args: String): String {
            val process = ProcessBuilder(listOf("git") + args)
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
            val text = process.inputStream.bufferedReader().readText().trim()
            return if (process.waitFor() == 0) text else ""
        }
        val sha = git("rev-parse", "--short=12", "HEAD")
        when {
            sha.isEmpty() -> "unknown"
            git("status", "--porcelain").isNotEmpty() -> "$sha-dirty"
            else -> sha
        }
    } catch (e: Exception) {
        "unknown"
    }

    println("Building from commit: $gitDescription")

    sourceSets {
        getByName("main") {
            assets.srcDirs("${project.layout.buildDirectory.get().asFile}/generated/assets/root")
        }
    }

    tasks.withType<com.android.build.gradle.tasks.MergeSourceSetFolders>().configureEach {
        dependsOn(copyRootAssets)
    }

    tasks.configureEach {
        if (name.contains("lint", ignoreCase = true)) {
            dependsOn(copyRootAssets)
        }
    }

    defaultConfig {
        // Keep the original Play Store application id so the app stays the same listing (reviews,
        // installs, testers) and existing users just get a normal update. Only the display name
        // changed to Open Headunit. The code package and namespace stay openheadunit, so the
        // applicationId deliberately differs from the namespace, like com.google.talk for Hangouts.
        // CarPlay 车机版（Android 4.4.2 专版）：独立 applicationId，可与原版 Open Headunit 并存安装。
        applicationId = "com.carplay.kitkat"
        minSdk = 16
        targetSdk = 36
        // 版本号从 1.0.0.0 起（四段式）；versionCode 保持单调递增，高于上一测试版 4.4.2(442) 以便覆盖安装。
        // 1.0.0.1：默认无线链路改为车机热点（NAMED_NETWORK），默认热点名称 ca / 密码 123456789。
        // 1.0.0.2：修复二次连接失败（内置离线身份自检/自愈、无线音频延迟表补全、重装后蓝牙 MAC 保持稳定）。
        // 1.0.0.3：车机在 iPhone CarPlay 中显示的名称不再写死 Open Headunit，跟随「显示名称」设置，默认应用名 CarPlay 车机版。
        // 1.0.0.10：优化车机卡顿——日志默认关闭（日志页可一键开启）、流畅模式（24 帧 + 0.75× 分辨率）、触控 MOVE 合帧发送。
        // 1.0.1.0：功能新增位 +1、Bug 位归零（按统一《版本号设计规范》四段式 主版本.框架更新.功能新增.Bug更新；不再只加最后一位）——新增音频输出能力：无线 /info 按 DiPlay 声明 Opus 并软件解码（iPhone 拒绝 PCM-only 无线音频报价）；会话开始强制接管音频（MainUI 功放交还 + 音频焦点 + 媒体音量）。
        // 1.0.1.1：Bug 位 +1——修复播放音乐自动暂停（提示流不再降级/释放音乐焦点，取消焦点丢失后的 4 次重申请，避免车机音源来回切换）；增加媒体键/HID 诊断日志。
        // 1.0.2.0：功能新增位 +1、Bug 位归零——新增「音视频测试」页（强制接管音频 + 3 秒测试音 + 视频预检）；默认热点名称清理外层引号/括号；日志按级别与异常着色。
        // 1.0.3.0：功能新增位 +1、Bug 位归零——音视频测试页新增输出音频模块（系统流/车机自定义流）与输出后端（自动/AudioTrack/AAudio）选择器，仅对测试生效，不改设置。
        versionCode = 457
        versionName = "1.0.3.0"
        setProperty("archivesBaseName", "${applicationId}_${versionName}")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        multiDexEnabled = true
        vectorDrawables.useSupportLibrary = true

        // Store available locales in BuildConfig for runtime access
        // This is scanned at build time from values-XX directories
        buildConfigField("String", "AVAILABLE_LOCALES", "\"${availableLocales.joinToString(",")}\"")
        buildConfigField("String", "GIT_SHA", "\"$gitDescription\"")

        externalNativeBuild {
            cmake {
                cppFlags("")
            }
        }
    }

    flavorDimensions.add("distribution")
    productFlavors {
        create("playstore") {
            dimension = "distribution"
            minSdk = 21
        }
        create("github") {
            dimension = "distribution"
            // Default minSdk 16 from defaultConfig is used
        }
    }

    testOptions {
        unitTests {
            // Robolectric needs the merged resources and manifest to resolve the app themes.
            isIncludeAndroidResources = true
        }
    }

    signingConfigs {
        getByName("debug") {
            // storeFile = file("../keystore.jkc")
            // storePassword = property("HEADUNIT_KEYSTORE_PASSWORD") as String
            // keyAlias = property("HEADUNIT_KEYSTORE_ALIAS") as String
            // keyPassword = property("HEADUNIT_KEYSTORE_PASSWORD") as String
        }
        create("release") {
            val defaultStoreFile = when {
                rootProject.file("headunit-release-key.jks").exists() -> rootProject.file("headunit-release-key.jks")
                file("../headunit-release-key.jks").exists() -> file("../headunit-release-key.jks")
                else -> null
            }
            if (defaultStoreFile != null) {
                storeFile = defaultStoreFile
            }
            keyAlias = "headunit-revived"

            val keyfile = rootProject.file("key.properties")
            val signingPropsFile = rootProject.file("secrets.properties")

            if (keyfile.exists()) {
                val keyprops = Properties()
                keyprops.load(FileInputStream(keyfile))

                if (keyprops.containsKey("storeFile")) storeFile = file(keyprops.getProperty("storeFile"))
                if (keyprops.containsKey("storePassword")) storePassword = keyprops.getProperty("storePassword")
                if (keyprops.containsKey("keyAlias")) keyAlias = keyprops.getProperty("keyAlias")
                if (keyprops.containsKey("keyPassword")) keyPassword = keyprops.getProperty("keyPassword")
            } else if (signingPropsFile.exists()) {
                val props = Properties()
                props.load(FileInputStream(signingPropsFile))

                storePassword = props.getProperty("HEADUNIT_KEYSTORE_PASSWORD")
                keyPassword = props.getProperty("HEADUNIT_KEY_PASSWORD")
            } else {
                val envStorePass = System.getenv("HEADUNIT_KEYSTORE_PASSWORD") ?: (project.findProperty("HEADUNIT_KEYSTORE_PASSWORD") as? String)
                val envKeyPass = System.getenv("HEADUNIT_KEY_PASSWORD") ?: (project.findProperty("HEADUNIT_KEY_PASSWORD") as? String)
                if (envStorePass != null) storePassword = envStorePass
                if (envKeyPass != null) keyPassword = envKeyPass
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-project.txt"
            )

            val relConfig = signingConfigs.getByName("release")
            if (relConfig.storeFile != null && relConfig.storeFile!!.exists()) {
                signingConfig = relConfig
            }
        }

        getByName("debug") {
            // debugging setup
        }
    }

    packaging {
        resources {
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE"
            excludes += "META-INF/LICENSE.txt"
            excludes += "META-INF/license.txt"
            excludes += "META-INF/NOTICE"
            excludes += "META-INF/NOTICE.txt"
            excludes += "META-INF/notice.txt"
            excludes += "META-INF/ASL2.0"
            excludes += "META-INF/*.kotlin_module"
        }
    }

    lint {
        abortOnError = false
        disable += "PackagedPrivateKey"

        // All three come from androidx.fragment's UnsafeFragmentLifecycleObserverDetector, which
        // walks a Fragment's call graph from its lifecycle methods with no depth limit in 1.6.2,
        // the newest version this module can use (1.7.x, 1.8.x and 1.9.x need minSdk 19, 21 and
        // 23). On HomeFragment that walk does not finish, so lint never produces a report. The
        // first fragment release with a depth cap is 1.9.0 and it also needs minSdk 23, so these
        // stay off while the app keeps minSdk 16. They report nothing today; every Fragment here
        // already passes viewLifecycleOwner.
        disable += "FragmentLiveDataObserve"
        disable += "FragmentBackPressedCallback"
        disable += "FragmentAddMenuProvider"

        // CI passes -PlintGate: only the checks that crash old units or break a locale's format
        // string, failing on any finding the baseline does not already list.
        if (providers.gradleProperty("lintGate").isPresent) {
            val gate = setOf(
                "NewApi", "InlinedApi", "StringFormatMatches", "StringFormatInvalid",
                // Crashes on Android 12 to 14 with targetSdk 36: Bluetooth permissions, receiver and
                // PendingIntent flags, implicit intents, foreground service and exact alarm permissions.
                "MissingPermission", "UnspecifiedRegisterReceiverFlag", "UnspecifiedImmutableFlag",
                "MutableImplicitPendingIntent", "UnsafeImplicitIntentLaunch", "ForegroundServicePermission",
                "ScheduleExactAlarm",
            )
            checkOnly += gate
            error += gate
            baseline = file("lint-baseline-gate.xml")
            abortOnError = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
        // minSdk 16: D8 rewrites Java 8 library calls (removeIf, Map.forEach, java.time) to a bundled copy.
        isCoreLibraryDesugaringEnabled = true
    }

    applicationVariants.all {
        val variant = this
        variant.outputs
            .map { it as com.android.build.gradle.internal.api.BaseVariantOutputImpl }
            .forEach { output ->
                var outputFileName = "${variant.applicationId}_${variant.versionName}_debug.apk"
                if(variant.buildType.name == "release") {
                    outputFileName = "${variant.applicationId}_${variant.versionName}.apk"
                    output.outputFileName = outputFileName
                }
                output.outputFileName = outputFileName
            }
    }
}

dependencies {
    // Conscrypt (Flavor specific: 2.6.1 for Playstore 16KB alignment; 2.5.3 for Github minSdk 16)
    "playstoreImplementation"("org.conscrypt:conscrypt-android:2.6.1")
    "githubImplementation"("org.conscrypt:conscrypt-android:2.5.3")
    // Native CarPlay: X25519, Ed25519, HKDF and ChaCha20-Poly1305. Both flavors, so shared code compiles.
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")

    implementation("com.google.protobuf:protobuf-java:3.25.5")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.media:media:1.6.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.10.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.startup:startup-runtime:1.1.1")
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    // ViewModel and LiveData
    implementation("androidx.lifecycle:lifecycle-extensions:2.2.0")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito.kotlin:mockito-kotlin:4.1.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    // Inline mocks exercise the final Android transport classes on JDK 21.
    testImplementation("org.mockito:mockito-core:5.14.2")
    // Runs the parts that need real Android classes (theme attributes, drawables) on the JVM.
    testImplementation("org.robolectric:robolectric:4.16")

    implementation(project(":contract"))

    // Multidex
    implementation("androidx.multidex:multidex:2.0.1")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // Navigation Component
    implementation("androidx.navigation:navigation-fragment-ktx:2.3.5")
    implementation("androidx.navigation:navigation-ui-ktx:2.3.5")

    // DexMaker for runtime subclassing (Hotspot Fix)
    implementation("com.linkedin.dexmaker:dexmaker:2.28.3")

    // Glide for image/GIF loading (custom loading screen)
    implementation("com.github.bumptech.glide:glide:4.16.0")

    // ZXing for QR Code generation
    implementation("com.google.zxing:core:3.5.3")

    // Shizuku for root / shell access
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("com.github.topjohnwu.libsu:core:6.0.0")
}

// Robolectric installs Conscrypt's OpenSSL provider, which needs the desktop JNI library. The app
// ships the Android build of Conscrypt, so the unit test classpath drops it and keeps Robolectric's
// openjdk-uber copy, which includes that library.
configurations.configureEach {
    if (name.endsWith("UnitTestRuntimeClasspath")) {
        exclude(group = "org.conscrypt", module = "conscrypt-android")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
    }
}

// Two test JVMs cut the local suite from about 2.5 to 1.7 minutes; both orders pass.
// Robolectric loads multiple Android SDKs plus the merged resource table across 6,800+ tests,
// which exceeds Gradle's default 512 MB worker heap.
tasks.withType<Test>().configureEach {
    maxParallelForks = 2
    maxHeapSize = "1536m"
}
