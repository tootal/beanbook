package io.github.pintofi.beanbook.app.ui

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.pintofi.beanbook.app.ui.theme.AccentPalette
import io.github.pintofi.beanbook.app.ui.theme.ProjectColour
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.MotionPhotosOff
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.ViewList
import io.github.pintofi.beanbook.app.ui.theme.ChangeMarks
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import io.github.pintofi.beanbook.app.ui.theme.AppLanguage
import io.github.pintofi.beanbook.app.ui.theme.LocaleHelper
import io.github.pintofi.beanbook.app.ui.theme.findActivity
import io.github.pintofi.beanbook.app.ui.theme.BeancountTheme
import io.github.pintofi.beanbook.app.ui.theme.DarkColours
import io.github.pintofi.beanbook.app.ui.theme.LightColours
import io.github.pintofi.beanbook.app.ui.theme.Measure
import io.github.pintofi.beanbook.app.ui.theme.ThemeChoice
import io.github.pintofi.beanbook.app.ui.theme.readableMeasureCentred

/**
 * How the app looks.
 *
 * Small on purpose. Every option here is one someone might genuinely need — dark mode for
 * reading at night, dynamic colour off when a wallpaper produces a palette that fights a
 * table of numbers — and none of it touches a ledger.
 *
 * The four themes are chosen from swatches -- a small page of each, paper, ink and rule -- so a
 * person sees what they are choosing rather than reading four words.
 */
