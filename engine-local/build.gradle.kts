import java.io.File
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.chaquopy)
}

// Personal branch: when beanbook.arm64Only is on (gradle.properties), build Python only for
// arm64-v8a so Chaquopy emits no requirements-x86_64.imy, stdlib-x86_64.imy or
// bootstrap-native/x86_64 for the phone APK. False restores the two-ABI matrix.
val arm64Only = providers.gradleProperty("beanbook.arm64Only").orNull?.toBoolean() ?: false

android {
    namespace = "io.github.pintofi.beanbook.engine.local"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()

        ndk {
            // arm64-v8a + x86_64 only (docs/architecture.md). Every wheel we build is
            // produced for exactly these two. The personal branch narrows this to arm64-v8a.
            abiFilters += if (arm64Only) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64")
        }
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures { aidl = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(21) }
}

chaquopy {
    defaultConfig {
        version = libs.versions.python.get()

        // The host needs a CPython matching the embedded runtime's minor version for pip to
        // run. The default used to be one developer's `~/tools/py313`,
        // which meant the build only worked on that machine: a GitHub runner has 3.13 from
        // `actions/setup-python`, on PATH and nowhere near a home directory
        //. So: the property if given, else that path if it
        // exists, else whatever `python3.13` PATH resolves to.
        val hostPython = providers.gradleProperty("beancount.buildPython").orNull
            ?: "${System.getProperty("user.home")}/tools/py313/bin/python3.13"
                .takeIf { File(it).canExecute() }
            ?: "python3.13"
        buildPython(hostPython)

        pip {
            // beancount and watchfiles have no Android wheels upstream; we cross-build
            // them with cibuildwheel and resolve them from this directory.
            val wheelDir = providers.gradleProperty("beancount.wheelDir")
                .getOrElse("${System.getProperty("user.home")}/tools/wheels")
            options("--find-links", wheelDir)

            // Every version, not just the two direct ones. Naming only fava and beancount
            // left every transitive dependency free to move: two clean builds of the same
            // commit resolved click 8.4.2 and click 8.5.0, which is a supply-chain problem
            // before it is a reproducibility one — a build could pick up a version nobody
            // reviewed.
            //
            // Regenerate with tools/lock-python.py after a deliberate upgrade;
            // an upgrade is its own change, with the golden corpus re-run.
            install("-r", "requirements.lock")

            // The two cross-built wheels are pinned separately, in a generated file, because
            // their bytes differ on every build and a hash recorded on one machine cannot
            // match a wheel built on another. Written by
            // tools/build-wheels.sh; without it there are no wheels to install anyway.
            install("-r", "requirements-local.lock")
        }
    }
}

dependencies {
    api(project(":core-engine"))
    api(project(":core-data"))
    implementation(libs.kotlinx.coroutines.android)
}

