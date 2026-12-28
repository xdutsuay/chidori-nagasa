import com.android.build.api.dsl.ManagedVirtualDevice
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.ksp)
    alias(libs.plugins.paparazzi)
}

// Pinned NDK (used both for android.ndkVersion and to locate the bundled glslc).
val ndkVersionPin = "27.2.12479018"

// --- Vulkan build toolchain discovery (portable; no machine-specific paths) ---
// glslc ships inside every NDK under shader-tools/<host>; auto-derive it from the
// pinned NDK, overridable via -PvulkanGlslc or the VULKAN_GLSLC env var.
val vulkanGlslcPath: String? = run {
    val override = (project.findProperty("vulkanGlslc") as String?) ?: System.getenv("VULKAN_GLSLC")
    if (override != null) return@run override
    val sdkDir = System.getenv("ANDROID_HOME")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: Properties().apply {
            val lp = rootProject.file("local.properties")
            if (lp.exists()) lp.inputStream().use { load(it) }
        }.getProperty("sdk.dir")
    val osName = System.getProperty("os.name").lowercase()
    val hostTag = when {
        osName.contains("mac") || osName.contains("darwin") -> "darwin-x86_64"
        osName.contains("win") -> "windows-x86_64"
        else -> "linux-x86_64"
    }
    // Windows NDK ships glslc.exe; Unix hosts ship an extensionless glslc.
    val glslcName = if (osName.contains("win")) "glslc.exe" else "glslc"
    sdkDir?.let { File("$it/ndk/$ndkVersionPin/shader-tools/$hostTag/$glslcName") }
        ?.takeIf { it.exists() }?.absolutePath
}

// The NDK sysroot ships only the C Vulkan headers; ggml-vulkan needs the C++
// bindings (vulkan.hpp), so an external Vulkan-Headers source is required.
// Override via -PvulkanIncludeDir / VULKAN_HEADERS_DIR / VULKAN_SDK; otherwise
// probe the usual install locations (Homebrew on macOS, system include on Linux).
fun lunarGVulkanSdkRoots(): List<File> {
    val env = System.getenv("VULKAN_SDK")?.let { File(it) }?.takeIf { it.isDirectory }
    val versions = File("C:/VulkanSDK").takeIf { it.isDirectory }
        ?.listFiles()
        ?.filter { it.isDirectory }
        ?.sortedByDescending { it.name }
        .orEmpty()
    return listOfNotNull(env) + versions.filter { it != env }
}

val vulkanIncludeDir: String? = run {
    val override = (project.findProperty("vulkanIncludeDir") as String?)
        ?: System.getenv("VULKAN_HEADERS_DIR")
        ?: System.getenv("VULKAN_SDK")?.let { "$it/include" }
        ?: System.getenv("VULKAN_SDK")?.let { "$it/Include" }
    if (override != null) return@run override
    val unix = listOf(
        "/opt/homebrew/opt/vulkan-headers/include", // macOS arm64 (brew)
        "/usr/local/opt/vulkan-headers/include",    // macOS x86_64 (brew)
        "/usr/include",                              // Linux system vulkan-headers
    )
    val windows = lunarGVulkanSdkRoots().map { File(it, "Include").absolutePath }
    (unix + windows).firstOrNull { File(it, "vulkan/vulkan.hpp").exists() }
}

// b9496's ggml-vulkan requires find_package(SPIRV-Headers CONFIG). Point CMake
// at the host CONFIG package dir. Override via -PspirvHeadersDir / SPIRV_HEADERS_DIR.
val spirvHeadersDir: String? = run {
    val override = (project.findProperty("spirvHeadersDir") as String?) ?: System.getenv("SPIRV_HEADERS_DIR")
    if (override != null) return@run override
    val unix = listOf(
        "/opt/homebrew/opt/spirv-headers/share/cmake/SPIRV-Headers", // macOS arm64 (brew)
        "/usr/local/opt/spirv-headers/share/cmake/SPIRV-Headers",    // macOS x86_64 (brew)
        "/usr/lib/cmake/SPIRV-Headers",                               // Linux system
        "/usr/share/cmake/SPIRV-Headers",
    )
    val windows = lunarGVulkanSdkRoots().flatMap { sdk ->
        listOf(
            File(sdk, "share/cmake/SPIRV-Headers").absolutePath,
            File(sdk, "Lib/cmake/SPIRV-Headers").absolutePath,
            File(sdk, "cmake/SPIRV-Headers").absolutePath,
        )
    }
    (unix + windows).firstOrNull { File(it, "SPIRV-HeadersConfig.cmake").exists() }
}

