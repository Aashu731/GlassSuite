package com.glasssuite.xposed.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.glasssuite.xposed.GlassSuiteApp
import com.glasssuite.xposed.SettingsStore
import com.glasssuite.xposed.core.PackageRouter
import com.glasssuite.xposed.core.settings.Settings
import com.glasssuite.xposed.core.settings.TargetApps

/**
 * Prominent Material 3 section hosting the four independent feature switches
 * (`toggle_liquid_insta`, `toggle_liquid_wa`, `toggle_wa_sys_emoji`, `toggle_liquid_x`)
 * and one-tap restart buttons for Instagram, WhatsApp / W4B, and X.
 */
@Composable
internal fun FeatureTogglesCard(store: SettingsStore, generation: Int) {
    val context = LocalContext.current

    var liquidInsta by remember(generation) {
        mutableStateOf(store.getBoolean(Settings.KEY_LIQUID_INSTA, true))
    }
    var liquidWa by remember(generation) {
        mutableStateOf(store.getBoolean(Settings.KEY_LIQUID_WA, true))
    }
    var waSysEmoji by remember(generation) {
        mutableStateOf(store.getBoolean(Settings.KEY_WA_SYS_EMOJI, true))
    }
    var liquidX by remember(generation) {
        mutableStateOf(store.getBoolean(Settings.KEY_LIQUID_X, true))
    }

    val totalRows = 5

    Column(
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "Feature Toggles",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        )

        // 1. Liquid Glass — Instagram (+ Restart Instagram)
        MorphingSurfaceRow(index = 0, count = totalRows) {
            Column {
                M3SwitchRow(
                    title = "Liquid Glass — Instagram",
                    summary = "Floating AGSL glass tab bar, RenderThread spring pill, full-screen Reels & tablet side rail.",
                    checked = liquidInsta,
                    icon = Icons.Rounded.AutoAwesome,
                    onChange = {
                        liquidInsta = it
                        store.putBoolean(Settings.KEY_LIQUID_INSTA, it)
                        if (it) GlassSuiteApp.ensureInScope(context, listOf(PackageRouter.PKG_INSTAGRAM), restartOnApprove = false)
                    },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 74.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = {
                        GlassSuiteApp.ensureInScope(context, listOf(PackageRouter.PKG_INSTAGRAM), restartOnApprove = false) {
                            TargetApps.restartInstagram(context)
                        }
                    }) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Restart Instagram")
                    }
                }
            }
        }

        // 2. Liquid Glass — WhatsApp
        MorphingSurfaceRow(index = 1, count = totalRows) {
            M3SwitchRow(
                title = "Liquid Glass — WhatsApp",
                summary = "Floating icon-only glass dock, concentric spring pill & lifted Meta AI / New Chat FABs (WhatsApp & W4B).",
                checked = liquidWa,
                icon = Icons.Rounded.BlurOn,
                onChange = {
                    liquidWa = it
                    store.putBoolean(Settings.KEY_LIQUID_WA, it)
                },
            )
        }

        // 3. Native System Emojis — WhatsApp
        MorphingSurfaceRow(index = 2, count = totalRows) {
            M3SwitchRow(
                title = "Native System Emojis — WhatsApp",
                summary = "Renders Android's system emoji font in chats & inputs while keeping animated emojis & picker intact.",
                checked = waSysEmoji,
                icon = Icons.Rounded.EmojiEmotions,
                onChange = {
                    waSysEmoji = it
                    store.putBoolean(Settings.KEY_WA_SYS_EMOJI, it)
                },
            )
        }

        // Shared Restart WhatsApp action row covering WhatsApp & WhatsApp Business
        MorphingSurfaceRow(index = 3, count = totalRows) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Apply changes to WhatsApp & W4B",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                FilledTonalButton(onClick = {
                    GlassSuiteApp.ensureInScope(
                        context,
                        listOf(PackageRouter.PKG_WHATSAPP, PackageRouter.PKG_WHATSAPP_BUSINESS),
                        restartOnApprove = false,
                    ) {
                        TargetApps.restartWhatsApp(context)
                    }
                }) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Restart WhatsApp")
                }
            }
        }

        // 4. Liquid Glass — X (+ Restart X)
        MorphingSurfaceRow(index = 4, count = totalRows) {
            Column {
                M3SwitchRow(
                    title = "Liquid Glass — X",
                    summary = "Floating AGSL glass dock, RenderThread spring pill, Light/Dim/Lights Out support & lifted Compose FAB.",
                    checked = liquidX,
                    icon = Icons.Rounded.Tag,
                    onChange = {
                        liquidX = it
                        store.putBoolean(Settings.KEY_LIQUID_X, it)
                        if (it) GlassSuiteApp.ensureInScope(context, listOf(PackageRouter.PKG_X), restartOnApprove = true)
                    },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 74.dp, end = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = {
                        GlassSuiteApp.ensureInScope(context, listOf(PackageRouter.PKG_X), restartOnApprove = false) {
                            TargetApps.restartX(context)
                        }
                    }) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Restart X")
                    }
                }
            }
        }
    }
}
