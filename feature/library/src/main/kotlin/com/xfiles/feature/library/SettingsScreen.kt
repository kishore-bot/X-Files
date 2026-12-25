@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.xfiles.feature.library

import com.xfiles.design.rememberHaptics
import com.xfiles.design.pressScale
import com.xfiles.design.glassSelected
import com.xfiles.design.filyOrb
import com.xfiles.design.LightPalette
import com.xfiles.design.EzShapes
import com.xfiles.design.EzPalette
import com.xfiles.design.DarkPalette
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.Canvas
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xfiles.crash.CloudCrashReporting
import com.xfiles.design.EzColors
import com.xfiles.design.EzIcons
import com.xfiles.design.EzOptionMenu
import com.xfiles.design.EzSectionHeader
import com.xfiles.design.EzSwitch
import com.xfiles.design.EzTopBar
import com.xfiles.design.glassCard
import com.xfiles.fily.AssistantModel
import com.xfiles.settings.ThemePreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class SettingsSection(val label: String) {
    Appearance("Appearance"), Lock("App lock"), Fily("Fily"), Search("Library search"), Diagnostics("Diagnostics"),
}

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onAbout: () -> Unit,
    onReminders: () -> Unit,
    theme: ThemePreference,
    haptics: Boolean,
    reduceMotion: Boolean,
    reduceTransparency: Boolean,
    onReduceMotion: (Boolean) -> Unit,
    onReduceTransparency: (Boolean) -> Unit,
    appLock: Boolean,
    onAppLock: (Boolean) -> Unit,
    onTheme: (ThemePreference) -> Unit,
    onHaptics: (Boolean) -> Unit,
    cloudCrash: CloudCrashReporting,
    fily: FilyAbout,
    onClearSearchIndex: suspend () -> Unit,
) {
    var section by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    val back = { if (section == null) onBack() else section = null }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize()) {
        EzTopBar(section?.label ?: "Settings", back, backLabel = if (section == null) "Back to library" else "Back to settings")
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (section) {
                    null -> item("settings") {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SettingsSection.entries.forEach { destination ->
                                val icon = when (destination) {
                                    SettingsSection.Appearance -> EzIcons.Theme
                                    SettingsSection.Lock -> EzIcons.Lock
                                    SettingsSection.Fily -> EzIcons.Mic
                                    SettingsSection.Search -> EzIcons.Search
                                    SettingsSection.Diagnostics -> EzIcons.Diagnostics
                                }
                                Box(Modifier.glassCard()) {
                                    SettingsLink(icon, destination.label) { section = destination }
                                }
                            }
                            Box(Modifier.glassCard()) { SettingsLink(EzIcons.History, "Reminders and notes", onClick = onReminders) }
                            Box(Modifier.glassCard()) { SettingsLink(EzIcons.Info, "About Xfiles", onClick = onAbout) }
                        }
                    }
                    SettingsSection.Lock -> item("lock") {
                        Box(Modifier.fillMaxWidth().padding(bottom = 16.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(120.dp).glassCard(CircleShape, 0.6f), contentAlignment = Alignment.Center) {
                                Icon(EzIcons.Lock, null, Modifier.size(60.dp), tint = EzColors.Accent)
                            }
                        }
                        SettingsCard {
                            SettingsSwitch("App lock", "Use biometrics or your screen lock. Hides widget recents and disables external assistant access.", appLock, onAppLock)
                        }
                    }
                    SettingsSection.Appearance -> item("appearance") {
                        SettingsCard {
                            EzSectionHeader("Theme")
                            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                listOf(ThemePreference.Light, ThemePreference.Dark, ThemePreference.System).forEach { option ->
                                    ThemeTile(option, selected = option == theme, { onTheme(option) }, Modifier.weight(1f))
                                }
                            }
                            SettingsSwitch("Reduce transparency", "Use solid cards and controls.", reduceTransparency, onReduceTransparency)
                            SettingsSwitch("Reduce motion", "Limit transitions and spring effects.", reduceMotion, onReduceMotion)
                            SettingsSwitch("Haptics", "Vibrate when you choose or finish an action.", haptics, onHaptics)
                        }
                    }
                    SettingsSection.Fily -> {
                        item("orb") {
                            Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                                Box(Modifier.size(128.dp).filyOrb())
                            }
                        }
                        item("access") { FilyAccessSettings(fily) }
                        item("model") {
                            SettingsCard {
                                EzSectionHeader("On-device model")
                                FilyModelRow(
                                    install = fily.model,
                                    bytes = AssistantModel.Fily.bytes,
                                    onDownload = fily.onDownload,
                                    onImport = fily.onImport,
                                    onCancel = fily.onCancelDownload,
                                    onRemove = fily.onRemoveModel,
                                )
                            }
                        }
                    }
                    SettingsSection.Search -> item("search") { SearchSettings(onClearSearchIndex) }
                    SettingsSection.Diagnostics -> item("diagnostics") {
                        if (cloudCrash.available) CloudCrashReportingCard(cloudCrash)
                        else SettingsCard {
                            Text("Cloud crash diagnostics are unavailable in this build.", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

/** A small picture of the app in one theme; System shows half of each. */
@Composable
private fun ThemeTile(option: ThemePreference, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val haptics = rememberHaptics()
    Column(
        modifier
            .pressScale(interaction)
            .then(if (selected) Modifier.glassSelected() else Modifier.glassCard(strength = 0.35f))
            .selectable(selected, interaction, indication = null, role = Role.RadioButton) {
                haptics.segment()
                onClick()
            }
            .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(Modifier.size(width = 58.dp, height = 96.dp).clip(EzShapes.Small)) {
            fun screen(palette: EzPalette) {
                drawRect(Brush.verticalGradient(palette.waveBase))
                val card = palette.accent.copy(alpha = 0.35f)
                val inset = size.width * 0.14f
                val corner = CornerRadius(4.dp.toPx())
                drawRoundRect(palette.accent, Offset(inset, size.height * 0.14f), Size(size.width * 0.4f, size.height * 0.08f), corner)
                for (row in 0..2) {
                    drawRoundRect(
                        card, Offset(inset, size.height * (0.32f + row * 0.2f)),
                        Size(size.width - inset * 2, size.height * 0.15f), corner,
                    )
                }
            }
            when (option) {
                ThemePreference.Light -> screen(LightPalette)
                ThemePreference.Dark -> screen(DarkPalette)
                ThemePreference.System -> {
                    screen(LightPalette)
                    val half = Path().apply {
                        moveTo(size.width, 0f)
                        lineTo(size.width, size.height)
                        lineTo(0f, size.height)
                        close()
                    }
                    clipPath(half) { screen(DarkPalette) }
                }
            }
        }
        Text(option.label, style = MaterialTheme.typography.labelLarge, color = if (selected) EzColors.Accent else EzColors.Text)
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().glassCard().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun FilyAccessSettings(fily: FilyAbout) {
    SettingsCard {
        SettingsSwitch(
            "Fily and Android assistants",
            "Allow assistants to find, open, share, or print files when you ask.",
            fily.enabled,
            fily.onEnabled,
        )
        if (fily.enabled) {
            SettingsSwitch(
                "Access to file contents",
                "Allow assistants to read documents when answering questions.",
                fily.contentAccess,
                fily.onContentAccess,
            )
            fily.thinking?.let { thinking ->
                SettingsSwitch(
                    "Think before answering",
                    "Better answers to comparisons, sums and why questions about a file. Takes a few seconds longer.",
                    thinking,
                    fily.onThinking,
                )
            }
            fily.languages?.let { languages ->
                LaunchedEffect(languages.support.all.isEmpty()) {
                    if (languages.support.all.isEmpty()) languages.onRefresh()
                }
                Text("Speech language", style = MaterialTheme.typography.labelLarge)
                EzOptionMenu(
                    options = languages.support.all,
                    selected = languages.support.all.firstOrNull { it.tag == languages.selected },
                    optionLabel = { languages.label(it.tag) + if (it.installed) "" else " (download)" },
                    onSelect = { languages.onSelect(it.tag) },
                    placeholder = "Phone language",
                )
            }
        }
    }
}

@Composable
private fun SearchSettings(onClear: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var clearing by remember { mutableStateOf(false) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    SettingsCard {
        EzSectionHeader("Search index")
        Text("File contents are indexed on this device. Clearing the index keeps your files and removes the stored search data.")
        TextButton(enabled = !clearing, onClick = {
            clearing = true
            status = null
            scope.launch {
                try {
                    onClear()
                    status = "Search index cleared."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Could not clear the index. Try again."
                } catch (_: LinkageError) {
                    status = "The search engine is unavailable in this build."
                } finally {
                    clearing = false
                }
            }
        }) { Text(if (clearing) "Clearing…" else "Clear search index") }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = EzColors.TextSecondary) }
    }
}

@Composable
private fun SettingsSwitch(title: String, detail: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, color = EzColors.Text, style = MaterialTheme.typography.bodyLarge)
            Text(detail, color = EzColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        EzSwitch(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.semantics { contentDescription = title })
    }
}
