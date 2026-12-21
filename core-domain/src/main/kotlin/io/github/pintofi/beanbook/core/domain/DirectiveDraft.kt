package io.github.pintofi.beanbook.core.domain

/**
 * The non-transaction directives, as the UI composes them.
 *
 * A ledger needs editors for *all* the directive types it uses, not just
 * transactions: a ledger where you can add a payment but not open the account it pays from
 * is not a usable ledger. Each type renders itself and validates itself, sharing
 * [BeancountText] so quoting and account rules cannot drift apart.
 */
sealed interface DirectiveDraft {

    val date: String

    /**
     * The exact text that will be written. Shown to the user before it is.
     *
     * @param currencyColumn where a figure is aligned, which is the ledger's own `currency-column`
     *   (Fava's option) and not a fixed 61: a file kept at column 80 gets its balance and price
     *   lines at column 80 too, in line with the transactions around them (#49).
     */
    fun render(currencyColumn: Int = ALIGN_COLUMN): String

    fun validate(): List<DraftProblem>

    /** What the type is called in the UI. */
    val label: String

    // --- accounts -------------------------------------------------------------------

    /**
     * `2026-09-01 open Assets:Cash USD`
     *
     * Beancount requires an account to be opened before use, so this is the directive
     * people need first and most often.
     */
    data class Open(
        override val date: String,
        val account: String,
        val currencies: List<String> = emptyList(),
        val bookingMethod: String? = null,
        /** Metadata under the directive, as many keys as the person gives: `institution: "Bank"`. */
        val metadata: Map<String, String> = emptyMap(),
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Open account", "开户")

        override fun render(currencyColumn: Int): String = buildString {
            append(date).append(" open ").append(account)
            if (currencies.isNotEmpty()) append(' ').append(currencies.joinToString(","))
            bookingMethod?.takeIf { it.isNotBlank() }
                ?.let { append(' ').append(BeancountText.quote(it)) }
            append('\n')
            append(renderMetadata(metadata))
        }

        override fun validate(): List<DraftProblem> = buildList {
            addAll(commonChecks(date, account))
            currencies.filterNot { BeancountText.CURRENCY.matches(it) }
                .forEach { add(DraftProblem.InvalidCurrency(it)) }
            addAll(metadataProblems(metadata))
        }
    }

    /** `2026-09-01 close Assets:Cash` */
    data class Close(override val date: String, val account: String) : DirectiveDraft {
        override val label get() = CoreText.t("Close account", "关闭账户")
        override fun render(currencyColumn: Int): String = "$date close $account\n"
        override fun validate(): List<DraftProblem> = commonChecks(date, account)
    }

    // --- assertions and corrections ---------------------------------------------------

    /**
     * `2026-09-01 balance Assets:Cash   120.00 USD`
     *
     * An assertion, not an adjustment: if it disagrees with the ledger, Beancount reports
     * an error rather than moving money to make it true.
     */
    data class Balance(
        override val date: String,
        val account: String,
        val amount: Amount?,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Balance assertion", "余额断言")

        override fun render(currencyColumn: Int): String {
            val left = "$date balance $account"
            val right = amount?.let { "${it.number.toPlainString()} ${it.currency}" } ?: ""
            return BeancountText.alignRight(left, right, currencyColumn) + "\n"
        }

        override fun validate(): List<DraftProblem> = buildList {
            addAll(commonChecks(date, account))
            if (amount == null) add(DraftProblem.MissingAmount)
        }
    }

    /**
     * `2026-09-01 pad Assets:Cash Equity:Opening-Balances`
     *
     * Inserts whatever is needed to make the *next* balance assertion pass — the one
     * directive that does move money, which is why the UI must never add it silently.
     */
    data class Pad(
        override val date: String,
        val account: String,
        val sourceAccount: String,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Pad", "补齐")
        override fun render(currencyColumn: Int): String = "$date pad $account $sourceAccount\n"
        override fun validate(): List<DraftProblem> = buildList {
            addAll(commonChecks(date, account))
            if (!BeancountText.ACCOUNT.matches(sourceAccount)) {
                add(DraftProblem.InvalidAccount(sourceAccount))
            }
        }
    }

