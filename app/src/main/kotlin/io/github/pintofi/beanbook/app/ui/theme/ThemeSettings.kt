package io.github.pintofi.beanbook.app.ui.theme

import java.io.File
import io.github.pintofi.beanbook.app.ui.BottomTab
import io.github.pintofi.beanbook.app.ui.BottomTabs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How the user wants the app to look, remembered between launches.
 *
 * A plain file rather than DataStore or SharedPreferences: it is a few small values, it is read
 * once at startup on the main thread before anything is drawn, and adding an asynchronous
 * store for that would mean a frame of the wrong theme while it loaded.
 *
 * Kept outside the project tree, like the rest of the app's own state — a display preference belongs to
 * the device, not to a ledger. It travels in a backup only when the person ticks it there, never in a mirror.
 *
 * One `key=value` line each, so a value can be added without moving the others. The first version
 * was two bare lines (the theme, then dynamic colour) and is still read.
 */
class ThemeSettings(stateDir: File) {

    private val file = File(stateDir, "appearance")

    private val _choice = MutableStateFlow(ThemeChoice.SYSTEM)
    val choice: StateFlow<ThemeChoice> = _choice.asStateFlow()

    /** What a project with no choice of its own gets: dynamic colour, unless an earlier version turned it off. */
    private var defaultColour: ProjectColour = ProjectColour.Dynamic

    private val _projectColours = MutableStateFlow<Map<String, ProjectColour>>(emptyMap())

    /** The colour each project chose for itself, by project id. */
    val projectColours: StateFlow<Map<String, ProjectColour>> = _projectColours.asStateFlow()

    /** The colour of [projectId], or the default one when it has not chosen (or there is no project). */
    fun colourOf(projectId: String?): ProjectColour = projectId?.let { _projectColours.value[it] } ?: defaultColour

    private val _comfort = MutableStateFlow(Comfort())

    /** The reading-comfort options: contrast, figure size, row density, motion, and how changes are marked. */
    val comfort: StateFlow<Comfort> = _comfort.asStateFlow()

    private val _language = MutableStateFlow(AppLanguage.SYSTEM)

    /** Display language chosen in Appearance; [AppLanguage.SYSTEM] follows Android's locale. */
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    private val _allowScreenshots = MutableStateFlow(true)

    /** Whether screenshots, screen recording, and recent-apps previews are allowed. */
    val allowScreenshots: StateFlow<Boolean> = _allowScreenshots.asStateFlow()

    private val _addEntryInMenu = MutableStateFlow(true)

    /**
     * Whether New entry lives in the top-right + menu instead of a floating button.
     * On by default: on a phone the ledgers are mostly read, and the menu keeps the page clear.
     */
    val addEntryInMenu: StateFlow<Boolean> = _addEntryInMenu.asStateFlow()

    private val _defaultReports = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * Which report each project's Reports tab opens on, by project id. An absent entry follows the
     * ledger's own `default-page` option, so a project keeps working without a line here.
     */
    val defaultReports: StateFlow<Map<String, String>> = _defaultReports.asStateFlow()

    /** The report [projectId] opens on; empty means the ledger's own default page. */
    fun defaultReportOf(projectId: String?): String = projectId?.let { _defaultReports.value[it] }.orEmpty()

    /** Sets [projectId]'s opening report by [DefaultReport] name; empty removes the choice. */
    fun setDefaultReport(projectId: String, key: String) {
        val clean = key.trim()
        _defaultReports.value = if (clean.isEmpty()) {
            _defaultReports.value - projectId
        } else {
            _defaultReports.value + (projectId to clean)
        }
        write()
    }

    private val _bottomTabs = MutableStateFlow<Map<String, List<BottomTab>>>(emptyMap())

    /**
     * The bottom navigation each project configured, by project id. An absent entry means the
     * original five built-in destinations; custom tabs and hidden built-ins live here only.
     */
    val bottomTabs: StateFlow<Map<String, List<BottomTab>>> = _bottomTabs.asStateFlow()

