package com.glasssuite.xposed.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SwipeVertical
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Toll
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.glasssuite.xposed.BuildConfig
import com.glasssuite.xposed.GlassSuiteApp
import com.glasssuite.xposed.SettingsStore
import com.glasssuite.xposed.core.settings.AppProfile
import com.glasssuite.xposed.core.settings.Settings
import com.glasssuite.xposed.core.update.GitHubUpdater
import io.github.libxposed.service.XposedService
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = SettingsStore(this)
        store.applyToEngine(AppProfile.INSTAGRAM)

        setContent {
            var appearance by remember { mutableStateOf(Appearance.load(store.uiPrefs)) }
            var xposedService by remember { mutableStateOf<XposedService?>(GlassSuiteApp.xposedService) }
            val nav = remember { NavState() }

            DisposableEffect(Unit) {
                val listener = GlassSuiteApp.ServiceListener { svc ->
                    runOnUiThread {
                        xposedService = svc
                        store.applyToEngine(nav.activeProfile)
                        nav.generation++
                    }
                }
                GlassSuiteApp.addServiceListener(listener)
                onDispose { GlassSuiteApp.removeServiceListener(listener) }
            }

            GlassSuiteTheme(appearance) {
                SyncSystemBars()
                GlassSuiteRoot(
                    store = store,
                    service = xposedService,
                    appearance = appearance,
                    nav = nav,
                    onAppearance = {
                        appearance = it
                        it.save(store.uiPrefs)
                    },
                )
            }
        }
    }
}

