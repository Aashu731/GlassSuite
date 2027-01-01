package com.glasssuite.xposed.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import com.glasssuite.xposed.GlassSuiteApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.glasssuite.xposed.BuildConfig
import com.glasssuite.xposed.core.settings.TargetApps
import io.github.libxposed.service.XposedService

/**
 * Multi-app Material 3 status card displaying `libxposed` API 102 framework status
 * alongside detected versions of Instagram, WhatsApp, and WhatsApp Business.
 */
@Composable
internal fun StatusCard(service: XposedService?, generation: Int = 0) {
    val context = LocalContext.current
    val targets = remember { TargetApps.detectAll(context) }
    val activeScope = remember(service, generation) { GlassSuiteApp.activeScopeSet(service) }

    val serviceSummary = remember(service) {
        if (service == null) {
            null
        } else {
            runCatching {
                "${service.frameworkName} ${service.frameworkVersion} · API ${service.apiVersion}"
            }.getOrDefault("libxposed Service Connected")
        }
    }

    Column(
        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Top banner: libxposed service connection status
        val active = serviceSummary != null
        val bannerContainer = if (active) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        }
        val bannerContent = if (active) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        }

        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp),
            color = bannerContainer,
            contentColor = bannerContent,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(Modifier.fillMaxWidth()) {
                if (active) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                        modifier = Modifier
                            .size(104.dp)
                            .align(Alignment.BottomEnd)
                            .offset(x = 20.dp, y = 24.dp),
                    )
                }
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (active) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(30.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (active) "Module Active" else "Module Not Activated",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (active) {
                                "$serviceSummary\nGlassSuite v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
                            } else {
                                "Enable GlassSuite in LSPosed / Vector and select Instagram, WhatsApp, W4B, and/or X in scope."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }

        // Connected rows for Instagram, WhatsApp, WhatsApp Business, and X
        targets.forEachIndexed { idx, app ->
            val isLast = idx == targets.lastIndex
            val inScope = !active || app.packageName in activeScope
            val needsScopeApproval = active && app.installed && !inScope
            val shape = RoundedCornerShape(
                topStart = 6.dp,
                topEnd = 6.dp,
                bottomStart = if (isLast) 24.dp else 6.dp,
                bottomEnd = if (isLast) 24.dp else 6.dp,
            )
            Surface(
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .clickable(enabled = app.installed) {
                        if (needsScopeApproval) {
                            GlassSuiteApp.ensureInScope(context, listOf(app.packageName), restartOnApprove = true)
                        } else {
                            TargetApps.launchApp(context, app.packageName)
                        }
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (needsScopeApproval) {
                                "${app.packageName} · Not checked in LSPosed scope"
                            } else {
                                app.packageName
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (needsScopeApproval) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = when {
                            needsScopeApproval -> MaterialTheme.colorScheme.errorContainer
                            app.installed -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = when {
                                    needsScopeApproval -> "Enable Scope"
                                    app.installed -> "v${app.versionName}"
                                    else -> "Not installed"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = when {
                                    needsScopeApproval -> MaterialTheme.colorScheme.onErrorContainer
                                    app.installed -> MaterialTheme.colorScheme.onSecondaryContainer
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            if (app.installed) {
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    imageVector = if (needsScopeApproval) {
                                        Icons.Rounded.AddCircleOutline
                                    } else {
                                        Icons.AutoMirrored.Rounded.OpenInNew
                                    },
                                    contentDescription = "Open ${app.label}",
                                    modifier = Modifier.size(14.dp),
                                    tint = if (needsScopeApproval) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