    /** The bottom tabs for [projectId], falling back to the built-in layout. */
    fun bottomTabsOf(projectId: String?): List<BottomTab> =
        projectId?.let { _bottomTabs.value[it] } ?: BottomTabs.DEFAULT

    /** Replaces [projectId]'s bottom tabs; the default layout is stored as absence. */
    fun setBottomTabs(projectId: String, tabs: List<BottomTab>) {
        val clean = BottomTabs.sanitize(tabs)
        _bottomTabs.value = if (clean == BottomTabs.DEFAULT) {
            _bottomTabs.value - projectId
        } else {
            _bottomTabs.value + (projectId to clean)
        }
        write()
    }

    init {
        load()
    }

    /**
     * Reads the file again, for when something else has replaced it (a restored backup). Without it the next
     * change made here would write the old values back over the restored ones.
     */
    fun reload() {
        _choice.value = ThemeChoice.SYSTEM
        _comfort.value = Comfort()
        _language.value = AppLanguage.SYSTEM
        _allowScreenshots.value = true
        _addEntryInMenu.value = true
        _defaultReports.value = emptyMap()
        _bottomTabs.value = emptyMap()
        defaultColour = ProjectColour.Dynamic
        _projectColours.value = emptyMap()
        load()
    }

    private fun load() {
        // An unreadable or hand-edited file falls back to the defaults rather than failing
        // to start: nothing here is worth refusing to launch over.
        runCatching {
            if (file.isFile) {
                val lines = file.readLines()
                if (lines.any { '=' in it }) readKeyed(lines) else readLegacy(lines)
            }
        }
    }

    private fun readLegacy(lines: List<String>) {
        _choice.value = lines.getOrNull(0)?.let(::choiceNamed) ?: ThemeChoice.SYSTEM
        defaultColour = if (lines.getOrNull(1)?.toBooleanStrictOrNull() == false) {
            ProjectColour.Palette(AccentPalette.TEAL)
        } else {
            ProjectColour.Dynamic
        }
    }

    private fun readKeyed(lines: List<String>) {
        val projects = mutableMapOf<String, ProjectColour>()
        val reports = mutableMapOf<String, String>()
        val tabs = mutableMapOf<String, List<BottomTab>>()
        var dynamic = true
        var accent = AccentPalette.TEAL
        lines.forEach { line ->
            val key = line.substringBefore('=').trim()
            val value = line.substringAfter('=', "").trim()
            when {
                key == "theme" -> _choice.value = choiceNamed(value) ?: ThemeChoice.SYSTEM
                key == "dynamic" -> dynamic = value.toBooleanStrictOrNull() ?: true
                key == "contrast" -> _comfort.value = _comfort.value.copy(highContrast = value == "high")
                key == "figures" -> _comfort.value = _comfort.value.copy(largeFigures = value == "large")
                key == "rows" -> _comfort.value = _comfort.value.copy(compactRows = value == "compact")
                key == "motion" -> _comfort.value = _comfort.value.copy(reduceMotion = value == "reduced")
                key == "changes" ->
                    _comfort.value = _comfort.value.copy(changeMarks = ChangeMarks.named(value) ?: ChangeMarks.SUBTLE)
                key == "accent" -> accent = AccentPalette.named(value) ?: AccentPalette.TEAL
                key == "language" -> _language.value = AppLanguage.named(value) ?: AppLanguage.SYSTEM
                key == "screenshots" -> _allowScreenshots.value = value.toBooleanStrictOrNull() ?: true
                key == "addEntryInMenu" -> _addEntryInMenu.value = value.toBooleanStrictOrNull() ?: true
                key.startsWith(PROJECT_PREFIX) ->
                    colourNamed(value)?.let { projects[key.removePrefix(PROJECT_PREFIX)] = it }
                key.startsWith(REPORT_PREFIX) ->
                    if (value.isNotEmpty()) reports[key.removePrefix(REPORT_PREFIX)] = value
                key.startsWith(TABS_PREFIX) ->
                    BottomTabs.decode(value)?.takeIf { it != BottomTabs.DEFAULT }?.let {
                        tabs[key.removePrefix(TABS_PREFIX)] = it
                    }
            }
        }
        // The two app-wide lines an earlier version wrote now only say what a project with no choice gets.
        defaultColour = if (dynamic) ProjectColour.Dynamic else ProjectColour.Palette(accent)
        _projectColours.value = projects
        _defaultReports.value = reports
        _bottomTabs.value = tabs
    }

