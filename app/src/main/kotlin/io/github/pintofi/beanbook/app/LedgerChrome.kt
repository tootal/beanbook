package io.github.pintofi.beanbook.app

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationItemColors
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.pintofi.beanbook.app.ui.BottomTab
import io.github.pintofi.beanbook.app.ui.LedgerHairline
import io.github.pintofi.beanbook.app.ui.theme.BeancountTheme
import io.github.pintofi.beanbook.app.ui.theme.MotionRole
import io.github.pintofi.beanbook.app.ui.theme.rememberAnimationsEnabled

// The app's chrome around the destinations: the bar and the rail. Split out of LedgerApp.kt
// and AppChrome.kt so the shell stays a list of decisions rather than a wall of components.

/**
 * A destination's icon, with the rule that marks the one you are on.
 *
 * The rule grows from the centre rather than fading in: it is the same gesture as the column
 * rule drawing down a surface, at the size of a tab, so moving between destinations reads as
 * the same app doing the same thing. Material's filled pill is replaced rather than recoloured
 * -- a lozenge under a column of figures is the loudest thing on the screen, and this design
 * marks things with rules.
 */
@Composable
internal fun DestinationMark(icon: ImageVector, selected: Boolean) {
    val colour = BeancountTheme.ledger.rule
    val animate = rememberAnimationsEnabled()
    val extent by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        // The expressive control spring: the mark is the bar's selection indicator, a control
        // and not a figure, so it may land with the scheme's small overshoot.
        animationSpec = if (animate) MotionRole.control() else snap(),
        label = stringResource(R.string.destination),
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(
            modifier = Modifier
                .width(20.dp)
                .height(2.dp)
                .clearAndSetSemantics { },
        ) {
            if (extent > 0f) {
                drawRect(
                    color = colour.copy(alpha = extent.coerceIn(0f, 1f)),
                    topLeft = Offset(x = size.width * (1f - extent) / 2f, y = 0f),
                    size = Size(size.width * extent, size.height),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Icon(icon, contentDescription = null)
    }
}

/**
 * A destination's label, which never clips.
 *
 * At 200% text the bar used to become a scrolling row of words with no icons, and "More" was
 * cut to "M" (device audit 2026-10-10). Now every destination keeps its icon, and its label is
 * capped at one and a half times its normal size and then shrunk, if it still has to be, to fit
 * the width its item has: five words that all fit beat five that do not.
 */
@Composable
private fun DestinationLabel(text: String) {
    val scale = LocalDensity.current.fontScale
    val base = MaterialTheme.typography.labelMedium.fontSize.value
    // In sp, which the system multiplies by the font scale again: so this is the size that,
    // once scaled, is at most LABEL_SCALE_CAP times the label's normal size.
    val capped = base * minOf(scale, LABEL_SCALE_CAP) / scale
    Text(
        text,
        maxLines = 1,
        softWrap = false,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelMedium,
        autoSize = TextAutoSize.StepBased(
            minFontSize = (capped * LABEL_MIN_FRACTION).sp,
            maxFontSize = capped.sp,
            stepSize = 0.5.sp,
        ),
    )
}

/** How far a destination label grows with the system font before it stops. */
private const val LABEL_SCALE_CAP = 1.5f

/** How far it may then shrink to fit a narrow item. */
private const val LABEL_MIN_FRACTION = 0.7f

/** The bar's and the rail's colours: ink for the chosen destination, no pill behind it. */
@Composable
private fun destinationColours(selected: Boolean): NavigationItemColors {
    val animate = rememberAnimationsEnabled()
    val ink by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = if (animate) MotionRole.fade() else snap(),
        label = "destinationColour",
    )
    return ShortNavigationBarItemDefaults.colors(
        selectedIconColor = ink,
        selectedTextColorTopIconPosition = ink,
        selectedTextColorStartIconPosition = ink,
        selectedIndicatorColor = Color.Transparent,
        unselectedIconColor = ink,
        unselectedTextColor = ink,
    )
}

/**
 * The destination bar on a phone: Material 3 Expressive's short bar, on the band, with the
 * app's rule as the selection mark.
 *
 * The footer rule: a hairline above it, no shadow. Nothing is selected while the entry
 * form is open: the form is not a destination.
 */
@Composable
internal fun LedgerBottomBar(
    tabs: List<BottomTab>,
    selected: BottomTab,
    adding: Boolean,
    onSelect: (BottomTab) -> Unit,
) {
    Column {
        LedgerHairline()
        ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
            tabs.forEach { tab ->
                val chosen = !adding && selected.id == tab.id
                ShortNavigationBarItem(
                    selected = chosen,
                    onClick = { onSelect(tab) },
                    icon = { DestinationMark(tab.iconVector(), chosen) },
                    label = {
                        DestinationLabel(
                            if (tab.builtin != null) {
                                stringResource(tab.builtin.labelRes)
                            } else {
                                tab.label
                            },
                        )
                    },
                    colors = destinationColours(chosen),
                    // No contentDescription: the label supplies one, and setting both made
                    // TalkBack say "Reports, Reports" on every destination.
                )
            }
        }
    }
}

/**
 * The navigation rail, for windows too wide for a bottom bar.
 */
@Composable
internal fun LedgerNavigationRail(
    tabs: List<BottomTab>,
    selected: BottomTab,
    adding: Boolean,
    onSelect: (BottomTab) -> Unit,
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        // Scrolls when the window is shorter than the rail, so no destination is ever out of reach.
        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        tabs.forEach { tab ->
            val chosen = !adding && selected.id == tab.id
            NavigationRailItem(
                selected = chosen,
                onClick = { onSelect(tab) },
                icon = { DestinationMark(tab.iconVector(), chosen) },
                label = {
                    DestinationLabel(
                        if (tab.builtin != null) {
                            stringResource(tab.builtin.labelRes)
                        } else {
                            tab.label
                        },
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onSurface,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = Color.Transparent,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
        }
    }
}

/**
 * Calls [release] on a tap that nothing beneath took: a tap on blank page, not on a
 * control. `detectTapGestures` waits for an unconsumed press, and a button, a field, a chip or
 * a clickable row consumes its own, so taps on those never reach here; a scroll is a drag, not a
 * tap, and does not either.
 */
internal fun Modifier.releaseFocusOnBlankTap(release: () -> Unit): Modifier =
    this.then(
        Modifier.pointerInput(Unit) {
            detectTapGestures(onTap = { release() })
        },
    )

/** The key a page's kept state is filed under: a destination, or a More section within it. */
internal fun pageKey(surface: Surface, section: MoreSection? = null): String =
    if (section == null) "page:${surface.name}" else "page:${surface.name}:${section.name}"

/**
 * [content] with its remembered-and-saved state -- scroll positions, list positions -- filed
 * under [key] in [pages], so it comes back when the page does. A null key keeps nothing.
 */
@Composable
internal fun KeptPage(
    pages: androidx.compose.runtime.saveable.SaveableStateHolder,
    key: String?,
    content: @Composable () -> Unit,
) {
    if (key == null) content() else pages.SaveableStateProvider(key, content)
}
