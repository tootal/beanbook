package io.github.pintofi.beanbook.core.data

import io.github.pintofi.beanbook.core.domain.CoreText

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Installs catalogue plugins one by one, each in a folder of its own.
 *
 * `<root>/<id>/site` holds the plugin's code *and* the Python packages it needs, so removing
 * one plugin is deleting one folder: nothing it brought is shared with another plugin, and
 * nothing another plugin brought goes with it. The cost is that two plugins needing the same
 * library each carry a copy, which is the right trade for "install and remove independently".
 *
 * This class does the part that is the same everywhere -- verify the archive, take the code out
 * of it, record what is installed, remove it. Downloading is not here: it is the Expert
 * edition's to do, and the Play edition never downloads code.
 */
class CatalogueInstaller(private val root: File) {

    /** The folder the engine puts on `sys.path` for [id]. */
    fun siteFor(id: String): File = File(folderFor(id), "site")

    private fun folderFor(id: String): File {
        require(ID.matches(id)) { CoreText.t("\"%1\$s\" is not a catalogue id", "\"%1\$s\" 不是目录 id", id) }
        return File(root, id)
    }

    /**
     * Installed entries and the version each was installed at. Half-finished installs are not.
     *
     * The first call for a folder in this process first runs [recover], before anything here can be
     * in the middle of an update.
     */
    fun installed(): Map<String, String> {
        recoverOnce()
        return listInstalled()
    }

    private fun listInstalled(): Map<String, String> =
        root.listFiles().orEmpty()
            .filter { it.isDirectory && ID.matches(it.name) }
            .mapNotNull { folder ->
                val version = File(folder, VERSION_FILE).takeIf { it.isFile }?.readText()?.trim()
                version?.let { folder.name to it }
            }
            .toMap()

