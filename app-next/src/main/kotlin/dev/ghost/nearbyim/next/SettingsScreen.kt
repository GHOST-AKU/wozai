package dev.ghost.nearbyim.next

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ghost.nearbyim.*
import dev.ghost.nearbyim.R
import dev.ghost.nearbyim.i18n.LanguageRegistry

@Composable
fun SettingsScreen(state: NextState, host: MainActivity) {
    var iconChoice by remember(host) { mutableStateOf(LauncherIcon.read(host)) }
    var dialog by rememberSaveable { mutableStateOf<String?>(null) }
    var nickname by rememberSaveable(state.nickname) { mutableStateOf(state.nickname) }
    var revoke by remember { mutableStateOf<ChatStore.TrustedDevice?>(null) }
    val vivid = LocalVivid.current
    val scheme = MaterialTheme.colorScheme
    val background = if (vivid && !isSystemInDarkTheme()) scheme.surfaceContainer else scheme.background
    LazyColumn(Modifier.fillMaxSize().background(background), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            MainPageTitle(t("settings"))
            val profile = if (vivid) Modifier.settingCard(true, true).padding(16.dp)
                else Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    .background(scheme.primaryContainer, RoundedCornerShape(32.dp))
                    .padding(horizontal = 18.dp, vertical = 20.dp)
            Row(Modifier.fillMaxWidth().then(profile), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val avatarLabel = t("avatar")
                DeviceAvatar(host.avatarRoot(null), state.nickname,
                    Modifier.then(if (vivid) Modifier.size(60.dp) else Modifier).clip(CircleShape).clickable(onClickLabel = avatarLabel, role = Role.Button, onClick = host::openAvatar),
                    large = true)
                Column(Modifier.weight(1f).clickable { dialog = "nickname" }.padding(vertical = 12.dp)) {
                    Text(state.nickname, color = if (vivid) scheme.onSurface else scheme.onPrimaryContainer,
                        style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(t("nickname"), color = if (vivid) scheme.onSurfaceVariant else scheme.onPrimaryContainer.copy(alpha = .75f),
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (vivid) TextButton(onClick = host::openAvatar) { Text(avatarLabel) }
                else Button(onClick = host::openAvatar) { Text(avatarLabel) }
            }
            SectionLabel(t("appearanceSection"))
            SettingRow(t("theme"), t(when (AppAppearance.selection(host)) {
                "dark" -> "darkTheme"; "light" -> "lightTheme"; else -> "systemTheme"
            }), R.drawable.outline_lightbulb_24, first = true) { dialog = "theme" }
            SettingRow(t("language"), LanguageRegistry.languages().find { it.tag == AppLanguage.selection(host) }?.nativeName
                ?: t("systemLanguage"), R.drawable.setting_language) { dialog = "language" }
            if (Build.VERSION.SDK_INT >= 31) SettingRow(stringResource(R.string.next_dynamic_color),
                stringResource(R.string.next_wallpaper_hint), R.drawable.setting_dynamic,
                checked = host.dynamicColors) { host.useDynamicColors(!host.dynamicColors) }
            if (!host.dynamicColors) SettingRow(stringResource(R.string.next_accent),
                stringResource(if (host.vividAccent) R.string.next_vivid else R.string.next_soft) + " · " + stringResource(host.accent.label),
                R.drawable.setting_palette) { dialog = "accent" }
            SettingRow(stringResource(R.string.next_icon), stringResource(LauncherIcon.label(iconChoice)),
                R.drawable.paper_mono, last = true) { dialog = "icon" }
            SectionLabel(t("connectionsSection"))
            SettingRow(stringResource(R.string.next_private_notifications), stringResource(R.string.next_notification_settings_hint),
                R.drawable.setting_bell, first = true) { host.openNotificationSettings(MessageNotifications.PRIVATE_CHANNEL) }
            SettingRow(stringResource(R.string.next_nearby_notifications), stringResource(R.string.next_notification_settings_hint),
                R.drawable.outline_wifi_tethering_24) { host.openNotificationSettings(MessageNotifications.NEARBY_CHANNEL) }
            SettingRow(t("readReceipts"), t("readReceiptsSummary"), R.drawable.setting_receipts,
                checked = state.readReceipts, enabled = state.ready) { host.setReadReceipts(!state.readReceipts) }
            var savePhotos by remember(host) { mutableStateOf(host.automaticPhotos()) }
            SettingRow(t("galleryAutoSave"), "", R.drawable.outline_photo_24,
                checked = savePhotos == true, enabled = savePhotos != null) {
                val enabled = savePhotos != true
                if (host.setAutomaticPhotos(enabled)) savePhotos = enabled
            }
            SettingRow(t("receiveFolder"), state.receiveFolder, R.drawable.outline_file_download_24) { dialog = "folder" }
            SettingRow(t("appPermissions"), t("permissionsSummary"), R.drawable.outline_front_hand_24, last = true, onClick = host::openAppSettings)
            SectionLabel(t("trustedDevices"))
        }
        if (state.trusted.isEmpty()) item {
            Text(t("noTrustedDevices"), Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(state.trusted, key = { it.id }) { device ->
            ListItem(modifier = Modifier.settingCard(true, true).clickable { revoke = device },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                headlineContent = { Text(device.name) }, supportingContent = { Text(t("trustedConnect")) },
                leadingContent = { DeviceAvatar(device.publicKey, device.name) }, trailingContent = {
                    Text(t("deviceInfo"), color = MaterialTheme.colorScheme.primary)
                })
        }
        item {
            SectionLabel(t("appSection"))
            SettingRow(t("about"), LanguageRegistry.VERSION, R.drawable.outline_info_24, first = true) { dialog = "about" }
            SettingRow(stringResource(R.string.next_licenses), "AGPL-3.0-only", R.drawable.outline_description_24, last = true) {
                dialog = "licenses"
            }
            Text(t("privacy"), Modifier.padding(24.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    when (dialog) {
        "licenses" -> OpenSourceLicenses { dialog = null }
        "nickname" -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text(t("yourNickname")) },
            text = { OutlinedTextField(nickname, { nickname = it }, singleLine = true, label = { Text(t("nickname")) }) },
            confirmButton = { TextButton(onClick = { host.setNickname(nickname); dialog = null }, enabled = state.ready) { Text(t("save")) } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(t("cancel")) } })
        "theme" -> ChoiceDialog(t("theme"), listOf("system", "light", "dark").map {
            it to t(when(it) { "dark" -> "darkTheme"; "light" -> "lightTheme"; else -> "systemTheme" })
        }, AppAppearance.selection(host), { dialog = null }) { dialog = null; host.setTheme(it) }
        "icon" -> LauncherDialog(iconChoice, host, { dialog = null }) {
            LauncherIcon.select(host, it, host.accent)
            iconChoice = it
            dialog = null
        }
        "accent" -> AccentDialog(host.accent, host.vividAccent, { dialog = null }) { color, vivid -> host.setAccent(color, vivid); dialog = null }
        "language" -> ChoiceDialog(t("language"), listOf("system" to t("systemLanguage")) +
            LanguageRegistry.languages().map { it.tag to it.nativeName }, AppLanguage.selection(host),
            { dialog = null }) { dialog = null; host.setLanguage(it) }
        "folder" -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text(t("receiveFolder")) },
            text = { Text(t("receiveFolderSummary")) },
            confirmButton = { TextButton(onClick = { dialog = null; host.chooseFolder() }) { Text(t("receiveFolderChoose")) } },
            dismissButton = { TextButton(onClick = { dialog = null; host.stopFolder() }) { Text(t("receiveFolderStop")) } })
        "about" -> AlertDialog(onDismissRequest = { dialog = null }, title = { Text("我在next") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(LanguageRegistry.VERSION)
                Text(stringResource(R.string.next_experiment))
                Text(stringResource(R.string.next_independent_profile))
            } }, confirmButton = { TextButton(onClick = { dialog = null }) { Text(t("close")) } })
    }
    revoke?.let { device ->
        AlertDialog(onDismissRequest = { revoke = null }, title = { Text(device.name) }, text = { Text(t("trustHint")) },
            confirmButton = { TextButton(onClick = { host.revokeTrust(device.id); revoke = null }) { Text(t("revoke")) } },
            dismissButton = { TextButton(onClick = { revoke = null }) { Text(t("cancel")) } })
    }
}

@Composable
private fun Modifier.settingCard(first: Boolean, last: Boolean): Modifier {
    if (LocalVivid.current) {
        val top = if (first) 18.dp else 0.dp
        val bottom = if (last) 18.dp else 0.dp
        return padding(horizontal = 16.dp).clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(if (isSystemInDarkTheme()) MaterialTheme.colorScheme.surfaceContainer else Color.White)
    }
    val top = if (first) 24.dp else 5.dp
    val bottom = if (last) 24.dp else 5.dp
    return padding(horizontal = 16.dp, vertical = 1.dp)
        .clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(MaterialTheme.colorScheme.surfaceContainer)
}

@Composable
private fun SettingRow(title: String, subtitle: String, icon: Int, first: Boolean = false,
                       last: Boolean = false, checked: Boolean? = null, enabled: Boolean = true,
                       onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val action = if (checked == null) Modifier.clickable(enabled = enabled, onClick = onClick)
        else Modifier.toggleable(checked, enabled, Role.Switch) { onClick() }
    if (LocalVivid.current) {
        VividSetting(title, subtitle, icon, first, last, checked, enabled, action)
        return
    }
    Row(Modifier.fillMaxWidth().settingCard(first, last).then(action)
        .heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(shape = CircleShape, color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { AppIcon(icon) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant)
        }
        if (checked != null) Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun ChoiceDialog(title: String, choices: List<Pair<String, String>>, selected: String, dismiss: () -> Unit, select: (String) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            choices.forEach { (value, name) ->
                Row(Modifier.fillMaxWidth().clickable { select(value) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected == value, onClick = null)
                    Text(name, Modifier.padding(start = 12.dp))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(t("cancel")) } })
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AccentDialog(selected: NextAccent, initialVivid: Boolean, dismiss: () -> Unit, select: (NextAccent, Boolean) -> Unit) {
    val dark = isSystemInDarkTheme()
    var candidate by rememberSaveable(selected) { mutableStateOf(selected) }
    var vivid by rememberSaveable(initialVivid) { mutableStateOf(initialVivid) }
    val preview = remember(dark, candidate, vivid) { nextColors(dark, candidate, vivid) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.next_accent)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(R.string.next_soft, R.string.next_vivid).forEachIndexed { index, label ->
                        SegmentedButton(selected = vivid == (index == 1), onClick = { vivid = index == 1 },
                            shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(stringResource(label)) }
                    }
                }
                Column(Modifier.fillMaxWidth().background(preview.surface, RoundedCornerShape(24.dp)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(t("app"), color = preview.onSurface, style = MaterialTheme.typography.titleMedium)
                    Box(Modifier.fillMaxWidth(.56f).height(26.dp).background(preview.secondaryContainer,
                        RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp)))
                    Text(stringResource(candidate.label), color = preview.onPrimaryContainer,
                        modifier = Modifier.align(Alignment.End).background(preview.primaryContainer,
                            RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)).padding(horizontal = 18.dp, vertical = 8.dp))
                    LinearWavyProgressIndicator(progress = { .54f }, color = preview.primary,
                        trackColor = preview.tertiaryContainer, modifier = Modifier.fillMaxWidth())
                }
                NextAccent.entries.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        pair.forEach { accent ->
                            val colors = remember(accent, dark, vivid) { nextColors(dark, accent, vivid) }
                            val swatch = accent.supportColor ?: colors.primary
                            val active = candidate == accent
                            val scale by animateFloatAsState(if (active) 1f else .87f,
                                MaterialTheme.motionScheme.fastSpatialSpec(), label = "Palette selection")
                            val shape = RoundedCornerShape(22.dp)
                            Column(Modifier.weight(1f).clip(shape).background(colors.surfaceContainerHigh)
                                .border(2.dp, if (active) colors.primary else Color.Transparent, shape)
                                .selectable(active, role = Role.RadioButton) { candidate = accent }.padding(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Column(Modifier.scale(scale).size(46.dp).clip(CircleShape)) {
                                    Box(Modifier.fillMaxWidth().weight(1f).background(swatch),
                                        contentAlignment = Alignment.Center) {
                                        if (active) Text("✓", color = if (swatch.luminance() > .179f) Color.Black else Color.White, style = MaterialTheme.typography.labelLarge)
                                    }
                                    Row(Modifier.weight(1f)) {
                                        Box(Modifier.weight(1f).fillMaxHeight().background(colors.primaryContainer))
                                        Box(Modifier.weight(1f).fillMaxHeight().background(colors.tertiary))
                                    }
                                }
                                Text(stringResource(accent.label), color = colors.onSurface,
                                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { select(candidate, vivid) }) { Text(t("save")) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(t("cancel")) } })
}

@Composable
private fun VividSetting(title: String, subtitle: String, icon: Int, first: Boolean, last: Boolean,
                         checked: Boolean?, enabled: Boolean, action: Modifier) {
    val colors = MaterialTheme.colorScheme
    val tile = when (icon) {
        R.drawable.outline_lightbulb_24 -> Color(0xFFFF9500)
        R.drawable.setting_language -> Color(0xFF167CF5)
        R.drawable.setting_dynamic -> Color(0xFF6359D9)
        R.drawable.setting_palette -> colors.primary
        R.drawable.setting_bell -> Color(0xFFFF414A)
        R.drawable.outline_wifi_tethering_24 -> Color(0xFF00A4C7)
        R.drawable.setting_receipts -> Color(0xFF21AE6B)
        R.drawable.outline_photo_24 -> Color(0xFFEC4278)
        R.drawable.outline_file_download_24 -> Color(0xFF2186ED)
        R.drawable.outline_front_hand_24 -> Color(0xFF8256DA)
        R.drawable.outline_info_24 -> Color(0xFF737381)
        else -> Color(0xFF418B9A)
    }
    val value = icon == R.drawable.outline_lightbulb_24 || icon == R.drawable.setting_language ||
        icon == R.drawable.setting_palette || icon == R.drawable.outline_info_24 ||
        icon == R.drawable.outline_description_24
    val hint = icon == R.drawable.setting_bell || icon == R.drawable.outline_wifi_tethering_24
    Column(Modifier.fillMaxWidth().settingCard(first, last)) {
        Row(Modifier.fillMaxWidth().then(action).alpha(if (enabled) 1f else .55f)
            .heightIn(min = 54.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = RoundedCornerShape(8.dp), color = tile,
                contentColor = if (icon == R.drawable.setting_palette) colors.onPrimary else Color.White) {
                Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                    AppIcon(icon, modifier = Modifier.size(20.dp))
                }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val inline = value && maxWidth >= 190.dp && LocalDensity.current.fontScale <= 1.15f
                val titleStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                if (inline) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(title, Modifier.weight(1f), style = titleStyle, color = colors.onSurface)
                        Text(subtitle, Modifier.widthIn(max = this@BoxWithConstraints.maxWidth * .54f),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                } else Column {
                    Text(title, style = titleStyle, color = colors.onSurface)
                    if (!hint && subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
            }
            if (checked != null) Switch(checked, onCheckedChange = null, enabled = enabled,
                colors = SwitchDefaults.colors(uncheckedBorderColor = Color.Transparent,
                    uncheckedTrackColor = colors.surfaceContainerHighest, uncheckedThumbColor = Color.White,
                    checkedThumbColor = colors.onPrimary))
            else CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant.copy(alpha = .60f)) {
                AppIcon(R.drawable.setting_disclosure, modifier = Modifier.size(16.dp))
            }
        }
        if (!last) HorizontalDivider(Modifier.padding(start = 56.dp), thickness = .5.dp,
            color = colors.outlineVariant)
    }
}

@Composable
private fun LauncherDialog(selected: String, host: MainActivity, dismiss: () -> Unit, select: (String) -> Unit) {
    val options = listOf(LauncherIcon.INK, LauncherIcon.INVERSE, LauncherIcon.FOLLOW) +
        NextAccent.entries.map { it.name }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.next_icon)) }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(options) { choice ->
                val inverse = choice == LauncherIcon.INVERSE
                val tint = when (choice) {
                    LauncherIcon.INK -> Color.Black
                    LauncherIcon.INVERSE -> Color.White
                    LauncherIcon.FOLLOW -> if (host.dynamicColors)
                        androidx.compose.ui.res.colorResource(R.color.launcher_wallpaper) else if (host.vividAccent) host.accent.vivid(false) else Color(host.accent.ink)
                    else -> Color(NextAccent.valueOf(choice).ink)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(selected == choice, role = Role.RadioButton, onClick = { select(choice) }),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(selected == choice, onClick = null)
                    Box(Modifier.size(40.dp).clip(CircleShape).background(if (inverse) Color.Black else Color.White),
                        contentAlignment = Alignment.Center) {
                        Icon(androidx.compose.ui.res.painterResource(R.drawable.paper_mono), null,
                            Modifier.requiredSize(60.dp), tint = tint)
                    }
                    Text(stringResource(LauncherIcon.label(choice)), Modifier.weight(1f))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(t("cancel")) } })
}
