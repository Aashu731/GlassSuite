package com.glasssuite.xposed.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.glasssuite.xposed.BuildConfig
import com.glasssuite.xposed.core.update.GitHubUpdater

@Composable
internal fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    GlassSuiteScaffold(
        title = "About GlassSuite",
        subtitle = "Architecture, privacy guarantees & open-source credits",
        onBack = onBack,
    ) {
        item(key = "hero") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GlassSuiteLogo(
                    modifier = Modifier.size(104.dp).clip(RoundedCornerShape(28.dp)),
                )
                Spacer(Modifier.height(14.dp))
                Text("GlassSuite", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · com.glasssuite.xposed",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Made By @Aashu731",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        m3Group("Official GitHub", key = "official_github") {
            row {
                M3ArrowRow(
                    title = "Aashu731 / GlassSuite",
                    summary = "Official source code, issue tracker & README on GitHub",
                    icon = Icons.Rounded.Code,
                ) {
                    openExternalUrl(context, GitHubUpdater.REPO_URL)
                }
            }
            row {
                M3ArrowRow(
                    title = "GitHub Releases & Changelog",
                    summary = "Download latest signed APKs and view version history",
                    icon = Icons.Rounded.SystemUpdate,
                ) {
                    openExternalUrl(context, GitHubUpdater.RELEASES_URL)
                }
            }
        }

        m3Group("Safety by Design", key = "safety") {
            row {
                Text(
                    text = "GlassSuite hooks only standard Android OS framework classes (Activity, View, ViewGroup, " +
                        "SurfaceView, SpannableStringBuilder, TextView) over libxposed API 102. Hooked apps make zero " +
                        "network calls; internet access is used solely by this companion app to check " +
                        "github.com/Aashu731/GlassSuite for release updates, and every hook callback is isolated inside runCatching.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        m3Group("Upstream Credits & Licenses", key = "credits") {
            row {
                M3ArrowRow(
                    title = "InstaGlass by David Macias",
                    summary = "Primary base architecture, RenderThread spring engine & live preview (MIT License)",
                    icon = Icons.Rounded.AutoAwesome,
                ) {
                    openExternalUrl(context, "https://github.com/maciasdav/InstaGlass")
                }
            }
            row {
                M3ArrowRow(
                    title = "Kyant0 / backdrop",
                    summary = "AGSL rounded-rect SDF lens refraction, dispersion & specular rim shaders (Apache-2.0)",
                    icon = Icons.Rounded.BlurOn,
                ) {
                    openExternalUrl(context, "https://github.com/Kyant0/backdrop")
                }
            }
            row {
                M3ArrowRow(
                    title = "WhatsApp Glass Adaptation Spec",
                    summary = "Verified WDSBottomBar layout, adaptive tab widths & FAB lift notes by Sandip Mods (MIT)",
                    icon = Icons.Rounded.Code,
                ) {
                    openExternalUrl(context, "https://github.com/Xposed-Modules-Repo/io.github.sandip_mods.whatsappglass")
                }
            }
            row {
                M3ArrowRow(
                    title = "libxposed API & Service 102",
                    summary = "Modern type-safe Xposed module & RemotePreferences framework (Apache-2.0)",
                    icon = Icons.Rounded.Shield,
                ) {
                    openExternalUrl(context, "https://github.com/libxposed")
                }
            }
        }
    }
}

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