    /**
     * Puts back what a killed update or rollback left half done.
     *
     * An update moves the installed folder to `.<id>-previous`, moves the new one in, and only then
     * (after the plugin's packages are fetched) writes the version file that makes it count as
     * installed; a rollback moves the current folder to `.<id>-failed` and the earlier one in. A
     * process killed in between used to leave a plugin that was in neither list, so it vanished from
     * the screen and was never handed to the engine, with its working version sitting in a hidden
     * folder. Now, for each id:
     *
     *  - there is an earlier version and the current folder is missing or never got its version
     *    file: the update did not finish, so the earlier version is put back and the unfinished one
     *    is deleted;
     *  - staging and failed folders belong to no finished step and are deleted.
     *
     * A finished update (both folders have a version file) is left as it is: that is a version to go
     * back to. Returns the ids it put back.
     */
    fun recover(): List<String> {
        val restored = mutableListOf<String>()
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(".") }.forEach { hidden ->
            if (!hidden.name.endsWith("-previous")) return@forEach
            val id = hidden.name.removePrefix(".").removeSuffix("-previous")
            if (!ID.matches(id)) return@forEach
            val folder = File(root, id)
            val versionFile = File(folder, VERSION_FILE)
            val unfinished = !folder.exists() || (folder.isDirectory && !versionFile.isFile)
            if (unfinished && File(hidden, VERSION_FILE).isFile) {
                folder.deleteRecursively()
                if (hidden.renameTo(folder)) restored += id
            }
        }
        // An update that was still being tried when the process ended was never shown to load: put the
        // earlier version back, whatever its version file says.
        root.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(".") && it.name.endsWith("-trial") }
            .forEach { note ->
                val id = note.name.removePrefix(".").removeSuffix("-trial")
                if (ID.matches(id)) {
                    val previous = previousFolder(id)
                    if (File(previous, VERSION_FILE).isFile) {
                        File(root, id).deleteRecursively()
                        if (previous.renameTo(File(root, id)) && id !in restored) restored += id
                    }
                }
                note.delete()
            }
        root.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith(".") }
            .filter { it.name.endsWith("-staging") || it.name.endsWith("-failed") }
            .forEach { it.deleteRecursively() }
        return restored
    }

    private fun recoverOnce() {
        if (recoveredRoots.add(root.absolutePath)) recover()
    }

    /**
     * Puts [entry]'s code from [archive] into its site folder.
     *
     * Refuses an archive whose SHA-256 is not the catalogue's, a member that would land outside
     * the folder, and an archive holding none of the paths the catalogue names. Staged and then
     * moved, so a failure leaves nothing behind that looks installed.
     */
    fun installCode(entry: PluginCatalogue.Entry, archive: ByteArray): Result<File> = runCatching {
        val staging = stage(entry, archive)
        val folder = folderFor(entry.id)
        folder.deleteRecursively()
        check(staging.renameTo(folder)) { CoreText.t("could not move %1\$s into place", "无法把 %1\$s 移动到位", entry.name) }
        siteFor(entry.id)
    }.onFailure { File(root, ".${entry.id}-staging").deleteRecursively() }

    /**
     * Puts a newer [entry] in place of the installed one, keeping the installed one to go back to.
     *
     * The same checks as [installCode]. The installed folder is moved aside to `.<id>-previous`, not
     * deleted, and the new one is moved in; if that fails the installed one is put back. One previous
     * version is kept: the one before it is deleted when the next update lands. Whatever follows (the
     * plugin's packages are fetched next) should end in [markInstalled], or in [rollback] if it fails.
     */
    fun upgradeCode(entry: PluginCatalogue.Entry, archive: ByteArray): Result<File> = runCatching {
        val staging = stage(entry, archive)
        val folder = folderFor(entry.id)
        val previous = previousFolder(entry.id)
        check(folder.isDirectory) { CoreText.t("%1\$s is not installed, so there is nothing to update", "%1\$s 还没有安装，所以没有可更新的内容", entry.name) }
        previous.deleteRecursively()
        // Until the update is shown to work ([proven]), a restart puts the earlier version back.
        trialNote(entry.id).writeText("")
        check(folder.renameTo(previous)) { CoreText.t("could not set the installed %1\$s aside", "无法把已安装的 %1\$s 挪开", entry.name) }
        if (!staging.renameTo(folder)) {
            previous.renameTo(folder)
            error(CoreText.t("could not move the new %1\$s into place; the installed one is as it was", "无法把新的 %1\$s 移动到位；已安装的那个保持原样", entry.name))
        }
        siteFor(entry.id)
    }.onFailure {
        File(root, ".${entry.id}-staging").deleteRecursively()
        trialNote(entry.id).delete()
    }

    private fun trialNote(id: String): File {
        require(ID.matches(id)) { CoreText.t("\"%1\$s\" is not a catalogue id", "\"%1\$s\" 不是目录 id", id) }
        return File(root, ".$id-trial")
    }

    /** Says the update of [id] is kept: it was installed in full and, where it is tried, it loaded. */
    fun proven(id: String) {
        trialNote(id).delete()
    }

    /** Whether an update of [id] left the version it replaced to go back to. */
    fun hasPrevious(id: String): Boolean = previousFolder(id).isDirectory

    /** The version [rollback] would bring back, or null when there is none. */
    fun previousVersion(id: String): String? =
        File(previousFolder(id), VERSION_FILE).takeIf { it.isFile }?.readText()?.trim()

    /**
     * Brings back the version an update replaced, and drops the one that replaced it.
     *
     * The two folders are exchanged, not copied over each other, and a failed exchange is undone, so
     * an installed plugin is never left half there.
     */
    fun rollback(id: String): Result<Unit> = runCatching {
        val folder = folderFor(id)
        val previous = previousFolder(id)
        check(previous.isDirectory) { CoreText.t("there is no earlier version of %1\$s to go back to", "没有可以回退的 %1\$s 早期版本", id) }
        val failed = File(root, ".$id-failed")
        failed.deleteRecursively()
        if (folder.exists()) check(folder.renameTo(failed)) { CoreText.t("could not set the current %1\$s aside", "无法把当前的 %1\$s 挪开", id) }
        if (!previous.renameTo(folder)) {
            failed.renameTo(folder)
            error(CoreText.t("could not bring the earlier %1\$s back; the current one is as it was", "无法把 %1\$s 的早期版本恢复回来；当前的那个保持原样", id))
        }
        failed.deleteRecursively()
        trialNote(id).delete()
    }

    /** Deletes the version kept to go back to. */
    fun discardPrevious(id: String) {
        previousFolder(id).deleteRecursively()
    }

    private fun previousFolder(id: String): File {
        require(ID.matches(id)) { CoreText.t("\"%1\$s\" is not a catalogue id", "\"%1\$s\" 不是目录 id", id) }
        return File(root, ".$id-previous")
    }

    /** Verifies [archive] and takes the named code out of it into a staging folder, which it returns. */
    private fun stage(entry: PluginCatalogue.Entry, archive: ByteArray): File {
        val install = checkNotNull(entry.install) { CoreText.t("%1\$s has no install source", "%1\$s 没有安装来源", entry.name) }
        val digest = MessageDigest.getInstance("SHA-256").digest(archive).joinToString("") { "%02x".format(it) }
        check(digest == install.sha256) {
            CoreText.t(
                "the download of %1\$s does not match the catalogue (expected %2\$s…, got %3\$s…)",
                "%1\$s 的下载内容与目录不符（应为 %2\$s…，实际是 %3\$s…）",
                entry.name, install.sha256.take(12), digest.take(12),
            )
        }
        val staging = File(root, ".${entry.id}-staging")
        staging.deleteRecursively()
        val site = File(staging, "site").apply { mkdirs() }
        var copied = 0
        ZipInputStream(archive.inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.forEach { member ->
                val name = member.name.removePrefix(install.strip)
                if (member.isDirectory || name == member.name && install.strip.isNotEmpty()) return@forEach
                val target = targetFor(name, install) ?: return@forEach
                val file = File(site, target).canonicalFile
                check(file.path.startsWith(site.canonicalPath + File.separator)) {
                    CoreText.t("archive member escapes the install folder: %1\$s", "压缩包成员超出了安装文件夹：%1\$s", member.name)
                }
                file.parentFile?.mkdirs()
                file.outputStream().use { zip.copyTo(it) }
                copied++
            }
        }
        check(copied > 0) { CoreText.t("the archive for %1\$s holds none of %2\$s", "%1\$s 的压缩包里没有 %2\$s 中的任何内容", entry.name, install.paths) }
        return staging
    }

    /** Records that [entry] is fully installed, after its packages are in as well. */
    fun markInstalled(entry: PluginCatalogue.Entry, now: Long = System.currentTimeMillis()) {
        InstallRecord.forCatalogue(entry, now)?.let { record ->
            val recordFile = File(folderFor(entry.id), RECORD_FILE)
            val recordTemp = File(recordFile.parentFile, "$RECORD_FILE.tmp")
            recordTemp.writeText(record.toJson().write() + "\n")
            check(recordTemp.renameTo(recordFile)) { CoreText.t("could not record where %1\$s came from", "无法记录 %1\$s 的来源", entry.name) }
        }
        // Written beside and renamed over, so a kill never leaves an empty version file that
        // reads as an installed plugin of no version.
        val target = File(folderFor(entry.id), VERSION_FILE)
        val temporary = File(target.parentFile, "$VERSION_FILE.tmp")
        temporary.writeText(entry.install?.version.orEmpty())
        check(temporary.renameTo(target)) { CoreText.t("could not record that %1\$s is installed", "无法记录 %1\$s 已安装", entry.name) }
    }

    /**
     * What the app knows about the installed [id]: its record if it was written, otherwise one
     * rebuilt from the version file and, when that version is the one [entry] pins, from [entry].
     * An install from before records, at a version the catalogue no longer pins, has a version and
     * nothing else: its source is unknown and it cannot be checked.
     */
    fun record(id: String, entry: PluginCatalogue.Entry?): InstallRecord? {
        val folder = folderFor(id)
        File(folder, RECORD_FILE).takeIf { it.isFile }?.let { file ->
            val parsed = runCatching { InstallRecord.fromJson(Json.parse(file.readText()) as Json.Obj) }
            parsed.getOrNull()?.let { return it }
        }
        val version = File(folder, VERSION_FILE).takeIf { it.isFile }?.readText()?.trim() ?: return null
        val pinned = entry?.install
        if (entry != null && pinned != null && pinned.version == version) {
            return InstallRecord.forCatalogue(entry, 0L)?.copy(verified = "catalogue-pin")
        }
        return InstallRecord(
            name = entry?.name ?: id, version = version, source = pinned?.source.orEmpty(),
            upstream = entry?.upstream?.let { ref ->
                when (ref) {
                    is UpstreamRef.PyPI -> ref.project
                    is UpstreamRef.GitHub -> ref.repo
                    is UpstreamRef.Chaquopy -> ref.name
                }
            },
            archive = "", sha256 = "", verified = "not-recorded", installedAtEpochMs = 0L,
        )
    }

    /** Deletes [id], everything it brought, and the version kept to go back to. Returns the bytes freed. */
    fun remove(id: String): Long {
        val folder = folderFor(id)
        val bytes = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() } +
            previousFolder(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        folder.deleteRecursively()
        previousFolder(id).deleteRecursively()
        trialNote(id).delete()
        return bytes
    }

    /** Where an archive member goes inside `site`, or null when it is not part of the code. */
    private fun targetFor(name: String, install: PluginCatalogue.Install): String? {
        for (path in install.paths) {
            if (path.isEmpty()) {
                // The code is the whole archive root, installed as a package of its own name.
                val importName = install.importName ?: return null
                return "$importName/$name"
            }
            if (name == path) return path.substringAfterLast('/')
            if (name.startsWith("$path/")) return path.substringAfterLast('/') + "/" + name.removePrefix("$path/")
        }
        return null
    }

    private companion object {
        val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,80}")
        const val VERSION_FILE = "installed-version"
        const val RECORD_FILE = "install.json"

        /** Folders [recover] has already run for in this process. */
        val recoveredRoots: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    }
}
