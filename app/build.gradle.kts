import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.util.TreeMap
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Personal branch: build only the arm64-v8a phone package. Setting this property (see
// gradle.properties) also keeps Chaquopy from producing x86_64 assets and drops the universal
// APK, so the one APK that is installed carries nothing for another ABI. Set it to false to get
// the normal three-APK matrix back (docs/personal-builds.md).
val arm64Only = providers.gradleProperty("beanbook.arm64Only").orNull?.toBoolean() ?: false

// Personal branch: leave the OpenCV native library out of the package. Its Java wrapper stays
// on the classpath, so the scanner's existing "OpenCV unavailable" fallback takes over (plain
// camera, manual crop, original-photo pages) and turning this back to true only needs a rebuild.
val openCv = providers.gradleProperty("beanbook.openCv").orNull?.toBoolean() ?: true

// Personal branch: swap the built-in CameraX scanner for system camera/gallery pickers.
// Original CameraX sources stay intact under app/src/cameraX/.
val cameraX = providers.gradleProperty("beanbook.cameraX").orNull?.toBoolean() ?: true

// Stage the golden corpus so it lands at assets/corpus/... in the test APK.
val copyCorpusToAssets = tasks.register<Copy>("copyCorpusToAssets") {
    from(rootProject.layout.projectDirectory.dir("corpus"))
    into(layout.buildDirectory.dir("generated/corpusAssets/corpus"))
}

// The curated plugin catalogue, into the app's own assets so the Plugins screen can list
// it with no network. One file, copied rather than duplicated, so catalog/plugins.json stays the
// single source that tools/plugin-compat/catalogue.py maintains.
val copyCatalogueToAssets = tasks.register<Copy>("copyCatalogueToAssets") {
    from(rootProject.layout.projectDirectory.file("catalog/plugins.json"))
    into(layout.buildDirectory.dir("generated/catalogueAssets/catalog"))
}
// The changelog, into the assets of each edition for the "What's new" sheet. It is the file itself, so nothing is
// kept in step by hand. The link definitions at its foot are dropped, so no address ships, and the Play build is
// made without the entries only the Expert edition has (they start with "Expert edition:").
fun registerChangelogCopy(edition: String, withExpertEntries: Boolean) =
    tasks.register<Copy>("copyChangelogToAssets${edition.replaceFirstChar { it.uppercase() }}") {
        from(rootProject.layout.projectDirectory.file("CHANGELOG.md"))
        from(rootProject.layout.projectDirectory.file("CHANGELOG.zh-CN.md"))
        into(layout.buildDirectory.dir("generated/changelogAssets/$edition/whats-new"))
        val linkDefinition = Regex("""^\[[^\]]+]:\s+https?://.*""")
        filter { line: String ->
            when {
                linkDefinition.matches(line) -> null
                !withExpertEntries && (line.startsWith("- Expert edition:") || line.startsWith("- 专家版：")) -> null
                else -> line
            }
        }
    }
val copyChangelogPlay = registerChangelogCopy("play", withExpertEntries = false)
val copyChangelogExpert = registerChangelogCopy("expert", withExpertEntries = true)

tasks.matching {
    (it.name.startsWith("merge") && it.name.endsWith("Assets")) ||
        it.name.contains("Lint", ignoreCase = true)
}.configureEach {
    dependsOn(copyCatalogueToAssets, copyChangelogPlay, copyChangelogExpert)
}

// AGP's SourceSet API rejects task Providers, so the dependency is declared explicitly:
// every androidTest asset merge must wait for the corpus to be staged.
//
// Lint's analysis tasks read the same staged directory, and until they said so Gradle only
// complained when something scheduled them alongside the merge — running lint and the
// instrumentation suite in one invocation was enough. CI runs them in separate jobs and
// never saw it, which is exactly why it was worth fixing rather than avoiding.
// Every lint task in the family, not a list of the ones seen failing: the analysis tasks, the
// vital ones, and the model generators all read the staged directory, and naming them
// individually meant fixing this three times.
tasks.matching {
    it.name.contains("AndroidTestAssets") || it.name.contains("Lint", ignoreCase = true)
}.configureEach {
    dependsOn(copyCorpusToAssets)
}

android {
    // AGP adds an encrypted "dependency metadata" block to the APK signing block, for Google
    // Play. It is opaque to anyone else, F-Droid's scanner rejects it, and nothing here uses it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Connected tests install with every runtime permission granted. The app asks for
    // notifications on first launch (Android 13+), and that dialog sits over the first
    // activity of a fresh install, so the first Compose test found "no compose hierarchies".
    // The prompt itself is exercised by hand; a test run is not the place for it.
    // Android's default asset filter drops every directory whose name starts with an underscore
    // ("<dir>_*"). The fava-portfolio-returns overlay lives under `_vendor`, so its SciPy-free
    // returns.py was silently left out of the APK while REMOVES.txt next to it was kept: the
    // plugin installed without SciPy, imported it anyway, and "did not load" for want of a
    // package that no Android build exists for. The same default minus that one rule.
    androidResources {
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~"
        // The app is translated into English (default resources) and Simplified Chinese
        // only; drop the other ~85 locales bundled by AndroidX/Material libraries.
        localeFilters += listOf("en", "zh-rCN")
    }

    testOptions {
        installation {
            installOptions += "-g"
        }
    }
    // The Kotlin package tree is still `io.github.pintofi.beanbook.*` while `applicationId` is not. That
    // split is deliberate, not drift: the application id is the identity Play records and can
    // never be changed after the first publish, so it moved as soon as the organisation name
    // was settled. The namespace is internal, changeable at any time, and moving it touches
    // every source file in the repository, so it is its own change.
    namespace = "io.github.pintofi.beanbook.app"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    // An App Bundle is split per ABI by Play itself, and Android Gradle Plugin refuses to bundle
    // while per-ABI APK splits are on ("Multiple shrunk-resources files found"): the
    // splits are off for a bundle build and on for every APK build.
    val bundling = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }

    defaultConfig {
        applicationId = "io.github.pintofi.beanbook"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // The release number. Each APK adds a one-digit ABI suffix to it (see androidComponents
        // below), so 9 produces 90 (universal), 91 (arm64-v8a) and 92 (x86_64). Raise this by one for every release, and
        // versionName with it.
        versionCode = 61
        versionName = "1.0.60"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // AGP rejects ndk abiFilters alongside per-ABI splits that have no universal APK, and
        // the split list already decides the ABIs there. Filters are only needed for a bundle
        // build (no splits) and for the normal two-ABI APK matrix.
        ndk {
            when {
                bundling -> abiFilters += if (arm64Only) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64")
                arm64Only -> Unit
                else -> abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("play") {
            dimension = "edition"
            // Feature parity with expert except where Play policy forbids it; the three
            // differences are enforced by :verifyPlayFlavorBoundaries, not by convention.
            // The values themselves live in the per-flavor PluginPolicyProvider and only
            // there — a second copy in BuildConfig was read by nothing and could drift.
        }
        create("expert") {
            dimension = "edition"
            applicationIdSuffix = ".expert"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    splits {
        abi {
            isEnable = !bundling
            reset()
            if (arm64Only) {
                include("arm64-v8a")
            } else {
                include("arm64-v8a", "x86_64")
            }
            // Per-ABI downloads save ~11 MB over the universal APK
            //. Universal is built for convenience only.
            isUniversalApk = !arm64Only
        }
    }

    packaging {
        dex {
            // Compress classes.dex in sideloaded APKs (saves ~3 MB); Android extracts it at
            // install time. App Bundles keep the default so Play handles compression.
            useLegacyPackaging = !bundling
        }
        jniLibs {
            // The APKs are installed by hand from a file, not delivered by a store that
            // re-compresses them. Stored uncompressed the 16 arm64 libraries take 44.44 MB,
            // of which OpenCV alone is 31.19 MB; deflated they take about 16.3 MB. Extracting
            // them at install time costs nothing at runtime and removes ~28 MB from the
            // download. App Bundles keep the default (Play does its own optimisation).
            useLegacyPackaging = !bundling
            if (!openCv) {
                // OpenCV's arm64 library is 31.19 MB raw / 11.58 MB compressed. The scanner
                // handles a missing native library at runtime, so excluding just the .so keeps
                // the whole feature code in place for an easy restore (docs/personal-builds.md).
                excludes += "**/libopencv_java*.so"
            }
            // Chaquopy's AndroidPlatform.loadNativeLibs() unconditionally loads
            // libcrypto_chaquopy/python, libssl_chaquopy/python and
            // libsqlite3_chaquopy/python before Python starts. Never exclude them: the engine
            // process dies with UnsatisfiedLinkError (e.g. libcrypto_chaquopy.so) otherwise.
        }
    }

    /**
     * Release signing.
     *
     * The keystore is never in this repository — `*.jks`, `*.keystore` and
     * `keystore.properties` are all ignored, and CI supplies the same four values as
     * environment variables. A build without them still succeeds and produces an **unsigned**
     * APK, because a contributor who cannot sign should still be able to build; what must not
     * happen is a build that quietly produces something signed with the wrong key, or a
     * pipeline that fails obscurely three minutes in because a secret was missing.
     *
     * `signingReport` will show which of the two happened.
     */
    val signingProperties: Properties? =
        rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
            Properties().also { properties ->
                file.inputStream().use { properties.load(it) }
            }
        }

    fun secret(name: String, property: String): String? =
        signingProperties?.getProperty(property) ?: System.getenv(name)

    val releaseStore = secret("BCA_KEYSTORE", "storeFile")
    val releaseStorePassword = secret("BCA_KEYSTORE_PASSWORD", "storePassword")
    val releaseKeyAlias = secret("BCA_KEY_ALIAS", "keyAlias")
    val releaseKeyPassword = secret("BCA_KEY_PASSWORD", "keyPassword")
    val canSign = listOf(
        releaseStore, releaseStorePassword, releaseKeyAlias, releaseKeyPassword,
    ).all { !it.isNullOrBlank() } && file(releaseStore!!).exists()

    signingConfigs {
        if (canSign) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // AGP picks the schemes from minSdk, and at 28 that is v3 alone — v1 (JAR
                // signing) is only needed below API 24 and v2 is superseded by v3 from API 28.
                // Asking for all three and checking afterwards showed `apksigner verify`
                // reporting v3 true and the rest false, which is correct, not a problem.
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // R8 is on. It owns the single largest saving available (26.7 MB of dex before
            // shrinking) and was left off for a long time because turning it on against
            // Chaquopy is exactly the kind of change that fails at runtime rather than at
            // build time — see proguard-rules.pro for what has to be kept and why.
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (canSign) signingConfigs.getByName("release") else null
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(21) }

    sourceSets {
        getByName("main") {
            kotlin.srcDir("src/main/kotlin")
            kotlin.srcDir(if (cameraX) "src/cameraX/kotlin" else "src/systemCamera/kotlin")
            assets.srcDir(layout.buildDirectory.dir("generated/catalogueAssets").get().asFile)
        }
        getByName("play") {
            kotlin.srcDir("src/play/kotlin")
            assets.srcDir(layout.buildDirectory.dir("generated/changelogAssets/play").get().asFile)
        }
        getByName("expert") {
            kotlin.srcDir("src/expert/kotlin")
            assets.srcDir(layout.buildDirectory.dir("generated/changelogAssets/expert").get().asFile)
        }
        // Flavor-specific instrumentation. Tests for the expert edition's self-update cannot
        // live in the shared androidTest source set: the classes they exercise do not exist
        // in the play build, by policy, so the shared set would not compile for it.
        getByName("androidTestExpert") { kotlin.srcDir("src/androidTestExpert/kotlin") }
        getByName("androidTestPlay") { kotlin.srcDir("src/androidTestPlay/kotlin") }

        getByName("androidTest") {
            kotlin.srcDir("src/androidTest/kotlin")
            // The golden corpus is shipped inside the test APK rather than duplicated:
            // the same files the desktop differential runner uses (tools/corpus). The
            // copy keeps the "corpus/" prefix, which srcDir on the directory itself
            // would flatten away.
            assets.srcDir(layout.buildDirectory.dir("generated/corpusAssets").get().asFile)
        }
    }
}

// Each ABI APK needs its own versionCode: F-Droid and Android treat the files as separate
// builds, and a phone must be offered the one that matches it. The code is the release number
// times ten plus a suffix, so a later release always sorts above an earlier one whatever the
// ABI. x86_64 gets the higher suffix: a device that runs both (an emulator, a Chromebook with
// ARM translation) installs the highest code it can run, and that has to be the native build,
// not the translated one. The universal APK, and the bundle Play splits itself, take the plain release number
// times ten.
val abiVersionSuffix = mapOf("arm64-v8a" to 1, "x86_64" to 2)

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier
            val release = output.versionCode.orNull ?: error("versionCode is not set")
            output.versionCode.set(release * 10 + (abiVersionSuffix[abi] ?: 0))
        }
    }
}

