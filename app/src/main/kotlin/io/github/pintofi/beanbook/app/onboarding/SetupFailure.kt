package io.github.pintofi.beanbook.app.onboarding

import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings

/**
 * Says in plain words what Beancount objected to in the ledger the setup wrote.
 *
 * Beancount's own messages name a file and a line, and during setup the person cannot open the
 * files, so the position is dropped and the message is turned into what to change on which step.
 * A message not recognised is still shown, without its position.
 */
object SetupFailure {

    private val POSITION = Regex("""^\S+\.beancount:\d+\s+""")

    private val RULES: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("""Invalid currency (\S+) for account '(.+?)'""") to {
            Strings.get(R.string.setup_fail_currency_not_allowed, it.groupValues[2], it.groupValues[1])
        },
        Regex("""Invalid reference to unknown account '(.+?)'""") to {
            Strings.get(R.string.setup_fail_unknown_account, it.groupValues[1])
        },
        Regex("""Duplicate open directive for (.+)""") to {
            Strings.get(R.string.setup_fail_duplicate_open, it.groupValues[1].trim())
        },
        Regex("""Duplicate commodity directive for '?(.+?)'?$""") to {
            Strings.get(R.string.setup_fail_duplicate_commodity, it.groupValues[1])
        },
        Regex("""(?:Unknown currency|Missing Commodity directive for) '?(\S+?)'?$""") to {
            Strings.get(R.string.setup_fail_unknown_currency, it.groupValues[1])
        },
        Regex("""Non-leaf account '(.+?)' has postings""") to {
            Strings.get(R.string.setup_fail_non_leaf, it.groupValues[1])
        },
        Regex("""Balance failed for '(.+?)': expected (.+?) != accumulated (.+)""") to {
            Strings.get(
                R.string.setup_fail_balance,
                it.groupValues[1],
                it.groupValues[2],
                it.groupValues[3],
            )
        },
        Regex("""Transaction does not balance""") to {
            Strings.get(R.string.setup_fail_unbalanced)
        },
    )

    /** One plain sentence for the first problem, and a count when there were more. */
    fun explain(errors: List<String>): String {
        if (errors.isEmpty()) return Strings.get(R.string.setup_fail_could_not_read)
        val first = describe(errors.first())
        val more = errors.size - 1
        return if (more > 0) Strings.get(R.string.setup_fail_and_more, first, more.toString()) else first
    }

    private fun describe(raw: String): String {
        val message = raw.replace(POSITION, "").trim()
        for ((pattern, say) in RULES) pattern.find(message)?.let { return say(it) }
        return Strings.get(R.string.setup_fail_beancount_reported, message)
    }
}