    // --- notes, prices, documents -----------------------------------------------------

    /** `2026-09-01 note Assets:Cash "text"` */
    data class Note(
        override val date: String,
        val account: String,
        val text: String,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Note", "备注")
        override fun render(currencyColumn: Int): String = "$date note $account ${BeancountText.quote(text)}\n"
        override fun validate(): List<DraftProblem> = buildList {
            addAll(commonChecks(date, account))
            if (text.isBlank()) add(DraftProblem.MissingText("note", "备注"))
        }
    }

    /** `2026-09-01 price ACME  12.50 USD` */
    data class Price(
        override val date: String,
        val commodity: String,
        val amount: Amount?,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Price", "价格")

        override fun render(currencyColumn: Int): String {
            val left = "$date price $commodity"
            val right = amount?.let { "${it.number.toPlainString()} ${it.currency}" } ?: ""
            return BeancountText.alignRight(left, right, currencyColumn) + "\n"
        }

        override fun validate(): List<DraftProblem> = buildList {
            if (!BeancountText.DATE.matches(date)) add(DraftProblem.InvalidDate(date))
            if (!BeancountText.CURRENCY.matches(commodity)) {
                add(DraftProblem.InvalidCurrency(commodity))
            }
            if (amount == null) add(DraftProblem.MissingAmount)
        }
    }

    /** `2026-09-01 document Assets:Cash "documents/receipt.pdf"` */
    data class Document(
        override val date: String,
        val account: String,
        val path: String,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Document", "文档")
        override fun render(currencyColumn: Int): String =
            "$date document $account ${BeancountText.quote(path)}\n"

        override fun validate(): List<DraftProblem> = buildList {
            addAll(commonChecks(date, account))
            if (path.isBlank()) add(DraftProblem.MissingText("document path", "文档路径"))
            // A document link that escapes the project would break on export
            // (invariant 5), so it is refused at entry rather than discovered later.
            if (path.startsWith("/") || path.contains("..")) {
                add(DraftProblem.PathOutsideProject(path))
            }
        }
    }

    /** `2026-09-01 event "location" "Berlin"` */
    data class Event(
        override val date: String,
        val type: String,
        val description: String,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Event", "事件")
        override fun render(currencyColumn: Int): String =
            "$date event ${BeancountText.quote(type)} ${BeancountText.quote(description)}\n"

        override fun validate(): List<DraftProblem> = buildList {
            if (!BeancountText.DATE.matches(date)) add(DraftProblem.InvalidDate(date))
            if (type.isBlank()) add(DraftProblem.MissingText("event type", "事件类型"))
            if (description.isBlank()) add(DraftProblem.MissingText("event description", "事件描述"))
        }
    }

    /** `2026-09-01 commodity ACME` */
    data class Commodity(
        override val date: String,
        val currency: String,
        /** Metadata under the directive, such as the `name` a `commodity_attr` ledger requires. */
        val metadata: Map<String, String> = emptyMap(),
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Commodity", "标的物")
        override fun render(currencyColumn: Int): String =
            "$date commodity $currency\n" + renderMetadata(metadata)

        override fun validate(): List<DraftProblem> = buildList {
            if (!BeancountText.DATE.matches(date)) add(DraftProblem.InvalidDate(date))
            if (!BeancountText.CURRENCY.matches(currency)) {
                add(DraftProblem.InvalidCurrency(currency))
            }
            addAll(metadataProblems(metadata))
        }
    }

