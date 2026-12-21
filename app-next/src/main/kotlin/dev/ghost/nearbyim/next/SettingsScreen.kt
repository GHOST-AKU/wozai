package dev.ghost.nearbyim.next

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.Color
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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            MainPageTitle(t("settings"))
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                val avatarLabel = t("avatar")
                DeviceAvatar(host.avatarRoot(null), state.nickname,
                    Modifier.clip(CircleShape).clickable(onClickLabel = avatarLabel, role = Role.Button, onClick = host::openAvatar),
                    large = true)
                Column(Modifier.weight(1f).clickable { dialog = "nickname" }.padding(vertical = 12.dp)) {
                    Text(state.nickname, style = MaterialTheme.typography.titleLarge)
                    Text(t("nickname"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick = host::openAvatar) { Text(avatarLabel) }
            }
            SectionLabel(t("appearanceSection"))
            SettingRow(t("theme"), t(when (AppAppearance.selection(host)) {
                "dark" -> "darkTheme"; "light" -> "lightTheme"; else -> "systemTheme"
            }), R.drawable.outline_lightbulb_24) { dialog = "theme" }
            SettingRow(t("language"), LanguageRegistry.languages().find { it.tag == AppLanguage.selection(host) }?.nativeName
                ?: t("systemLanguage"), R.drawable.outline_chat_bubble_24) { dialog = "language" }
            SettingRow(stringResource(R.string.next_accent), stringResource(host.accent.label),
                R.drawable.outline_lightbulb_24) { dialog = "accent" }
            SettingRow(stringResource(R.string.next_icon), stringResource(LauncherIcon.label(iconChoice)),
                R.drawable.paper_mono) { dialog = "icon" }
            SectionLabel(t("connectionsSection"))
            SettingRow(stringResource(R.string.next_private_notifications), stringResource(R.string.next_notification_settings_hint),
                R.drawable.outline_chat_bubble_24) { host.openNotificationSettings(MessageNotifications.PRIVATE_CHANNEL) }
            SettingRow(stringResource(R.string.next_nearby_notifications), stringResource(R.string.next_notification_settings_hint),
                R.drawable.outline_wifi_tethering_24) { host.openNotificationSettings(MessageNotifications.NEARBY_CHANNEL) }
            ListItem(headlineContent = { Text(t("readReceipts")) }, supportingContent = { Text(t("readReceiptsSummary")) },
                trailingContent = { Switch(state.readReceipts, host::setReadReceipts, enabled = state.ready) })
            var savePhotos by remember(host) { mutableStateOf(host.automaticPhotos()) }
            ListItem(headlineContent = { Text(t("galleryAutoSave")) }, trailingContent = {
                Switch(savePhotos == true, { enabled ->
                    if (host.setAutomaticPhotos(enabled)) savePhotos = enabled
                }, enabled = savePhotos != null, modifier = Modifier.semantics { contentDescription = host.text("galleryAutoSave") })
            })
            SettingRow(t("receiveFolder"), state.receiveFolder, R.drawable.outline_file_download_24) { dialog = "folder" }
            SettingRow(t("appPermissions"), t("permissionsSummary"), R.drawable.outline_front_hand_24, host::openAppSettings)
            SectionLabel(t("trustedDevices"))
        }
        if (state.trusted.isEmpty()) item {
            Text(t("noTrustedDevices"), Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(state.trusted, key = { it.id }) { device ->
            ListItem(headlineContent = { Text(device.name) }, supportingContent = { Text(t("trustedConnect")) },
                leadingContent = { DeviceAvatar(device.publicKey, device.name) }, trailingContent = {
                    IconButton(onClick = { revoke = device }) { AppIcon(R.drawable.outline_more_vert_24, t("deviceInfo")) }
                })
        }
        item {
            SectionLabel(t("appSection"))
            SettingRow(t("about"), LanguageRegistry.VERSION, R.drawable.outline_info_24) { dialog = "about" }
            SettingRow(stringResource(R.string.next_licenses), "AGPL-3.0-only", R.drawable.outline_description_24) {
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
        "icon" -> LauncherDialog(iconChoice, host.accent, { dialog = null }) {
            LauncherIcon.select(host, it, host.accent)
            iconChoice = it
            dialog = null
        }
        "accent" -> AccentDialog(host.accent, { dialog = null }) { host.setAccent(it); dialog = null }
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
private fun SettingRow(title: String, subtitle: String, icon: Int, onClick: () -> Unit) {
    ListItem(modifier = Modifier.clickable(onClick = onClick), headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) }, leadingContent = { AppIcon(icon) },
        trailingContent = { AppIcon(R.drawable.outline_keyboard_arrow_down_24) })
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

@Composable
private fun AccentDialog(selected: NextAccent, dismiss: () -> Unit, select: (NextAccent) -> Unit) {
    val dark = isSystemInDarkTheme()
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.next_accent)) }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            NextAccent.entries.filter { it != NextAccent.WALLPAPER || Build.VERSION.SDK_INT >= 31 }.forEach { accent ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected == accent, role = Role.RadioButton, onClick = { select(accent) }),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(selected == accent, onClick = null)
                    Box(Modifier.size(20.dp).background(
                        if (accent == NextAccent.WALLPAPER && selected == accent) MaterialTheme.colorScheme.primary
                        else Color(if (dark) accent.dark else accent.light), CircleShape))
                    Text(stringResource(accent.label), Modifier.weight(1f))
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(t("cancel")) } })
}

@Composable
private fun LauncherDialog(selected: String, accent: NextAccent, dismiss: () -> Unit, select: (String) -> Unit) {
    val options = listOf(LauncherIcon.INK, LauncherIcon.INVERSE, LauncherIcon.FOLLOW) +
        NextAccent.entries.filter { it != NextAccent.WALLPAPER }.map { it.name }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.next_icon)) }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(options) { choice ->
                val inverse = choice == LauncherIcon.INVERSE
                val tint = when (choice) {
                    LauncherIcon.INK -> Color.Black
                    LauncherIcon.INVERSE -> Color.White
                    LauncherIcon.FOLLOW -> if (accent == NextAccent.WALLPAPER)
                        androidx.compose.ui.res.colorResource(R.color.launcher_wallpaper) else Color(accent.light)
                    else -> Color(NextAccent.valueOf(choice).light)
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
