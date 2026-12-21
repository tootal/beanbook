package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.core.domain.PageStyle
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings

/** What a page style is called on screen. The review's style control lists every entry of [PageStyle]. */
internal fun PageStyle.label(): String = when (this) {
    PageStyle.COLOUR -> Strings.get(R.string.page_style_colour)
    PageStyle.DOCUMENT -> Strings.get(R.string.page_style_document)
    PageStyle.GREYSCALE -> Strings.get(R.string.page_style_greyscale)
    PageStyle.BLACK_AND_WHITE -> Strings.get(R.string.page_style_black_and_white)
}
