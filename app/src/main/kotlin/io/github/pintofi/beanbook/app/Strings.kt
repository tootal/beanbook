package io.github.pintofi.beanbook.app

import androidx.annotation.StringRes
import io.github.pintofi.beanbook.app.storage.ContextHolder

/**
 * Words for code that runs outside composition: the setup, the controllers and the state holders
 * that build a message and hand it to a screen.
 *
 * The application installs the context at start-up ([ContextHolder]), so this works from any of
 * them. A screen that is already composing should ask for its words with `stringResource`, which
 * follows a language change; a message built here is fixed when it is built.
 */
object Strings {

    fun get(@StringRes id: Int, vararg args: Any?): String =
        if (args.isEmpty()) {
            ContextHolder.require().getString(id)
        } else {
            ContextHolder.require().getString(id, *args)
        }

    fun quantity(@StringRes id: Int, quantity: Int, vararg args: Any?): String =
        ContextHolder.require().resources.getQuantityString(id, quantity, *args)
}