@Composable
private fun SyncSystemBars() {
    val view = LocalView.current
    val dark = LocalDarkTheme.current
    SideEffect {
        val window = (view.context as? ComponentActivity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

private sealed interface Screen {
    data object Home : Screen
    data object AppearanceSettings : Screen
    data object About : Screen
    data class StudioSection(val section: Settings.Section) : Screen
}

private class NavState {
    var screen by mutableStateOf<Screen>(Screen.Home)
    var generation by mutableIntStateOf(0)
    var lightPreview by mutableStateOf(false)
    var previewApp by mutableStateOf(PreviewAppMode.INSTAGRAM)

    val activeProfile: AppProfile
        get() = when (previewApp) {
            PreviewAppMode.INSTAGRAM -> AppProfile.INSTAGRAM
            PreviewAppMode.WHATSAPP -> AppProfile.WHATSAPP
            PreviewAppMode.X -> AppProfile.X
        }
}

private val Settings.Section.icon: ImageVector
    get() = when (this) {
        Settings.Section.CAPSULE -> Icons.Rounded.BlurOn
        Settings.Section.PILL -> Icons.Rounded.Toll
        Settings.Section.TOUCH -> Icons.Rounded.TouchApp
        Settings.Section.SCROLL -> Icons.Rounded.SwipeVertical
        Settings.Section.FEATURES -> Icons.Rounded.Tune
        Settings.Section.TABLET -> Icons.Rounded.TabletAndroid
    }

@Composable
private fun GlassSuiteRoot(
    store: SettingsStore,
    service: XposedService?,
    appearance: Appearance,
    nav: NavState,
    onAppearance: (Appearance) -> Unit,
) {
    var screen by nav::screen
    if (screen != Screen.Home) {
        BackHandler { screen = Screen.Home }
    }

    val slideSpec = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val fadeSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    val onSwitchPreviewMode: (PreviewAppMode) -> Unit = { nextMode ->
        if (nav.previewApp != nextMode) {
            nav.previewApp = nextMode
            store.applyToEngine(nav.activeProfile)
            nav.generation++
        }
    }

    AnimatedContent(
        targetState = screen,
        transitionSpec = {
            val dir = if (targetState != Screen.Home) 1 else -1
            (slideInHorizontally(slideSpec) { w -> dir * w / 4 } + fadeIn(fadeSpec)) togetherWith
                (slideOutHorizontally(slideSpec) { w -> -dir * w / 4 } + fadeOut(fadeSpec))
        },
        label = "navTransition",
    ) { target ->
        when (val s = target) {
            Screen.Home -> HomeScreen(
                store = store,
                service = service,
                nav = nav,
                onSwitchPreviewMode = onSwitchPreviewMode,
                onNavigate = { screen = it },
            )
            Screen.AppearanceSettings -> AppearanceScreen(
                appearance = appearance,
                onChange = onAppearance,
                onBack = { screen = Screen.Home },
            )
            Screen.About -> AboutScreen(onBack = { screen = Screen.Home })
            is Screen.StudioSection -> StudioSectionScreen(
                store = store,
                section = s.section,
                nav = nav,
                onSwitchPreviewMode = onSwitchPreviewMode,
                onBack = { screen = Screen.Home },
            )
        }
    }
}

@Composable
private fun HomeScreen(
    store: SettingsStore,
    service: XposedService?,
    nav: NavState,
    onSwitchPreviewMode: (PreviewAppMode) -> Unit,
    onNavigate: (Screen) -> Unit,
) {
    val context = LocalContext.current
    var confirmReset by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf(GitHubUpdater.readCachedUpdate(store.uiPrefs)) }
    var checkingUpdate by remember { mutableStateOf(false) }
    val profile = nav.activeProfile

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }

    LaunchedEffect(Unit) {
        val askedKey = "asked_post_notifications"
        if (!store.uiPrefs.getBoolean(askedKey, false) &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            store.uiPrefs.edit().putBoolean(askedKey, true).apply()
            runCatching { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        GitHubUpdater.checkForUpdates(context, store.uiPrefs, force = false) { update, _, _ ->
            if (update != null) availableUpdate = update
        }
    }

    val quickKeys = remember {
        setOf("capsule_height", "capsule_blur", "capsule_lens_amount", "capsule_tint")
    }
    val quickSliders = remember {
        Settings.all.filterIsInstance<Settings.Number>().filter { it.key in quickKeys }
    }

    GlassSuiteScaffold(
        title = "GlassSuite",
        subtitle = "Liquid Glass & Native System Emojis",
        showBrandHeader = true,
    ) {
        availableUpdate?.let { rel ->
            item(key = "github_update_banner_${rel.tagName}") {
                GitHubUpdateBanner(
                    release = rel,
                    onOpenUrl = { url ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    },
                )
            }
        }

        item(key = "status_card") {
            StatusCard(service, nav.generation)
        }

        item(key = "feature_toggles") {
            FeatureTogglesCard(store, nav.generation)
        }

        item(key = "glass_studio_preview") {
            Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Glass Studio · ${profile.displayName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        LiveGlassPreviewBox(
                            mode = nav.previewApp,
                            light = nav.lightPreview,
                            demoCompact = false,
                            onModeChange = onSwitchPreviewMode,
                            onLightChange = { nav.lightPreview = it },
                        )
                    }
                }
            }
        }

        m3Group(null, key = "quick_sliders_${profile.name}_${nav.generation}") {
            quickSliders.forEach { setting ->
                row { NumberSettingRow(store, profile, setting) }
            }
            Settings.Section.entries.forEach { section ->
                row {
                    M3ArrowRow(
                        title = section.title,
                        summary = "${profile.displayName} · ${section.subtitle}",
                        icon = section.icon,
                    ) {
                        onNavigate(Screen.StudioSection(section))
                    }
                }
            }
        }

        m3Group("Companion App", key = "app_section") {
            row {
                M3ArrowRow(
                    title = if (checkingUpdate) "Checking GitHub for updates…" else "Check for updates",
                    summary = availableUpdate?.let { "New release ${it.tagName} available on GitHub!" }
                        ?: "Installed v${BuildConfig.VERSION_NAME} · Connected to ${GitHubUpdater.OWNER}/${GitHubUpdater.REPO}",
                    icon = Icons.Rounded.SystemUpdate,
                ) {
                    if (!checkingUpdate) {
                        checkingUpdate = true
                        GitHubUpdater.checkForUpdates(context, store.uiPrefs, force = true) { update, upToDate, err ->
                            checkingUpdate = false
                            availableUpdate = update
                            val msg = when {
                                update != null -> "New update ${update.tagName} available!"
                                upToDate -> "You're on the latest version (v${BuildConfig.VERSION_NAME})"
                                else -> "Couldn't check GitHub: ${err ?: "check connection"}"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            row {
                M3ArrowRow(
                    title = "GitHub Repository",
                    summary = "github.com/${GitHubUpdater.OWNER}/${GitHubUpdater.REPO} · Star, issues & releases",
                    icon = Icons.Rounded.Code,
                ) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GitHubUpdater.REPO_URL)))
                    }
                }
            }
            row {
                M3ArrowRow(
                    title = "Appearance & Material You",
                    summary = "Dynamic wallpaper colors, AMOLED black and palette accents",
                    icon = Icons.Rounded.Palette,
                ) {
                    onNavigate(Screen.AppearanceSettings)
                }
            }
            row {
                M3ArrowRow(
                    title = "Reset ${profile.displayName} glass defaults",
                    summary = "Restore factory blur, tint, lens, pill and scroll values for ${profile.displayName}",
                    icon = Icons.Rounded.RestartAlt,
                ) {
                    confirmReset = true
                }
            }
            row {
                M3ArrowRow(
                    title = "About & Credits",
                    summary = "InstaGlass, Kyant0/backdrop, libxposed API 102 and licenses",
                    icon = Icons.Rounded.Info,
                ) {
                    onNavigate(Screen.About)
                }
            }
        }

        item(key = "made_by_footer") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Text(
                        text = "Made By @Aashu731",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    M3ConfirmDialog(
        show = confirmReset,
        title = "Reset ${profile.displayName} parameters?",
        message = "All capsule, lens, selection pill, touch and scroll values for ${profile.displayName} will return to factory defaults.",
        confirmText = "Reset",
        dismissText = "Cancel",
        destructive = true,
        icon = { Icon(Icons.Rounded.RestartAlt, contentDescription = null) },
        onConfirm = {
            confirmReset = false
            store.resetGlassSettings(profile)
            nav.generation++
            Toast.makeText(context, "${profile.displayName} defaults restored", Toast.LENGTH_SHORT).show()
        },
        onDismiss = { confirmReset = false },
    )
}

@Composable
private fun GitHubUpdateBanner(
    release: GitHubUpdater.ReleaseInfo,
    onOpenUrl: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 14.dp),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Update Available · ${release.tagName}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = release.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.8f),
                    )
                }
            }
            if (release.notes.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = release.notes,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onOpenUrl(release.apkDownloadUrl) }) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download APK")
                }
                FilledTonalButton(onClick = { onOpenUrl(release.releasePageUrl) }) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("GitHub")
                }
            }
        }
    }
}

