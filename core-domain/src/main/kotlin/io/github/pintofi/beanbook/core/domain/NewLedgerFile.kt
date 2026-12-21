package io.github.pintofi.beanbook.core.domain

/**
 * Checks the name a person gives a new ledger file, before an `include` line for it is shown.
 *
 * The name is a path **relative to the folder of the main file**, because that is what an `include`
 * in the main file means. Nothing is assumed about what the files are called: any name works.
 * What is refused is what would put the file somewhere the project does not own, or make the
 * written `include` line mean something else (a quote, a glob character).
 */
object NewLedgerFile {

    sealed interface Result {
        data class Ok(val path: String) : Result
        data class Problem(val message: String) : Result
    }

    /**
     * @param existing the paths, relative to the main file's folder, that the ledger already reads
     * (the main file included), compared without regard to case.
     */
    fun check(input: String, existing: Collection<String>): Result {
        val path = input.trim()
        if (path.isEmpty()) return Result.Problem(CoreText.t("Give the file a name.", "给这个文件起个名字。"))
        if (path.any { it.isISOControl() || it in "\"\\*?[]" }) {
            return Result.Problem(
                CoreText.t(
                    "Leave out quotes, backslashes and the characters * ? [ ].",
                    "不要用引号、反斜杠以及 * ? [ ] 这些字符。",
                )
            )
        }
        if (path.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(path)) {
            return Result.Problem(
                CoreText.t(
                    "Write the place from the main file's folder, not from the root.",
                    "请从主文件所在的文件夹写起，不要从根目录写起。",
                )
            )
        }
        val parts = path.split('/')
        if (path.endsWith("/") || parts.any { it.isEmpty() || it == "." || it == ".." }) {
            return Result.Problem(
                CoreText.t(
                    "Use a file name, with folders from the main file's folder; no \"..\".",
                    "请用文件名，加上从主文件文件夹算起的目录；不要用 \"..\"。",
                )
            )
        }
        if (existing.any { it.equals(path, ignoreCase = true) }) {
            return Result.Problem(
                CoreText.t(
                    "The ledger already reads this file. Pick it from the list.",
                    "账本已经在读这个文件了。请从列表里选。",
                )
            )
        }
        return Result.Ok(path)
    }
}
