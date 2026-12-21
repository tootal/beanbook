package io.github.pintofi.beanbook.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.core.domain.AccountNames
import io.github.pintofi.beanbook.core.domain.AccountProblem

/**
 * What is wrong with a typed account name, in the app's language.
 *
 * The rules live in core-domain, which has no words of its own to look up, so its [AccountProblem.describe]
 * stays English for anything that is not a screen; a screen says them here instead.
 */
@Composable
internal fun AccountProblem.describeHere(roots: AccountNames = AccountNames.DEFAULT): String = when (this) {
    AccountProblem.UnknownRoot -> stringResource(
        R.string.account_problem_unknown_root,
        roots.assets,
        roots.liabilities,
        roots.equity,
        roots.income,
        roots.expenses,
    )
    is AccountProblem.NoName -> stringResource(R.string.account_problem_no_name, root)
    is AccountProblem.BadComponent -> stringResource(R.string.account_problem_bad_component, text)
    AccountProblem.EmptyComponent -> stringResource(R.string.account_problem_empty_component)
    is AccountProblem.Duplicate -> stringResource(R.string.account_problem_duplicate, name)
}