@Composable
private fun StudioSectionScreen(
    store: SettingsStore,
    section: Settings.Section,
    nav: NavState,
    onSwitchPreviewMode: (PreviewAppMode) -> Unit,
    onBack: () -> Unit,
) {
    val profile = nav.activeProfile
    val items = remember(section, profile) {
        Settings.all.filter { s ->
            s.section == section &&
                !(profile != AppProfile.INSTAGRAM && s.key.startsWith("reels_"))
        }
    }
    val showPreview = section != Settings.Section.TABLET

    GlassSuiteScaffold(
        title = "${section.title} · ${profile.displayName}",
        subtitle = section.subtitle,
        onBack = onBack,
        pinnedHeader = if (showPreview) {
            {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
                    LiveGlassPreviewBox(
                        mode = nav.previewApp,
                        light = nav.lightPreview,
                        demoCompact = section == Settings.Section.SCROLL,
                        onModeChange = onSwitchPreviewMode,
                        onLightChange = { nav.lightPreview = it },
                    )
                }
            }
        } else {
            null
        },
    ) {
        m3Group(null, key = "${section.name}_${profile.name}_${nav.generation}") {
            items.forEach { setting ->
                row {
                    when (setting) {
                        is Settings.Bool -> BoolSettingRow(store, profile, setting)
                        is Settings.Number -> NumberSettingRow(store, profile, setting)
                    }
                }
            }
        }
    }
}

/**
 * Polished Material 3 Expressive preview box with a clean, non-wrapping pill switcher
 * for `Instagram` vs `WhatsApp` and a compact `Dark` / `Light` theme pill button.
 */