@Composable
fun AppearanceScreen(
    choice: ThemeChoice,
    dynamicColour: Boolean,
    dynamicColourSupported: Boolean,
    onChoice: (ThemeChoice) -> Unit,
    onDynamicColour: (Boolean) -> Unit,
    hideWidgetAmounts: Boolean,
    onHideWidgetAmounts: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.verticalScroll(rememberScrollState())) {
    FolioPage(modifier = Modifier.readableMeasureCentred()) {
        LanguageSection()

        FolioHeading(stringResource(R.string.appearance_theme))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(Measure.snug),
        ) {
            ThemeChoice.entries.forEach { option ->
                ThemeSwatch(
                    option = option,
                    selected = choice == option,
                    onClick = { onChoice(option) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // One place for colour, for the open project: dynamic colour, or a palette when it is off.
        val projectName = LocalAppearanceControls.current?.projectTitle
        FolioHeading(
            if (projectName != null) {
                stringResource(R.string.appearance_colour_for, projectName)
            } else {
                stringResource(R.string.appearance_colour)
            },
        )
        FolioGroup {
            item {
                if (dynamicColourSupported) {
                    val dynamicLabel = stringResource(R.string.dynamic_colour)
                    val dynamicDetail = stringResource(R.string.appearance_dynamic_detail)
                    FolioSwitchRow(
                        title = dynamicLabel,
                        detail = dynamicDetail,
                        checked = dynamicColour,
                        onCheckedChange = onDynamicColour,
                        icon = Icons.Outlined.Palette,
                        describe = "$dynamicLabel. $dynamicDetail",
                    )
                } else {
                    FolioRow(
                        title = stringResource(R.string.dynamic_colour),
                        detail = stringResource(R.string.appearance_dynamic_unsupported),
                        icon = Icons.Outlined.Palette,
                    )
                }
            }
            if (!dynamicColour || !dynamicColourSupported) {
                item { PaletteChoices() }
            }
        }
        FolioNote(
            stringResource(R.string.appearance_ledger_colour),
        )

        ReadingSection()

        LayoutSection()

        FolioHeading(stringResource(R.string.appearance_widgets))
        FolioGroup {
            item {
                val hideTitle = stringResource(R.string.hide_amounts_in_widgets)
                FolioSwitchRow(
                    title = hideTitle,
                    detail = stringResource(R.string.widgets_hide_detail),
                    checked = hideWidgetAmounts,
                    onCheckedChange = onHideWidgetAmounts,
                    icon = Icons.Outlined.VisibilityOff,
                    describe = hideTitle,
                )
            }
        }

        PrivacySection()

        // A preview, because a colour choice you cannot see the effect of is a colour choice
        // people make once and never revisit.
        FolioHeading(stringResource(R.string.appearance_preview))
        FolioGroup {
            item {
                FolioBody {
                    // Both sides of one entry in ink: the minus sign says which way the money
                    // went. Colour is kept for a difference -- this month
                    // against the last -- which is the one place the app paints a figure.
                    AmountRow("Expenses:Food:Groceries", "262.00", Color.Unspecified)
                    AmountRow("Assets:Bank:Checking", "-262.00", Color.Unspecified)
                    LedgerHairline()
                    AmountRow(stringResource(R.string.preview_more_last_month), "+40.00", BeancountTheme.ledger.positive)
                    AmountRow(stringResource(R.string.preview_less_last_month), "-15.00", BeancountTheme.ledger.negative)
                }
            }
        }
        FolioNote(
            stringResource(R.string.appearance_figures_note),
        )
    }
    }
}

@Composable
private fun LayoutSection() {
    val controls = LocalAppearanceControls.current ?: return
    val addEntryInMenu by controls.settings.addEntryInMenu.collectAsStateWithLifecycle()
    val title = stringResource(R.string.add_entry_in_menu)
    val detail = stringResource(R.string.add_entry_in_menu_detail)
    FolioHeading(stringResource(R.string.appearance_layout))
    FolioGroup {
        item {
            FolioSwitchRow(
                title = title,
                detail = detail,
                checked = addEntryInMenu,
                onCheckedChange = {
                    controls.settings.setAddEntryInMenu(it)
                    controls.onChanged()
                },
                icon = Icons.Outlined.AddCircleOutline,
                describe = "$title. $detail",
            )
        }
    }
}

@Composable
private fun PrivacySection() {
    val controls = LocalAppearanceControls.current ?: return
    val allowScreenshots by controls.settings.allowScreenshots.collectAsStateWithLifecycle()
    val title = stringResource(R.string.allow_screenshots)
    val detail = stringResource(R.string.allow_screenshots_detail)
    FolioHeading(stringResource(R.string.appearance_privacy))
    FolioGroup {
        item {
            FolioSwitchRow(
                title = title,
                detail = detail,
                checked = allowScreenshots,
                onCheckedChange = {
                    controls.settings.setAllowScreenshots(it)
                    controls.onChanged()
                },
                icon = Icons.Outlined.VisibilityOff,
                describe = "$title. $detail",
            )
        }
    }
}

@Composable
private fun LanguageSection() {
    val controls = LocalAppearanceControls.current ?: return
    val selected by controls.settings.language.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val labels = mapOf(
        AppLanguage.SYSTEM to stringResource(R.string.language_system),
        AppLanguage.ZH_CN to stringResource(R.string.language_zh_cn),
        AppLanguage.EN to stringResource(R.string.language_en),
    )
    FolioHeading(stringResource(R.string.appearance_language))
    FolioGroup {
        item {
            FolioBody {
                ConnectedChoiceRow(
                    options = AppLanguage.entries,
                    selected = selected,
                    onSelect = { next ->
                        if (next != selected) {
                            controls.settings.setLanguage(next)
                            controls.onChanged()
                            LocaleHelper.syncPlatformLocales(context, next)
                            context.findActivity()?.recreate()
                        }
                    },
                    label = { labels[it] ?: it.name },
                )
            }
        }
    }
    FolioNote(stringResource(R.string.appearance_language_note))
}

/** What the accent pickers read and change, handed down once rather than through every screen. */
class AppearanceControls(
    val settings: io.github.pintofi.beanbook.app.ui.theme.ThemeSettings,
    val projectId: String?,
    val projectTitle: String?,
    val onChanged: () -> Unit,
)

val LocalAppearanceControls = androidx.compose.runtime.staticCompositionLocalOf<AppearanceControls?> { null }

/**
 * The palette choices for the open project, shown under the dynamic colour switch only while dynamic colour is off:
 * with it on the wallpaper sets the accent and a palette would have no effect.
 */
@Composable
private fun PaletteChoices() {
    val controls = LocalAppearanceControls.current ?: return
    val projectId = controls.projectId ?: return
    val colours by controls.settings.projectColours.collectAsStateWithLifecycle()
    val selected = (colours[projectId] ?: controls.settings.colourOf(projectId)) as? ProjectColour.Palette
    FolioBody {
        val targetName = controls.projectTitle ?: stringResource(R.string.appearance_this_ledger)
        Text(
            stringResource(R.string.appearance_accent_for, targetName),
            style = MaterialTheme.typography.titleSmall,
        )
        AccentChoices(selected = selected?.palette) {
            controls.settings.setProjectColour(projectId, ProjectColour.Palette(it))
            controls.onChanged()
        }
    }
}

/** Contrast, figure size, row density, motion, and how a change from the last period is marked. */
@Composable
private fun ReadingSection() {
    val controls = LocalAppearanceControls.current ?: return
    val comfort by controls.settings.comfort.collectAsStateWithLifecycle()
    fun change(next: io.github.pintofi.beanbook.app.ui.theme.Comfort) {
        controls.settings.setComfort(next)
        controls.onChanged()
    }
    FolioHeading(stringResource(R.string.appearance_reading))
    FolioGroup {
        item {
            val title = stringResource(R.string.higher_contrast)
            FolioSwitchRow(
                title = title,
                detail = stringResource(R.string.appearance_higher_contrast_detail),
                checked = comfort.highContrast,
                onCheckedChange = { change(comfort.copy(highContrast = it)) },
                icon = Icons.Outlined.Contrast,
                describe = title,
            )
        }
        item {
            val title = stringResource(R.string.larger_figures)
            FolioSwitchRow(
                title = title,
                detail = stringResource(R.string.appearance_larger_figures_detail),
                checked = comfort.largeFigures,
                onCheckedChange = { change(comfort.copy(largeFigures = it)) },
                icon = Icons.Outlined.FormatSize,
                describe = title,
            )
        }
        item {
            val title = stringResource(R.string.compact_rows)
            FolioSwitchRow(
                title = title,
                detail = stringResource(R.string.compact_rows_detail),
                checked = comfort.compactRows,
                onCheckedChange = { change(comfort.copy(compactRows = it)) },
                icon = Icons.Outlined.ViewList,
                describe = title,
            )
        }
        item {
            val title = stringResource(R.string.reduce_motion)
            FolioSwitchRow(
                title = title,
                detail = stringResource(R.string.appearance_reduce_motion_detail),
                checked = comfort.reduceMotion,
                onCheckedChange = { change(comfort.copy(reduceMotion = it)) },
                icon = Icons.Outlined.MotionPhotosOff,
                describe = title,
            )
        }
        item {
            FolioBody {
                Text(stringResource(R.string.marking_changes), style = MaterialTheme.typography.titleSmall)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Measure.snug),
                    modifier = Modifier.selectableGroup(),
                ) {
                    ChangeMarks.entries.forEach { marks ->
                        val markLabel = changeMarksLabel(marks)
                        val describe = stringResource(R.string.appearance_marking_changes_cd, markLabel)
                        androidx.compose.material3.FilterChip(
                            selected = comfort.changeMarks == marks,
                            onClick = { change(comfort.copy(changeMarks = marks)) },
                            label = { Text(markLabel) },
                            modifier = Modifier.semantics { contentDescription = describe },
                        )
                    }
                }
                Text(
                    changeMarksDetail(comfort.changeMarks),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A row of accent swatches. */
@Composable
private fun AccentChoices(selected: AccentPalette?, onSelect: (AccentPalette) -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Measure.snug),
        verticalArrangement = Arrangement.spacedBy(Measure.snug),
        modifier = Modifier.selectableGroup(),
    ) {
        AccentPalette.entries.forEach { palette ->
            val picked = selected == palette
            val label = accentPaletteLabel(palette)
            Column(
                modifier = Modifier
                    .selectable(selected = picked, onClick = { onSelect(palette) }, role = Role.RadioButton)
                    .semantics { contentDescription = label }
                    .heightIn(min = 48.dp)
                    .widthIn(min = 56.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Surface(
                    shape = androidx.compose.foundation.shape.CircleShape,
                    color = palette.swatch(dark),
                    border = BorderStroke(
                        if (picked) 3.dp else 1.dp,
                        if (picked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.size(32.dp),
                ) {
                    if (picked) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = if (dark) Color.Black else Color.White,
                            modifier = Modifier.padding(4.dp),
                        )
                    }
                }
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/**
 * One theme as a small page: its paper, a rule down the margin, two lines of ink and a figure.
 * Drawn from the app's own fixed palettes, so the swatch is the theme even while another is on.
 */
@Composable
private fun ThemeSwatch(
    option: ThemeChoice,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val light = LightColours
    val dark = DarkColours
    val shortLabel = themeChoiceShortLabel(option)
    Column(
        modifier = modifier
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
            .semantics { contentDescription = shortLabel }
            .heightIn(min = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Measure.tight),
    ) {
        Surface(
            shape = io.github.pintofi.beanbook.app.ui.theme.BeanbookShape.notice,
            border = BorderStroke(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(SWATCH_ASPECT),
        ) {
            Canvas(Modifier.fillMaxWidth()) {
                when (option) {
                    ThemeChoice.LIGHT -> page(light.background, light.onSurface, light.primary)
                    ThemeChoice.DARK -> page(dark.background, dark.onSurface, dark.primary)
                    ThemeChoice.BLACK -> page(Color.Black, dark.onSurface, dark.primary)
                    ThemeChoice.SYSTEM -> {
                        page(light.background, light.onSurface, light.primary)
                        val half = Path().apply {
                            moveTo(size.width, 0f)
                            lineTo(size.width, size.height)
                            lineTo(0f, size.height)
                            close()
                        }
                        clipPath(half) { page(dark.background, dark.onSurface, dark.primary) }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 4.dp).size(16.dp),
                )
            }
            Text(
                shortLabel,
                style = if (selected) {
                    MaterialTheme.typography.labelLargeEmphasized
                } else {
                    MaterialTheme.typography.labelLarge
                },
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A page in miniature: paper, the margin rule, two lines of words and a figure at the end. */
private fun DrawScope.page(paper: Color, ink: Color, rule: Color) {
    drawRect(paper)
    val margin = size.width * 0.18f
    drawRect(rule, Offset(margin, size.height * 0.14f), Size(size.width * 0.03f, size.height * 0.72f))
    val left = margin + size.width * 0.1f
    val bar = size.height * 0.07f
    listOf(0.24f to 0.5f, 0.46f to 0.32f, 0.68f to 0.42f).forEachIndexed { index, (top, width) ->
        drawRect(
            ink.copy(alpha = if (index == 0) 0.9f else 0.45f),
            Offset(left, size.height * top),
            Size(size.width * width, bar),
        )
    }
    drawRect(ink, Offset(size.width * 0.66f, size.height * 0.68f), Size(size.width * 0.22f, bar))
}

/** The swatch's shape: a little taller than wide, like a page. */
private const val SWATCH_ASPECT = 0.82f

@Composable
private fun AmountRow(account: String, amount: String, colour: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            breakableAccount(account),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        // The same composable the journal draws with, so this preview cannot drift from what
        // it claims to preview.
        MoneyText(amount, color = colour)
    }
}

@Composable
private fun changeMarksLabel(marks: ChangeMarks): String = when (marks) {
    ChangeMarks.OFF -> stringResource(R.string.change_marks_off)
    ChangeMarks.SUBTLE -> stringResource(R.string.change_marks_subtle)
    ChangeMarks.CLEAR -> stringResource(R.string.change_marks_clear)
}

@Composable
private fun changeMarksDetail(marks: ChangeMarks): String = when (marks) {
    ChangeMarks.OFF -> stringResource(R.string.change_marks_off_detail)
    ChangeMarks.SUBTLE -> stringResource(R.string.change_marks_subtle_detail)
    ChangeMarks.CLEAR -> stringResource(R.string.change_marks_clear_detail)
}

@Composable
private fun accentPaletteLabel(palette: AccentPalette): String = when (palette) {
    AccentPalette.TEAL -> stringResource(R.string.accent_teal)
    AccentPalette.INDIGO -> stringResource(R.string.accent_indigo)
    AccentPalette.PLUM -> stringResource(R.string.accent_plum)
    AccentPalette.OCHRE -> stringResource(R.string.accent_ochre)
    AccentPalette.SLATE -> stringResource(R.string.accent_slate)
}

@Composable
private fun themeChoiceShortLabel(option: ThemeChoice): String = when (option) {
    ThemeChoice.SYSTEM -> stringResource(R.string.theme_system_short)
    ThemeChoice.LIGHT -> stringResource(R.string.theme_light)
    ThemeChoice.DARK -> stringResource(R.string.theme_dark)
    ThemeChoice.BLACK -> stringResource(R.string.theme_black)
}