// ggml-vulkan.cpp #includes <spirv/unified1/spirv.hpp> but the ggml-vulkan
// CMake target only links SPIRV-Headers to the host shader generator, not to
// itself. The LunarG SDK ships these headers inside the Vulkan include dir;
// Homebrew splits them, so we add the SPIRV include dir to the build explicitly
// (consumed by our top-level CMakeLists via include_directories).
val spirvIncludeDir: String? = run {
    val override = (project.findProperty("spirvIncludeDir") as String?) ?: System.getenv("SPIRV_HEADERS_INCLUDE_DIR")
    if (override != null) return@run override
    val unix = listOf(
        "/opt/homebrew/opt/spirv-headers/include", // macOS arm64 (brew)
        "/usr/local/opt/spirv-headers/include",    // macOS x86_64 (brew)
        "/usr/include",                            // Linux system
    )
    val windows = lunarGVulkanSdkRoots().map { File(it, "Include").absolutePath }
    (unix + windows).firstOrNull { File(it, "spirv/unified1/spirv.hpp").exists() }
}

// ── Signing env vars ────────────────────────────────────────────────────
// CINDI_* names are primary; the LM Playground-era names still work so
// existing machines keep building. Values are never logged.
object SigningEnv {
    const val KEYSTORE_PROPERTIES = "CINDI_KEYSTORE_PROPERTIES"
    const val KEYSTORE = "CINDI_KEYSTORE"
    const val KEYSTORE_PASSWORD = "CINDI_KEYSTORE_PASSWORD"
    const val KEY_ALIAS = "CINDI_KEY_ALIAS"
    const val KEY_PASSWORD = "CINDI_KEY_PASSWORD"

    /** Primary name → legacy fallback name. */
    val LEGACY = mapOf(
        KEYSTORE_PASSWORD to "STORE_PASSWORD",
        KEY_ALIAS to "LM_PLAYGROUND_KEY_ALIAS",
        KEY_PASSWORD to "LM_PLAYGROUND_KEY_PASSWORD",
    )

    /** Non-blank value of [name], else of its legacy fallback, else null. */
    fun get(name: String): String? =
        System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: LEGACY[name]?.let { System.getenv(it) }?.takeIf { it.isNotBlank() }
}