// The generated pin file is checked when the Python assets are actually built, and not a
// moment earlier. Checking it at configuration time made *every* Gradle invocation in a
// fresh clone fail — `:core-domain:test` has nothing to do with Python and should not care
// that a wheel has not been built.
tasks.matching { it.name.matches(Regex("install.*PythonRequirements")) }.configureEach {
    val wheelDir = providers.gradleProperty("beancount.wheelDir")
        .getOrElse("${System.getProperty("user.home")}/tools/wheels")
    val localPins = layout.projectDirectory.file("requirements-local.lock").asFile
    doFirst {
        check(localPins.isFile) {
            "engine-local/requirements-local.lock is missing. It pins the two wheels this " +
                "project cross-builds, and is written beside them: " +
                "tools/build-wheels.sh --out $wheelDir"
        }
    }

    // The app's interface is English and Chinese only. Babel ships CLDR data for every
    // locale Fava could ever mention (~1080 .dat files, 9.4 MB compressed in the APK), and
    // Fava ships a translation catalogue for every language it speaks. Neither can be
    // chosen in Beanbook, and after marking them as inputs here, pruning the installed
    // packages before Chaquopy zips them keeps the normal reproducible .imy archive
    // instead of rewriting it after the fact.
    val keptBabelLocales = setOf("root", "en", "en_US", "zh", "zh_Hans", "zh_Hans_CN", "zh_Hant", "zh_Hant_TW")
    val keptFavaTranslations = setOf("zh", "zh_Hant_TW")
    // Fava's front-end build ships source maps beside the minified bundles: 7 files, 3.77 MB
    // raw and 0.88 MB once zipped into requirements-common.imy. They are of use to someone
    // developing Fava, never at runtime. The regex wheel also ships its own test suite
    // (test_regex.py plus its .pyc, ~0.33 MB). Both are deleted from the installed packages
    // before Chaquopy zips them, like the extra locales above.
    val prunedFavaSourceMaps = true
    val prunedRegexTests = true
    inputs.property("keptBabelLocales", keptBabelLocales.joinToString(","))
    inputs.property("keptFavaTranslations", keptFavaTranslations.joinToString(","))
    inputs.property("prunedFavaSourceMaps", prunedFavaSourceMaps.toString())
    inputs.property("prunedRegexTests", prunedRegexTests.toString())
    inputs.property("personalTrimVersion", "5")
    val variant = Regex("install(.*)PythonRequirements").matchEntire(name)!!.groupValues[1]
        .replaceFirstChar { it.lowercase() }
    val commonPackages = layout.buildDirectory.dir("python/pip/$variant/common")
    doLast {
        val common = commonPackages.get().asFile
        val babelLocales = File(common, "babel/locale-data")
        if (babelLocales.isDirectory) {
            babelLocales.listFiles()?.forEach { file ->
                if (!file.isFile || !file.name.endsWith(".dat")) return@forEach
                val locale = file.name.removeSuffix(".dat")
                if (locale !in keptBabelLocales) {
                    file.delete()
                }
            }
        }
        val favaTranslations = File(common, "fava/translations")
        if (favaTranslations.isDirectory) {
            favaTranslations.listFiles()?.forEach { entry ->
                if (entry.isDirectory && entry.name !in keptFavaTranslations) {
                    entry.deleteRecursively()
                }
            }
        }
        val favaStatic = File(common, "fava/static")
        if (favaStatic.isDirectory) {
            favaStatic.walkTopDown().forEach { file ->
                if (file.isFile && file.name.endsWith(".map")) file.delete()
            }
        }
        val regexDir = File(common, "regex")
        if (regexDir.isDirectory) {
            regexDir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name == "test_regex.py" || file.name == "test_regex.pyc")) {
                    file.delete()
                }
            }
        }
        // Personal branch size trim:
        // 1. lxml and its libxml2/libxslt wheels are only an optional XML backend for
        //    beangulp's example importers. Fava and beangulp core never reference lxml,
        //    and every importer in this ledger asks BeautifulSoup for html.parser.
        // 2. Fava's font faces for Cyrillic, Greek and Vietnamese are never used by the
        //    English/Chinese interface and are already compressed, so they cost their
        //    full size in the APK.
        // 3. Test modules packaged by third-party wheels are not runtime code.
        val lxmlDir = File(common, "lxml")
        if (lxmlDir.isDirectory) lxmlDir.deleteRecursively()
        common.listFiles()?.forEach { entry ->
            if (entry.isDirectory && entry.name.endsWith(".dist-info") &&
                (entry.name.startsWith("lxml-") ||
                    entry.name.startsWith("chaquopy_libxml2-") ||
                    entry.name.startsWith("chaquopy_libxslt-"))) {
                entry.deleteRecursively()
            }
        }
        val chaquopyLib = File(common, "chaquopy/lib")
        listOf("libxml2.so", "libxslt.so", "libexslt.so").forEach { name ->
            val lib = File(chaquopyLib, name)
            if (lib.isFile) lib.delete()
        }
        if (favaStatic.isDirectory) {
            favaStatic.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".woff2") &&
                    (file.name.contains("-cyrillic-") || file.name.contains("-cyrillic-ext-") ||
                        file.name.contains("-greek-") || file.name.contains("-greek-ext-") ||
                        file.name.contains("-vietnamese-") || file.name.contains("-latin-ext-"))) {
                    file.delete()
                }
            }
        }
        // Personal branch size trim v2:
        // 4. Drop beangulp example importers only. Keep chardet (beangulp/__init__ imports
        //    cache, which imports chardet at module load and is reached from fava.core) and
        //    bs4/soupsieve (the ledger's bank-statement importers use BeautifulSoup with
        //    html.parser). Watchfiles/anyio are handled in step 8 below.
        File(common, "examples").takeIf { it.isDirectory }?.deleteRecursively()
        // 5. Trim pytz/zoneinfo to metadata files, UTC/GMT/Etc/*, and common zones.
        val pytzZoneinfo = File(common, "pytz/zoneinfo")
        if (pytzZoneinfo.isDirectory) {
            val keptTzFiles = setOf(
                "zone.tab", "zone1970.tab", "zonenow.tab", "UTC", "GMT",
                "Asia/Shanghai", "Asia/Hong_Kong", "Asia/Taipei", "Asia/Chongqing",
                "Asia/Singapore", "Asia/Tokyo", "America/New_York", "America/Los_Angeles",
                "Europe/London", "Europe/Berlin", "Australia/Sydney",
            )
            pytzZoneinfo.walkTopDown().toList().asReversed().forEach { entry ->
                if (entry == pytzZoneinfo) return@forEach
                val rel = entry.relativeTo(pytzZoneinfo).invariantSeparatorsPath
                if (entry.isFile) {
                    if (rel !in keptTzFiles && !rel.startsWith("Etc/")) {
                        entry.delete()
                    }
                } else if (entry.isDirectory && entry.listFiles().isNullOrEmpty()) {
                    entry.delete()
                }
            }
        }
        // 6. Drop non-runtime tooling/debug/typing files.
        val babelMessages = File(common, "babel/messages")
        if (babelMessages.isDirectory) {
            val prunedPrefixes = listOf(
                "frontend.", "catalog.", "extract.", "pofile.",
                "mofile.", "jslexer.", "plurals.", "checkers.",
            )
            babelMessages.listFiles()?.forEach { file ->
                if (file.isFile && prunedPrefixes.any { file.name.startsWith(it) }) {
                    file.delete()
                }
            }
        }
        File(common, "werkzeug/debug").takeIf { it.isDirectory }?.deleteRecursively()
        listOf(
            // werkzeug/__init__ imports .test.Client at module load, so werkzeug/test must
            // stay. flask.testing needs click.testing and werkzeug.test, keep that pair.
            "click/shell_completion.py", "click/shell_completion.pyc",
        ).forEach { rel ->
            File(common, rel).takeIf { it.isFile }?.delete()
        }
        // 8. Android always starts Fava with poll_watcher=true (engine.start passes true).
        //    Fava's module-level watchfiles imports are only needed for its non-polling
        //    WatchfilesWatcher, so defer them into _WatchfilesThread and drop watchfiles
        //    plus its anyio dependency. Without this patch importing fava.core.watcher
        //    fails when those packages are absent.
        val favaWatcher = File(common, "fava/core/watcher.py")
        check(favaWatcher.isFile) { "fava/core/watcher.py missing during personal trim" }
        var watcherText = favaWatcher.readText()
        val eagerWatcherImports =
            "from watchfiles import Change\n" +
                "from watchfiles import DefaultFilter\n" +
                "from watchfiles import watch\n\n"
        if (eagerWatcherImports in watcherText) {
            watcherText = watcherText.replace(eagerWatcherImports, "")
            val initAnchor =
                "        super().__init__(daemon=True)\n" +
                    "        self.paths = paths"
            check(initAnchor in watcherText) {
                "fava watcher __init__ anchor missing; refusing to trim watchfiles"
            }
            watcherText = watcherText.replace(
                initAnchor,
                "        super().__init__(daemon=True)\n" +
                    "        from watchfiles import DefaultFilter\n\n" +
                    "        self.paths = paths",
            )
            val runAnchor =
                "        atexit.register(self.stop)\n\n" +
                    "        for changes in watch("
            check(runAnchor in watcherText) {
                "fava watcher run anchor missing; refusing to trim watchfiles"
            }
            watcherText = watcherText.replace(
                runAnchor,
                "        atexit.register(self.stop)\n" +
                    "        from watchfiles import Change, watch\n\n" +
                    "        for changes in watch(",
            )
            favaWatcher.writeText(watcherText)
        } else {
            check("from watchfiles import Change, watch" in watcherText) {
                "unexpected fava watcher source; refusing to trim watchfiles"
            }
        }
        // The stale .pyc predates the edit; remove it so Chaquopy packages the patched
        // watcher.py source instead of the old bytecode.
        File(common, "fava/core/watcher.pyc").delete()
        listOf("watchfiles", "anyio").forEach { dirName ->
            File(common, dirName).takeIf { it.isDirectory }?.deleteRecursively()
        }
        common.listFiles()?.forEach { entry ->
            if (entry.isDirectory && entry.name.endsWith(".dist-info") &&
                (entry.name.startsWith("watchfiles-") || entry.name.startsWith("anyio-"))) {
                entry.deleteRecursively()
            }
        }
        File(common, "beancount/scripts").takeIf { it.isDirectory }?.deleteRecursively()
        common.walkTopDown().forEach { file ->
            if (file.isFile && (file.name.endsWith(".pyi") || file.name == "py.typed")) {
                file.delete()
            }
        }
        // 7. Keep only runtime metadata inside *.dist-info directories.
        val keptDistInfoFiles = setOf(
            "METADATA", "entry_points.txt", "top_level.txt", "namespace_packages.txt",
        )
        common.listFiles()?.forEach { distInfo ->
            if (distInfo.isDirectory && distInfo.name.endsWith(".dist-info")) {
                distInfo.listFiles()?.forEach { entry ->
                    if (entry.isDirectory) {
                        entry.deleteRecursively()
                    } else if (entry.name !in keptDistInfoFiles) {
                        entry.delete()
                    }
                }
            }
        }
        val testDirNames = setOf("test", "tests")
        common.walkTopDown().toList().asReversed().forEach { file ->
            if (file.isDirectory) {
                if (file.name in testDirNames) file.deleteRecursively()
            } else if (file.isFile) {
                val name = file.name
                if (name.endsWith("_test.pyc") || name.endsWith("_test.py") ||
                    name.startsWith("test_") && (name.endsWith(".pyc") || name.endsWith(".py"))) {
                    file.delete()
                }
            }
        }
    }
}