@Composable
private fun LiveGlassPreviewBox(
    mode: PreviewAppMode,
    light: Boolean,
    demoCompact: Boolean,
    onModeChange: (PreviewAppMode) -> Unit,
    onLightChange: (Boolean) -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // Top control bar: sleek Material 3 pill tab switcher + Dark/Light icon chip (never wraps text!)
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.weight(1f).height(44.dp),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PreviewAppMode.entries.forEach { item ->
                        val selected = item == mode
                        val pillBg by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            label = "appTabBg",
                        )
                        val pillFg by animateColorAsState(
                            targetValue = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            label = "appTabFg",
                        )
                        val tabIcon = when (item) {
                            PreviewAppMode.INSTAGRAM -> Icons.Rounded.PhotoCamera
                            PreviewAppMode.WHATSAPP -> Icons.Rounded.ChatBubbleOutline
                            PreviewAppMode.X -> Icons.Rounded.Tag
                        }
                        Box(
                            modifier = Modifier
                                .weight(if (item == PreviewAppMode.X) 0.62f else 1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(pillBg)
                                .clickable { onModeChange(item) }
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = tabIcon,
                                    contentDescription = null,
                                    tint = pillFg,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = item.label,
                                    color = pillFg,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // Compact Dark / Light preview theme toggle button
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier
                    .height(44.dp)
                    .clip(CircleShape)
                    .clickable { onLightChange(!light) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (light) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                        contentDescription = "Toggle preview theme",
                        modifier = Modifier.size(17.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (light) "Light" else "Dark",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        Box(
            modifier = Modifier.fillMaxWidth().height(210.dp),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { ctx ->
                    PreviewBarView(ctx).apply {
                        this.mode = mode
                        this.light = light
                        this.demoCompact = demoCompact
                    }
                },
                update = { view ->
                    if (view.mode != mode) view.mode = mode
                    if (view.light != light) view.light = light
                    view.demoCompact = demoCompact
                },
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(20.dp)),
            )
        }
    }
}

@Composable
private fun AppearanceScreen(
    appearance: Appearance,
    onChange: (Appearance) -> Unit,
    onBack: () -> Unit,
) {
    val hasCustomKey = appearance.keyColor != 0
    GlassSuiteScaffold(
        title = "Appearance",
        subtitle = "Material 3 Expressive & Material You theming",
        onBack = onBack,
    ) {
        m3Group("Theme", key = "theme_mode") {
            row {
                M3DropdownRow(
                    title = "Dark theme mode",
                    summary = null,
                    items = ColorMode.entries.map { it.title },
                    selected = appearance.colorMode.ordinal,
                ) {
                    onChange(appearance.copy(colorMode = ColorMode.entries[it]))
                }
            }
        }
        m3Group("Material You Palette", key = "palette") {
            row {
                M3SwitchRow(
                    title = "Dynamic wallpaper colors (Monet)",
                    summary = if (hasCustomKey) {
                        "Tap 'A' below to return to automatic system wallpaper colors."
                    } else {
                        "Generates Material 3 tones directly from your Android wallpaper."
                    },
                    checked = appearance.monet && !hasCustomKey,
                    enabled = !hasCustomKey,
                ) {
                    onChange(appearance.copy(monet = it))
                }
            }
            row {
                Column {
                    Text(
                        "Custom seed color",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp),
                    )
                    ColorSwatches(appearance.keyColor) {
                        onChange(appearance.copy(keyColor = it))
                    }
                }
            }
            row {
                M3DropdownRow(
                    title = "Palette style",
                    summary = if (hasCustomKey) "HCT tonal scheme variant" else "Select a custom seed color above to customize",
                    items = PaletteStyle.entries.map { it.title },
                    selected = appearance.palette.ordinal,
                    enabled = hasCustomKey,
                ) {
                    onChange(appearance.copy(palette = PaletteStyle.entries[it]))
                }
            }
        }
        m3Group(null, key = "theme_note") {
            row {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "These theme choices style the GlassSuite companion app. Inside Instagram and WhatsApp, " +
                            "the liquid glass capsule automatically matches each app's active light or dark theme.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun BoolSettingRow(store: SettingsStore, profile: AppProfile, setting: Settings.Bool) {
    var checked by remember(profile, setting.key) {
        mutableStateOf(store.getSettingBool(profile, setting))
    }
    M3SwitchRow(
        title = setting.title,
        summary = formatSummary(profile, setting),
        checked = checked,
    ) {
        checked = it
        setting.field.set(it)
        Settings.touch()
        store.putSettingBool(profile, setting, it)
    }
}

@Composable
private fun NumberSettingRow(store: SettingsStore, profile: AppProfile, setting: Settings.Number) {
    var value by remember(profile, setting.key) {
        mutableFloatStateOf(store.getSettingFloat(profile, setting))
    }
    fun updateLive(v: Float) {
        value = v
        setting.field.set(v)
        Settings.touch()
    }
    M3SliderRow(
        title = setting.title,
        summary = formatSummary(profile, setting),
        value = value,
        range = setting.min..setting.max,
        valueText = formatValue(value, setting.unit),
        canReset = value != setting.default,
        onChange = ::updateLive,
        onFinished = { store.putSettingFloat(profile, setting, value) },
        onReset = {
            updateLive(setting.default)
            store.resetSetting(profile, setting)
        },
    )
}

private fun formatSummary(profile: AppProfile, setting: Settings.Setting): String? =
    listOfNotNull(
        setting.summary,
        if (setting.needsRestart) "Restart ${profile.displayName} to apply." else null,
    ).joinToString(" ").ifEmpty { null }

private fun formatValue(value: Float, unit: String): String = when (unit) {
    "%" -> (value * 100f).let { pct ->
        if (abs(pct - pct.roundToInt()) < 0.05f) "${pct.roundToInt()} %" else "%.1f %%".format(pct)
    }
    "dp" -> if (value % 1f == 0f) "${value.toInt()} dp" else "%.1f dp".format(value)
    "×" -> "%.2f×".format(value)
    else -> "%.2f".format(value)
}