    /** `2026-09-01 query "name" "SELECT ..."` */
    data class Query(
        override val date: String,
        val name: String,
        val query: String,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Query", "查询")
        override fun render(currencyColumn: Int): String =
            "$date query ${BeancountText.quote(name)} ${BeancountText.quote(query)}\n"

        override fun validate(): List<DraftProblem> = buildList {
            if (!BeancountText.DATE.matches(date)) add(DraftProblem.InvalidDate(date))
            if (name.isBlank()) add(DraftProblem.MissingText("query name", "查询名称"))
            if (query.isBlank()) add(DraftProblem.MissingText("query", "查询"))
        }
    }

    /**
     * `2026-09-01 custom "budget" Expenses:Food "monthly" 400.00 USD`
     *
     * Beancount does not interpret custom directives, and neither do we: the values are
     * written through verbatim, quoted only where they are strings.
     */
    data class Custom(
        override val date: String,
        val type: String,
        val values: List<String>,
    ) : DirectiveDraft {
        override val label get() = CoreText.t("Custom", "自定义")

        // The reader accepts any non-ASCII text as an account, so a value like "Größe:XL" would be
        // written bare and read back as a bad account. Beancount's own rule decides what is bare.
        private fun isAccountValue(value: String) =
            value.all { it.code < 128 } || AccountName.problems(value).isEmpty()

        override fun render(currencyColumn: Int): String = buildString {
            append(date).append(" custom ").append(BeancountText.quote(type))
            values.filter { it.isNotBlank() }.forEach { value ->
                // Accounts, numbers, dates and currencies are bare; anything else is a
                // string. Quoting an account would change its meaning.
                val bare = (BeancountText.ACCOUNT.matches(value) && isAccountValue(value)) ||
                    BeancountText.DATE.matches(value) ||
                    value.toBigDecimalOrNull() != null ||
                    BeancountText.CURRENCY.matches(value)
                append(' ').append(if (bare) value else BeancountText.quote(value))
            }
            append('\n')
        }

        override fun validate(): List<DraftProblem> = buildList {
            if (!BeancountText.DATE.matches(date)) add(DraftProblem.InvalidDate(date))
            if (type.isBlank()) add(DraftProblem.MissingText("custom type", "自定义类型"))
        }
    }

    companion object {
        const val ALIGN_COLUMN = 61

        // No leading zero: `0123` read back as a number is 123, and an account number must stay itself.
        private val NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?""")
        private val KEY = Regex("""[a-z][a-zA-Z0-9\-_]*""")

        /**
         * The metadata lines under a directive, one per key with a value, in the order given.
         * Numbers stay numbers (`precision: 2` is read back as a number, not text); everything
         * else is a quoted string.
         */
        private fun renderMetadata(metadata: Map<String, String>): String = buildString {
            for ((key, value) in metadata) {
                if (value.isBlank()) continue
                append("  $key: ${renderMetadataValue(value)}\n")
            }
        }

        /** One metadata value: a number bare, anything else a quoted string. */
        fun renderMetadataValue(value: String): String =
            if (NUMBER.matches(value.trim())) value.trim() else BeancountText.quote(value.trim())

        fun isMetadataKey(key: String): Boolean = KEY.matches(key)

        /** A key that is not a Beancount metadata key would write a line the parser rejects. */
        private fun metadataProblems(metadata: Map<String, String>): List<DraftProblem> =
            metadata.filterValues { it.isNotBlank() }.keys
                .filterNot { KEY.matches(it) }
                .map { DraftProblem.MissingText("a valid name for \"$it\"", "\u201c$it\u201d 的有效名称") }

        private fun commonChecks(date: String, account: String): List<DraftProblem> = buildList {
            if (!BeancountText.DATE.matches(date)) add(DraftProblem.InvalidDate(date))
            if (!BeancountText.ACCOUNT.matches(account)) add(DraftProblem.InvalidAccount(account))
        }

        private fun String.toBigDecimalOrNull(): java.math.BigDecimal? =
            runCatching { java.math.BigDecimal(this) }.getOrNull()
    }
}
