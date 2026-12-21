package io.github.pintofi.beanbook.core.domain

import java.util.Locale

/**
 * Words for the pure-JVM modules, which have no Android resources to read.
 *
 * Every call carries both languages, so a message and its translation sit together and a reviewer
 * sees them side by side. The language follows [Locale.getDefault], which the app sets from the
 * language chosen in Settings, so nothing has to be wired up at start-up.
 */
object CoreText {

    /** True when the person reads Chinese. */
    val chinese: Boolean get() = Locale.getDefault().language == "zh"

    /** The wording in the language being read. */
    fun pick(en: String, zh: String): String = if (chinese) zh else en

    /**
     * @param en the English wording, with `%1$s`-style placeholders
     * @param zh the Chinese wording, with the same placeholders
     */
    fun t(en: String, zh: String, vararg args: Any?): String {
        val pattern = pick(en, zh)
        return if (args.isEmpty()) pattern else String.format(Locale.getDefault(), pattern, *args)
    }
}
