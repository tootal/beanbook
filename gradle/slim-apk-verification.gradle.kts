// :verifyPersonalReleaseRuntime — a release gate for the personal slim APK.
//
// Python pruning is how this branch keeps the APK under 20 MiB, and three earlier trims
// shipped a package that could not start the engine: missing native libraries, missing
// _pyio, and missing dis/xml startup modules. Inspecting the actual APK is the only check
// that sees both the stdlib archive and the trimmed requirements archive together.
//
// Runs automatically after packaging a personal arm64 release. Can also be run on its own
// after assembleExpertRelease:
//   ./gradlew :app:verifyExpertReleaseRuntime

import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

val runtimeVerificationArm64Only =
    providers.gradleProperty("beanbook.arm64Only").orNull?.toBoolean() ?: false

// Modules the embedded runtime imports while starting Python/Fava. Keep this list tied to
// observed import failures, not to every module a full Python install happens to contain.
val requiredStdlibCommonEntries = listOf(
    "_pyio.pyc",
    "dis.pyc",
    "inspect.pyc",
    "plistlib.pyc",
    "opcode.pyc",
    "ast.pyc",
    "tokenize.pyc",
    "enum.pyc",
    "typing.pyc",
    "xml/__init__.pyc",
    "xml/parsers/__init__.pyc",
    "xml/parsers/expat.pyc",
    "asyncio/__init__.pyc",
    "asyncio/coroutines.pyc",
    "asyncio/base_events.pyc",
    "asyncio/events.pyc",
    "asyncio/unix_events.pyc",
    "encodings/__init__.pyc",
    "encodings/aliases.pyc",
    "encodings/utf_8.pyc",
    "encodings/utf_8_sig.pyc",
)

val requiredStdlibArm64ModulePrefixes = listOf(
    "pyexpat.",
    "_asyncio.",
    "_sqlite3.",
    "_ssl.",
    "_hashlib.",
    "_decimal.",
)

val requiredBootstrapEntries = listOf(
    "java/android/importer.pyc",
    "java/android/__init__.pyc",
    "pkg_resources/__init__.pyc",
)

val requiredBootstrapNativePrefixes = listOf(
    "assets/chaquopy/bootstrap-native/arm64-v8a/_opcode.",
    "assets/chaquopy/bootstrap-native/arm64-v8a/_datetime.",
    "assets/chaquopy/bootstrap-native/arm64-v8a/_struct.",
)

val requiredRequirementModules = listOf(
    "fava/__init__",
    "fava/core/__init__",
    "cheroot/__init__",
    "beancount/__init__",
    "pytz/__init__",
    "flask/__init__",
    "babel/__init__",
    "jinja2/__init__",
    "werkzeug/__init__",
    "simplejson/__init__",
    "markupsafe/__init__",
    "regex/__init__",
    "tatsu/__init__",
)

val requiredApkEntries = listOf(
    "assets/chaquopy/cacert.pem",
    "assets/chaquopy/bootstrap-native/arm64-v8a/java/chaquopy.so",
    "lib/arm64-v8a/libchaquopy_java.so",
    "lib/arm64-v8a/libcrypto_chaquopy.so",
    "lib/arm64-v8a/libsqlite3_chaquopy.so",
    "lib/arm64-v8a/libssl_chaquopy.so",
)

val trimmedRequirementPrefixes = listOf("watchfiles/", "anyio/", "lxml/")

fun readImyEntries(bytes: ByteArray): Map<String, ByteArray> {
    val entries = linkedMapOf<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { stream ->
        while (true) {
            val entry = stream.nextEntry ?: break
            if (!entry.isDirectory) {
                entries[entry.name] = stream.readBytes()
            }
            stream.closeEntry()
        }
    }
    return entries
}