dependencies {
    implementation(project(":core-domain"))
    implementation(project(":core-data"))
    implementation(project(":core-engine"))
    implementation(project(":engine-local"))
    implementation(project(":engine-remote"))
    implementation(project(":scanner"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.documentfile)
    if (cameraX) {
        implementation(libs.camera.core)
        implementation(libs.camera.camera2)
        implementation(libs.camera.lifecycle)
        implementation(libs.camera.compose)
    }
    implementation(libs.telephoto.zoomable)
    implementation(libs.reorderable)
    implementation(libs.androidx.work.runtime)
    implementation(libs.argon2kt)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.uiautomator)
    androidTestImplementation(libs.kotlinx.coroutines.android)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

apply(from = "$rootDir/gradle/play-boundaries.gradle.kts")
apply(from = "$rootDir/gradle/slim-apk-verification.gradle.kts")

/**
 * Prints the SHA-256 of every release APK.
 *
 * The expert APKs are installed from a file, with no store vouching for them, so the release
 * publishes these values beside the artifacts and a user can check what they downloaded.
 *
 * Nothing is signed by this task. The release workflow signs the APKs with the project key,
 * which is held as repository secrets (never in the repository); this task only reports what
 * was built.
 */
tasks.register("releaseChecksums") {
    group = "publishing"
    description = "SHA-256 of each release APK, to publish beside the files."

    val outputsDir = layout.buildDirectory.dir("outputs/apk")
    doLast {
        val apks = outputsDir.get().asFile.walkTopDown()
            .filter { it.isFile && it.extension == "apk" && "release" in it.name }
            .sortedBy { it.name }
            .toList()

        if (apks.isEmpty()) {
            throw GradleException(
                "no release APKs found — run assembleExpertRelease or assemblePlayRelease first",
            )
        }

        val digest = MessageDigest.getInstance("SHA-256")
        apks.forEach { apk ->
            digest.reset()
            apk.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val hex = digest.digest().joinToString("") { byte -> "%02x".format(byte) }
            val signed = if ("unsigned" in apk.name) " (UNSIGNED)" else ""
            logger.lifecycle("$hex  ${apk.name}$signed")
        }
    }
}

/**
 * Chaquopy writes `assets/chaquopy/build.json`, a map from file name to hash, in whatever order
 * the build machine's filesystem lists the files. The content is the same on every machine and
 * the bytes are not, which makes the APK impossible to reproduce on a second machine (F-Droid
 * builds ours and compares). Rewrite the file with its keys sorted, after the assets are merged
 * and before they are packaged. The content is unchanged; only the order is fixed.
 */
fun sortedJsonKeys(value: Any?): Any? = when (value) {
    is Map<*, *> -> TreeMap<String, Any?>().also { sorted ->
        value.forEach { (key, inner) -> sorted[key as String] = sortedJsonKeys(inner) }
    }
    is List<*> -> value.map { sortedJsonKeys(it) }
    else -> value
}

val prunedStdlibCommonPrefixes = setOf(
    "unittest/", "_pyrepl/", "pydoc_data/", "xmlrpc/", "tkinter/",
    "idlelib/", "ensurepip/", "venv/", "dbm/", "turtledemo/",
    // Android never spawns child processes; remove the unused multiprocessing tree so
    // the required Chaquopy startup modules can stay within the 20 MiB budget.
    "multiprocessing/", "xml/",
)
// Keep _pyio.pyc: cheroot.makefile imports _pyio unconditionally when Fava starts, even
// with the polling watcher. Removing it made the engine fail with
// ModuleNotFoundError: No module named '_pyio'.
//
// Keep asyncio's non-Windows modules too: Chaquopy's Java bridge references
// asyncio.coroutines/_is_coroutine, so pruning the whole package made Python startup
// fail with "Python startup previously failed, and cannot be retried".
val prunedStdlibCommonExact = setOf(
    "pydoc.pyc", "pdb.pyc", "bdb.pyc", "doctest.pyc", "mailbox.pyc",
    "imaplib.pyc", "smtplib.pyc", "ftplib.pyc", "poplib.pyc", "turtle.pyc",
    "pickletools.pyc", "trace.pyc", "timeit.pyc", "tabnanny.pyc",
    "compileall.pyc", "py_compile.pyc", "modulefinder.pyc", "zipapp.pyc",
    "wave.pyc", "colorsys.pyc", "antigravity.pyc", "this.pyc", "codeop.pyc",
    "netrc.pyc", "filecmp.pyc", "fileinput.pyc", "_pydecimal.pyc",
    "_pydatetime.pyc", "profile.pyc", "pstats.pyc", "cProfile.pyc",
    "statistics.pyc", "optparse.pyc", "configparser.pyc",
    "logging/config.pyc", "logging/handlers.pyc", "urllib/robotparser.pyc",
    "_sysconfigdata__android_x86_64-linux-android.pyc",
    // Windows-only and standalone asyncio helpers; never imported on Android.
    "asyncio/windows_events.pyc", "asyncio/windows_utils.pyc",
    "asyncio/proactor_events.pyc", "asyncio/__main__.pyc",
    "asyncio/staggered.pyc", "asyncio/trsock.pyc",
)
// Keep dis.pyc: java.android.importer imports inspect, and inspect imports dis at
// module level. Also keep only the XML parser needed by plistlib (loaded via
// pkg_resources/pytz) instead of restoring the whole xml tree.
val keptStdlibCommonExact = setOf(
    "dis.pyc", "xml/__init__.pyc", "xml/parsers/__init__.pyc", "xml/parsers/expat.pyc",
)
val keptStdlibEncodings = setOf(
    "__init__.pyc", "aliases.pyc", "ascii.pyc", "utf_8.pyc", "utf_8_sig.pyc",
    "utf_16.pyc", "utf_16_le.pyc", "utf_16_be.pyc", "utf_32.pyc",
    "utf_32_le.pyc", "utf_32_be.pyc", "latin_1.pyc", "raw_unicode_escape.pyc",
    "unicode_escape.pyc", "idna.pyc", "punycode.pyc", "gbk.pyc", "gb2312.pyc",
    "gb18030.pyc", "big5.pyc", "cp1252.pyc", "cp437.pyc", "charmap.pyc",
    "mbcs.pyc", "base64_codec.pyc", "hex_codec.pyc", "quopri_codec.pyc",
    "zlib_codec.pyc", "bz2_codec.pyc",
)
val prunedStdlibArm64Prefixes = listOf(
    "_codecs_jp", "_codecs_kr", "_codecs_hk",
)
fun shouldKeepImyEntry(imyName: String, entryName: String): Boolean = when (imyName) {
    "stdlib-common.imy" -> when {
        entryName in keptStdlibCommonExact -> true
        prunedStdlibCommonPrefixes.any { entryName.startsWith(it) } -> false
        entryName in prunedStdlibCommonExact -> false
        entryName.startsWith("encodings/") -> {
            val fileName = entryName.substringAfterLast('/')
            fileName.isEmpty() || fileName in keptStdlibEncodings
        }
        else -> true
    }
    "stdlib-arm64-v8a.imy" -> prunedStdlibArm64Prefixes.none { entryName.startsWith(it) }
    else -> true
}

fun sha1Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-1")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun recompressAndPruneImy(imyFile: File) {
    val tmpFile = File.createTempFile(imyFile.name, ".tmp", imyFile.parentFile)
    try {
        ZipFile(imyFile).use { src ->
            val entries = src.entries().toList().sortedBy { it.name }
            ZipOutputStream(tmpFile.outputStream().buffered()).use { dst ->
                dst.setLevel(Deflater.BEST_COMPRESSION)
                entries.forEach { entry ->
                    if (!shouldKeepImyEntry(imyFile.name, entry.name)) return@forEach
                    val newEntry = ZipEntry(entry.name)
                    newEntry.time = 0L
                    dst.putNextEntry(newEntry)
                    if (!entry.isDirectory) {
                        src.getInputStream(entry).use { input -> input.copyTo(dst) }
                    }
                    dst.closeEntry()
                }
            }
        }
        try {
            Files.move(
                tmpFile.toPath(),
                imyFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tmpFile.toPath(),
                imyFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    } catch (e: Exception) {
        tmpFile.delete()
        throw e
    }
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    inputs.property("personalImyTrimVersion", if (arm64Only) "8" else "0")
    doLast {
        fileTree(layout.buildDirectory.dir("intermediates/assets"))
            .matching { include("**/chaquopy/build.json") }
            .forEach { file ->
                val parsed = sortedJsonKeys(groovy.json.JsonSlurper().parse(file)) as MutableMap<String, Any?>
                val chaquopyDir = file.parentFile
                val assetsMap = (parsed["assets"] as? Map<*, *>)?.let { raw ->
                    TreeMap<String, Any?>().also { map ->
                        raw.forEach { (k, v) -> map[k as String] = v }
                    }
                }
                if (arm64Only) {
                    chaquopyDir.listFiles { f -> f.isFile && f.extension == "imy" }
                        ?.sortedBy { it.name }
                        ?.forEach { imyFile ->
                            recompressAndPruneImy(imyFile)
                            if (assetsMap != null && assetsMap.containsKey(imyFile.name)) {
                                assetsMap[imyFile.name] = sha1Hex(imyFile)
                            }
                        }
                }
                if (assetsMap != null) {
                    parsed["assets"] = assetsMap
                }
                val text = groovy.json.JsonOutput.prettyPrint(
                    groovy.json.JsonOutput.toJson(sortedJsonKeys(parsed)),
                )
                file.writeText(text + "\n")
            }
    }
}