    private fun colourNamed(name: String): ProjectColour? =
        if (name == DYNAMIC) ProjectColour.Dynamic else AccentPalette.named(name)?.let { ProjectColour.Palette(it) }

    private fun choiceNamed(name: String) = ThemeChoice.entries.firstOrNull { it.name == name }

    fun setChoice(choice: ThemeChoice) {
        _choice.value = choice
        write()
    }

    fun setComfort(comfort: Comfort) {
        _comfort.value = comfort
        write()
    }

    fun setLanguage(language: AppLanguage) {
        _language.value = language
        write()
    }

    fun setAllowScreenshots(allow: Boolean) {
        _allowScreenshots.value = allow
        write()
    }

    fun setAddEntryInMenu(inMenu: Boolean) {
        _addEntryInMenu.value = inMenu
        write()
    }

    /** Gives [projectId] its colour: the wallpaper's, or one of the palettes. */
    fun setProjectColour(projectId: String, colour: ProjectColour) {
        _projectColours.value = _projectColours.value + (projectId to colour)
        write()
    }

    private fun write() {
        runCatching {
            file.parentFile?.mkdirs()
            val text = buildString {
                appendLine("theme=${_choice.value.name}")
                // The default for a project with no line of its own, in the two keys earlier versions wrote.
                val default = defaultColour
                appendLine("dynamic=${default is ProjectColour.Dynamic}")
                appendLine("accent=${(default as? ProjectColour.Palette)?.palette?.name ?: AccentPalette.TEAL.name}")
                val comfort = _comfort.value
                appendLine("contrast=${if (comfort.highContrast) "high" else "normal"}")
                appendLine("figures=${if (comfort.largeFigures) "large" else "normal"}")
                appendLine("rows=${if (comfort.compactRows) "compact" else "comfortable"}")
                appendLine("motion=${if (comfort.reduceMotion) "reduced" else "system"}")
                appendLine("changes=${comfort.changeMarks.name}")
                appendLine("language=${_language.value.name}")
                appendLine("screenshots=${_allowScreenshots.value}")
                appendLine("addEntryInMenu=${_addEntryInMenu.value}")
                _projectColours.value.toSortedMap().forEach { (id, colour) ->
                    val name = if (colour is ProjectColour.Palette) colour.palette.name else DYNAMIC
                    appendLine("$PROJECT_PREFIX$id=$name")
                }
                _defaultReports.value.toSortedMap().forEach { (id, report) ->
                    appendLine("$REPORT_PREFIX$id=$report")
                }
                _bottomTabs.value.toSortedMap().forEach { (id, tabs) ->
                    appendLine("$TABS_PREFIX$id=${BottomTabs.encode(tabs)}")
                }
            }
            file.writeText(text)
        }
    }

    companion object {
        private const val PROJECT_PREFIX = "project."
        private const val REPORT_PREFIX = "report."
        private const val TABS_PREFIX = "tabs."
        private const val DYNAMIC = "DYNAMIC"
        private const val APPEARANCE_FILE = "appearance"

        /** Synchronously reads the persisted language choice for `Activity.attachBaseContext`. */
        fun readLanguage(stateDir: File): AppLanguage = runCatching {
            val f = File(stateDir, APPEARANCE_FILE)
            if (!f.isFile) return@runCatching AppLanguage.SYSTEM
            val value = f.readLines()
                .firstOrNull { it.substringBefore('=').trim() == "language" }
                ?.substringAfter('=', "")
                ?.trim()
            AppLanguage.named(value) ?: AppLanguage.SYSTEM
        }.getOrDefault(AppLanguage.SYSTEM)
    }
}