fun verifyPersonalReleaseApk(edition: String, enforceSizeBudget: Boolean) {
    val apk = layout.buildDirectory
        .file("outputs/apk/$edition/release/app-$edition-arm64-v8a-release-unsigned.apk")
        .get().asFile
    if (!apk.isFile) {
        throw GradleException(
            "verifyPersonalReleaseRuntime: ${apk.path} does not exist; " +
                "run assemble${edition.replaceFirstChar { it.uppercase() }}Release first",
        )
    }

    val violations = mutableListOf<String>()
    val sizeLimit = 20L * 1024 * 1024
    if (enforceSizeBudget && apk.length() > sizeLimit) {
        val mib = String.format(Locale.ROOT, "%.2f", apk.length() / 1048576.0)
        violations += "$mib MiB exceeds the 20.00 MiB personal APK budget"
    }

    ZipFile(apk).use { zip ->
        val apkNames = zip.entries().toList().map { it.name }.toSet()

        fun addMissing(where: String, required: List<String>, present: Set<String>) {
            val missing = required.filterNot { it in present }
            if (missing.isNotEmpty()) {
                violations += "$where is missing: ${missing.joinToString(", ")}"
            }
        }

        fun missingApkPrefixes(prefixes: List<String>) {
            prefixes.filter { prefix -> apkNames.none { it.startsWith(prefix) } }
                .forEach { violations += "APK is missing native module ${it}*" }
        }

        addMissing("APK", requiredApkEntries, apkNames)
        missingApkPrefixes(requiredBootstrapNativePrefixes)

        fun readAssetImy(asset: String): Map<String, ByteArray>? {
            val entry = zip.getEntry(asset)
            if (entry == null) {
                violations += "APK is missing $asset"
                return null
            }
            return readImyEntries(zip.getInputStream(entry).use { it.readBytes() })
        }

        readAssetImy("assets/chaquopy/stdlib-common.imy")?.let { entries ->
            addMissing("stdlib-common.imy", requiredStdlibCommonEntries, entries.keys)
        }
        readAssetImy("assets/chaquopy/stdlib-arm64-v8a.imy")?.let { entries ->
            requiredStdlibArm64ModulePrefixes
                .filter { prefix -> entries.keys.none { it.startsWith(prefix) } }
                .forEach { violations += "stdlib-arm64-v8a.imy is missing ${it}*" }
        }
        readAssetImy("assets/chaquopy/bootstrap.imy")?.let { entries ->
            addMissing("bootstrap.imy", requiredBootstrapEntries, entries.keys)
        }
        readAssetImy("assets/chaquopy/requirements-common.imy")?.let { entries ->
            val names = entries.keys
            for (module in requiredRequirementModules) {
                if ("$module.pyc" !in names && "$module.py" !in names) {
                    violations += "requirements-common.imy is missing $module.pyc/.py"
                }
            }

            val watcherSource = entries["fava/core/watcher.py"]?.toString(Charsets.UTF_8)
            if (watcherSource == null && "fava/core/watcher.pyc" !in names) {
                violations += "requirements-common.imy is missing fava/core/watcher.py/.pyc"
            } else if (watcherSource != null &&
                Regex("(?m)^(?:from|import)\\s+watchfiles\\b").containsMatchIn(watcherSource)
            ) {
                violations += "fava/core/watcher.py still imports watchfiles at module import time"
            }

            val retainedTrimmed = names.filter { name ->
                trimmedRequirementPrefixes.any { name.startsWith(it) }
            }
            if (retainedTrimmed.isNotEmpty()) {
                violations += "trimmed packages are still packaged: " +
                    retainedTrimmed.take(8).joinToString(", ")
            }
        }
    }

    if (violations.isNotEmpty()) {
        throw GradleException(
            "Personal release runtime verification failed for ${apk.name}:\n" +
                violations.joinToString("\n") { "  - $it" },
        )
    }
    val mib = String.format(Locale.ROOT, "%.2f", apk.length() / 1048576.0)
    logger.lifecycle(
        "verify${edition.replaceFirstChar { it.uppercase() }}ReleaseRuntime: OK " +
            "(${apk.name}, $mib MiB)",
    )
}

fun registerPersonalRuntimeVerifier(edition: String, enforceSizeBudget: Boolean) {
    val title = edition.replaceFirstChar { it.uppercase() }
    val verifyTask = tasks.register("verify${title}ReleaseRuntime") {
        group = "verification"
        description = "Checks the personal $edition arm64 release APK for a runnable Python runtime."
        onlyIf { runtimeVerificationArm64Only }
        doLast { verifyPersonalReleaseApk(edition, enforceSizeBudget) }
    }
    tasks.matching { it.name == "package${title}Release" }.configureEach {
        finalizedBy(verifyTask)
    }
}

// The 20 MiB target is for the Expert phone package this branch distributes. Play ships
// the same Python runtime, so its modules are checked without a flavor-specific size gate.
registerPersonalRuntimeVerifier("expert", enforceSizeBudget = true)
registerPersonalRuntimeVerifier("play", enforceSizeBudget = false)