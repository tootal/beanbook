package io.github.pintofi.beanbook.app.plugins

/** The steps of a catalogue install, in the order they happen. */
enum class InstallStage {
    /** Accepted; the work has not reported anything yet. */
    PREPARING,

    /** Asking the package indexes what the plugin needs, one requirement at a time. */
    RESOLVING,

    /** Fetching the plugin's own archive. */
    DOWNLOADING_PLUGIN,

    /** Fetching and unpacking the Python packages the plugin needs. */
    INSTALLING_PACKAGES,

    /** Files are in place; the engine is restarting and the ledger being read again. */
    ACTIVATING,
}

/**
 * How far a catalogue install has got, for the screen that started it.
 *
 * The bytes count what the network has delivered for the current item; [totalBytes] is zero
 * when the server gave no length, in which case there is nothing honest to show as a fraction.
 */
data class CatalogueInstallProgress(
    val stage: InstallStage = InstallStage.PREPARING,
    /** The plugin or package this step is about; blank when the step has no single subject. */
    val item: String = "",
    /** Position of [item] among the items of this stage, 1-based; zero when there is only one step. */
    val index: Int = 0,
    val count: Int = 0,
    val doneBytes: Long = 0L,
    val totalBytes: Long = 0L,
) {
    /** 0..1 while a length is known; null asks for an indeterminate bar rather than a made-up number. */
    val fraction: Float?
        get() = if (totalBytes > 0L) (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null
}