// ── Release signing (release-signing migration) ─────────────────────────
// Secrets live OUTSIDE the repo only. Two sources, checked in order:
//   1. A keystore.properties file located outside the repo:
//      - $CINDI_KEYSTORE_PROPERTIES if set, else ~/.chidori/keystore.properties
//        with keys: storeFile, storePassword, keyAlias, keyPassword
//   2. Environment variables: CINDI_KEYSTORE (path to the .jks/.keystore),
//      CINDI_KEYSTORE_PASSWORD, CINDI_KEY_ALIAS, CINDI_KEY_PASSWORD
//      (legacy fallbacks: see SigningEnv.LEGACY).
// If neither source is present the release build is left UNSIGNED unless the
// private legacy ~/.android/keystore.jks exists; it never falls back to the
// committed (public) debug.keystore. If a source IS present but
// incomplete/invalid, the build fails loudly. See docs/RELEASE-SIGNING.md.
fun resolveReleaseSigning(): Map<String, String>? {
    fun canonical(p: String): String = try {
        File(p).canonicalPath
    } catch (_: Exception) {
        File(p).absolutePath
    }
    val repoRoot = rootProject.projectDir.canonicalPath + File.separator

    fun rejectInsideRepo(path: String) {
        if (canonical(path).startsWith(repoRoot, ignoreCase = true)) {
            throw GradleException(
                "Release keystore must live OUTSIDE the repository " +
                    "(found: $path). Move it out and update keystore.properties / env vars. " +
                    "See docs/RELEASE-SIGNING.md."
            )
        }
    }

    val propsPath = SigningEnv.get(SigningEnv.KEYSTORE_PROPERTIES)
        ?.let { File(it) }
        ?: File(System.getProperty("user.home"), ".chidori/keystore.properties")
    if (propsPath.isFile) {
        val props = Properties().apply { propsPath.inputStream().use { load(it) } }
        val values = mapOf(
            "storeFile" to props.getProperty("storeFile"),
            "storePassword" to props.getProperty("storePassword"),
            "keyAlias" to props.getProperty("keyAlias"),
            "keyPassword" to props.getProperty("keyPassword"),
        )
        val missing = values.filterValues { it.isNullOrBlank() }.keys
        if (missing.isNotEmpty()) {
            throw GradleException(
                "$propsPath is missing keys: $missing " +
                    "(expected storeFile, storePassword, keyAlias, keyPassword). " +
                    "See docs/RELEASE-SIGNING.md."
            )
        }
        rejectInsideRepo(values["storeFile"]!!)
        return values
    }

    val ksPath = SigningEnv.get(SigningEnv.KEYSTORE)
    if (ksPath != null) {
        val envNames = mapOf(
            "storePassword" to SigningEnv.KEYSTORE_PASSWORD,
            "keyAlias" to SigningEnv.KEY_ALIAS,
            "keyPassword" to SigningEnv.KEY_PASSWORD,
        )
        val values = mapOf("storeFile" to ksPath) + envNames.mapValues { (_, env) -> SigningEnv.get(env) }
        val missing = envNames.filterKeys { values[it].isNullOrBlank() }.values
        if (missing.isNotEmpty()) {
            throw GradleException(
                "${SigningEnv.KEYSTORE} is set but these env vars are missing: $missing. " +
                    "See docs/RELEASE-SIGNING.md."
            )
        }
        rejectInsideRepo(ksPath)
        return values.mapValues { it.value!! }
    }
    return null
}

val releaseSigning = resolveReleaseSigning()

// Private LM Playground-era key; when present it backs the debug config.
val legacyUserKeystore = File(System.getProperty("user.home"), ".android/keystore.jks")

android {
    compileSdk = libs.versions.compileSdk.get().toInt()
    namespace = "com.xdutsuay.chidori"

    defaultConfig {
        applicationId = "com.xdutsuay.chidori.nagasa"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        val versionProps = Properties().apply {
            rootProject.file("version.properties").inputStream().use { load(it) }
        }
        val major = versionProps.getProperty("major").toInt()
        val minor = versionProps.getProperty("minor").toInt()
        val patch = versionProps.getProperty("patch").toInt()
        // Prefer explicit versionName/versionCode (F-Droid UpdateCheckData); fall back
        // to major.minor.patch math for older checkouts.
        versionName = versionProps.getProperty("versionName") ?: "$major.$minor.$patch"
        val baseCode = versionProps.getProperty("versionCode")?.toInt()
            ?: ((major * 10000 + minor * 100 + patch) * 1000)
        // versionCode = base + CI run number. Local/F-Droid builds use 0.
        versionCode = baseCode + (System.getenv("GITHUB_RUN_NUMBER") ?: "0").toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true

        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                arguments += "-DLLAMA_CURL=OFF"
                arguments += "-DLLAMA_BUILD_COMMON=ON"
                arguments += "-DLLAMA_OPENSSL=OFF"
                arguments += "-DGGML_LLAMAFILE=OFF"
                arguments += "-DGGML_NATIVE=OFF"
                // Vulkan needs a Windows host toolchain for vulkan-shaders-gen
                // (MSVC + nested host CMake that finds Ninja). Android Studio
                // Run/Refresh on Windows otherwise fails with:
                //   CMake Error: unable to find a build program "Ninja"
                // Default OFF on Windows; force with -PggmlVulkan=on, or
                // disable anywhere with -PggmlVulkan=off.
                val ggmlVulkanProp = project.findProperty("ggmlVulkan") as String?
                val isWindowsHost = System.getProperty("os.name").lowercase().contains("win")
                val ggmlVulkan = when (ggmlVulkanProp) {
                    "off" -> false
                    "on" -> true
                    else -> !isWindowsHost
                }
                arguments += "-DGGML_VULKAN=${if (ggmlVulkan) "ON" else "OFF"}"
                if (ggmlVulkan) {
                    vulkanGlslcPath?.let { arguments += "-DVulkan_GLSLC_EXECUTABLE=$it" }
                    vulkanIncludeDir?.let { arguments += "-DVulkan_INCLUDE_DIR=$it" }
                    spirvHeadersDir?.let { arguments += "-DSPIRV-Headers_DIR=$it" }
                    spirvIncludeDir?.let { arguments += "-DSPIRV_HEADERS_INCLUDE_DIR=$it" }
                }
                // ggml-vulkan's find_package(SPIRV-Headers CONFIG) is a host
                // package; let the Android cross-compile toolchain search the
                // host prefix for CONFIG packages (does not affect FindVulkan,
                // which resolves the NDK's libvulkan via library/include modes).
                arguments += "-DCMAKE_FIND_ROOT_PATH_MODE_PACKAGE=BOTH"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                // Shared libs + dynamic CPU backend loading. Builds one
                // libggml-cpu-<variant>.so per ARM feature level (NEON,
                // dotprod, i8mm, SVE, ...) and picks the best match at
                // runtime via dlopen. Big prompt-eval speedups on
                // Snapdragon 8 Gen 1+, Dimensity 9000+, Tensor G3+.
                arguments += "-DBUILD_SHARED_LIBS=ON"
                arguments += "-DGGML_BACKEND_DL=ON"
                arguments += "-DGGML_CPU_ALL_VARIANTS=ON"
            }
        }

        ndk {
            abiFilters += setOf("arm64-v8a", "x86_64")
        }
    }

    ndkVersion = ndkVersionPin

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    // ggml_backend_load_all_from_path uses opendir on the JNI lib dir to
    // pick the best CPU variant, so the .so files must be extracted to a
    // real filesystem path (the modern default keeps them packed inside
    // the APK). Pairs with android:extractNativeLibs="true" in the
    // manifest.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // COS (docs/COS.md): ship the prebuilt Termux proot/talloc/shmem
            // .so files byte-for-byte. AGP's strip step would otherwise
            // rewrite them, so the APK would no longer match the sha256 values
            // published in assets/licenses/NOTICE (GPL/LGPL source offer).
            keepDebugSymbols += setOf(
                "**/libproot.so",
                "**/libproot-loader.so",
                "**/libtalloc.so",
                "**/libandroid-shmem.so",
            )
        }
    }

    signingConfigs {
        // We use a bundled debug keystore, to allow debug builds from CI to be upgradable
        val localKeystore = rootProject.file("debug.keystore")
        val hasKeyInfo = legacyUserKeystore.exists()
        named("debug") {
            storeFile = if (hasKeyInfo) legacyUserKeystore else localKeystore
            storePassword = if (hasKeyInfo) SigningEnv.get(SigningEnv.KEYSTORE_PASSWORD) else "android"
            keyAlias = if (hasKeyInfo) SigningEnv.get(SigningEnv.KEY_ALIAS) else "androiddebugkey"
            keyPassword = if (hasKeyInfo) SigningEnv.get(SigningEnv.KEY_PASSWORD) else "android"
        }

        create("release") {
            releaseSigning?.let { cfg ->
                storeFile = File(cfg.getValue("storeFile"))
                storePassword = cfg.getValue("storePassword")
                keyAlias = cfg.getValue("keyAlias")
                keyPassword = cfg.getValue("keyPassword")
            }
            // Explicit scheme enablement (v1 jar signing is not needed for
            // minSdk 30 but is kept deterministic; v3 carries the key-rotation
            // lineage used by scripts/release/rotate-signing.ps1).
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        getByName("debug") {
            isJniDebuggable = false
            // Use a distinct applicationId so debug + androidTest installs
            // coexist with any Play Store / release-signed build on the device.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }

        getByName("release") {
            isMinifyEnabled = true
            // Real release key when configured (keystore.properties outside the
            // repo or CINDI_* env vars); else the private legacy keystore.jks if
            // present; else UNSIGNED. Never the committed public debug.keystore.
            // See docs/RELEASE-SIGNING.md.
            signingConfig = when {
                releaseSigning != null -> signingConfigs.getByName("release")
                legacyUserKeystore.exists() -> signingConfigs.getByName("debug")
                else -> null
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro")
            // Package native debug symbols into the AAB so Play Console
            // symbolicates :llama crashes — crash visibility without a
            // crash-reporting SDK (see ARCHITECTURE.md, "Crash visibility").
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        viewBinding = true
        buildConfig = true
        aidl = true
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    testOptions {
        managedDevices {
            allDevices {
                maybeCreate<ManagedVirtualDevice>("mvdApi35").apply {
                    device = "Pixel"
                    apiLevel = 35
                    systemImageSource = "google"
                    require64Bit = true
                }
                maybeCreate<ManagedVirtualDevice>("mvdTablet7Api35").apply {
                    device = "7in WSVGA (Tablet)"
                    apiLevel = 35
                    systemImageSource = "google"
                    require64Bit = true
                }
            }
        }
    }

    packaging.resources {
        // Multiple dependency bring these files in. Exclude them to enable
        // our test APK to build (has no effect on our AARs)
        excludes += "/META-INF/AL2.0"
        excludes += "/META-INF/LGPL2.1"
    }

    lint {
        // Existing issues live in the baseline; only new issues fail the build.
        baseline = file("lint-baseline.xml")
        abortOnError = true
    }
}

ksp {
    // Exported Room schemas live next to the module (app/schemas) so database
    // migrations can be reviewed in diffs and validated by migration tests.
    arg("room.schemaLocation", "$projectDir/schemas")
}

// ── Play Store screenshot organization ───────────────────────────────
// Paparazzi writes files like "pkg_StoreScreenshots_scene0_hero[French].png"
// Play Store expects fastlane/metadata/android/{locale}/images/phoneScreenshots/{n}_{name}.png
val paparazziLocaleToPlayStore = mapOf(
    "English" to "en-US", "Spanish" to "es-ES", "Portuguese" to "pt-BR",
    "French" to "fr-FR", "German" to "de-DE", "Italian" to "it-IT",
    "Polish" to "pl-PL", "Ukrainian" to "uk", "Romanian" to "ro",
    "Turkish" to "tr-TR", "Arabic" to "ar", "Chinese" to "zh-CN",
    "Japanese" to "ja-JP", "Korean" to "ko-KR", "Indonesian" to "id",
    "Hindi" to "hi-IN", "Vietnamese" to "vi",
    "Thai" to "th", "Dutch" to "nl-NL", "Hebrew" to "iw-IL",
    "Czech" to "cs-CZ", "Swedish" to "sv-SE", "Bengali" to "bn-BD",
    "Malay" to "ms", "Filipino" to "fil", "Norwegian" to "nb-NO",
    "Danish" to "da-DK", "Finnish" to "fi-FI"
)

val sceneRenames = mapOf(
    "scene0_hero" to "0_hero",
    "scene1_chooseModel" to "1_choose_model",
    "scene2_chat" to "2_chat",
    "scene3_chatWithImage" to "3_chat_with_image",
    "scene4_generationParams" to "4_generation_params",
    "scene5_systemPrompts" to "5_system_prompts",
    "scene6_tools" to "6_tools",
    "scene7_modelsDownload" to "7_models_download"
)

// TabletStoreScreenshots emits per-variant English-only landscape shots
// into fastlane's tablet-specific subdirectories. The variant displayName
// (`SevenInch` / `TenInch`) appears as the `[...]` suffix in the
// Paparazzi filename and routes the file to the right subfolder.
val tabletVariantToSubdir = mapOf(
    "SevenInch" to "sevenInchScreenshots",
    "TenInch" to "tenInchScreenshots",
)

tasks.register("organizeScreenshotsForPlayStore") {
    group = "play store"
    description = "Renames Paparazzi snapshots into fastlane/metadata phone + tablet layouts."

    val snapshotsDir = file("src/test/snapshots/images")
    val fastlaneDir = rootProject.file("fastlane/metadata/android")
    val phoneRegex = Regex("""_StoreScreenshots_(scene\d_\w+)\[(\w+)]\.png""")
    // Tablet filename has the form `[<VariantName>_<LocaleName>]`,
    // e.g. `[SevenInch_French]` — the test class composes both into
    // the parameterized name. Capture each piece separately so we
    // can route to `<locale>/images/<variant>Screenshots/`.
    val tabletRegex = Regex("""_TabletStoreScreenshots_(scene\d_\w+)\[(\w+)_(\w+)]\.png""")

    inputs.dir(snapshotsDir)
    outputs.dir(fastlaneDir)

    doLast {
        if (!snapshotsDir.exists()) {
            logger.warn("No Paparazzi snapshots found at $snapshotsDir — run recordPaparazziDebug first.")
            return@doLast
        }
        var copied = 0
        snapshotsDir.listFiles()?.forEach { src ->
            // Tablet files are checked first so the phone regex (which is
            // a substring match) doesn't accidentally pick them up if the
            // class names ever drift.
            tabletRegex.find(src.name)?.let { match ->
                val scene = sceneRenames[match.groupValues[1]] ?: return@let
                val subdir = tabletVariantToSubdir[match.groupValues[2]] ?: return@let
                val locale = paparazziLocaleToPlayStore[match.groupValues[3]] ?: return@let
                val destDir = File(fastlaneDir, "$locale/images/$subdir").apply { mkdirs() }
                src.copyTo(File(destDir, "$scene.png"), overwrite = true)
                copied++
                return@forEach
            }
            phoneRegex.find(src.name)?.let { match ->
                val scene = sceneRenames[match.groupValues[1]] ?: return@let
                val locale = paparazziLocaleToPlayStore[match.groupValues[2]] ?: return@let
                val destDir = File(fastlaneDir, "$locale/images/phoneScreenshots").apply { mkdirs() }
                src.copyTo(File(destDir, "$scene.png"), overwrite = true)
                copied++
            }
        }
        logger.lifecycle("Organized $copied screenshots into $fastlaneDir")
    }
}

tasks.matching { it.name == "recordPaparazziDebug" }.configureEach {
    finalizedBy("organizeScreenshotsForPlayStore")
}

// Paparazzi 2.0.0-alpha04 + current Gradle ships a transitive
// reporting extension that references an `org/gradle/reporting/
// HtmlWriterTools` class that no longer exists. The HTML report
// step crashes after tests succeed, marking the build FAILED and
// blocking the finalizedBy above from firing. We don't need the
// HTML test report for Paparazzi snapshot tests anyway — the
// snapshots themselves are the artifact. Disabling it lets a
// single `recordPaparazziDebug` invocation finish cleanly and
// auto-trigger the organize task.
tasks.withType<Test>().configureEach {
    reports.html.required.set(false)
    // Robolectric installs Conscrypt (the TLS provider on devices) JVM-wide; on desktop JDKs its
    // engine needs reflective access to java.net or every TLS handshake fails.
    jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED")
    // CI runs unit tests with -PskipScreenshots: Paparazzi golden snapshots
    // are not git-tracked, so verify mode would fail there.
    if (project.hasProperty("skipScreenshots")) {
        exclude("**/screenshots/**")
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.compose.runtime.livedata)
    implementation(libs.androidx.lifecycle.viewModelCompose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.google.android.material)

    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.materialWindow)
    implementation(libs.androidx.compose.material3.adaptive.layout)
    implementation(libs.androidx.compose.material3.adaptive.navigation)
    implementation(libs.androidx.window)
    implementation(libs.androidx.compose.material.iconsExtended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.ui.util)
    implementation(libs.androidx.compose.ui.viewbinding)
    implementation(libs.androidx.compose.ui.googlefonts)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp3)
    implementation(libs.okhttp.tls)
    implementation(libs.zxing.core)
    // S6b: one-time desktop pairing QR scan (PAIRING-LINK-QR-SPEC.md §4.2).
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.compose)
    implementation(libs.jsoup)
    implementation("androidx.javascriptengine:javascriptengine:1.0.0-beta01")

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.security.crypto)
    implementation(libs.jsch)

    implementation(libs.coil.kt.compose)

    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.strikethrough)

    implementation(libs.haze)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
