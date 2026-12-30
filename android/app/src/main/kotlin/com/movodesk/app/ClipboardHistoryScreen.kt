package com.movodesk.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Theme-aware Clipboard History screen (follows Volt Dark, Paper Volt, Coral Slate,
 * Glass Teal, Glass Light, and Obsidian seamlessly).
 * Uses adjustResize window mode without double imePadding so the top bar never clips.
 */
@Composable
fun ClipboardHistoryScreen(
    isConnected: Boolean,
    onSendTextToDesk: (String) -> Boolean,
    onPasteAndSend: () -> String = { "Clipboard unavailable" },
    onToggleAutoOpenLinks: (Boolean) -> Unit = {},
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val primary = cs.primary
    val onPrimary = cs.onPrimary
    val secondary = cs.secondary
    val danger = Color(0xFFF87171)
    val liveGreen = Color(0xFF34D399)

    val uiPrefs = remember(context) { context.getSharedPreferences("movodesk_ui_prefs", android.content.Context.MODE_PRIVATE) }
    var autoOpenLinks by remember { mutableStateOf(uiPrefs.getBoolean("auto_open_links", false)) }
    var clipSyncEnabled by remember { mutableStateOf(uiPrefs.getBoolean("pc_perm_clip", true)) }
    var pendingDeleteItem by remember { mutableStateOf<ClipboardHistoryItem?>(null) }
    androidx.compose.runtime.DisposableEffect(uiPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == "auto_open_links") autoOpenLinks = sp.getBoolean("auto_open_links", false)
            if (key == "pc_perm_clip") clipSyncEnabled = sp.getBoolean("pc_perm_clip", true)
        }
        uiPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { uiPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    var activeTab by remember { mutableIntStateOf(0) } // 0 = Phone, 1 = Desk
    var search by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var manualText by remember { mutableStateOf("") }
    val phoneItems by ClipboardHistoryStore.phoneItems.collectAsState()
    val deskItems by ClipboardHistoryStore.deskItems.collectAsState()

    val source = if (activeTab == 0) phoneItems else deskItems
    val filtered = remember(source, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) source else source.filter { it.text.lowercase().contains(q) }
    }

    fun sendWithFeedback(text: String) {
        if (!isConnected) {
            Toast.makeText(context, "Not connected to PC", Toast.LENGTH_SHORT).show()
            return
        }
        val clean = text.trim()
        if (clean.isEmpty()) {
            Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
            return
        }
        ClipboardHistoryStore.recordPhoneCopyForce(clean)
        val ok = onSendTextToDesk(clean)
        Toast.makeText(context, if (ok) "Sent to PC clipboard" else "Not connected to PC", Toast.LENGTH_SHORT).show()
    }

    BackHandler(enabled = true) {
        if (searchOpen) {
            searchOpen = false
            search = ""
        } else {
            onClose()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.background)
            .statusBarsPadding()
            .displayCutoutPadding()
    ) {
        // Minimal Modern Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose) {
                Icon(RemoteIcons.Back, contentDescription = "Back", tint = cs.onBackground, modifier = Modifier.size(22.dp))
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(primary.copy(alpha = 0.16f))
                    .border(1.dp, primary.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(ActionIcons.Clipboard, contentDescription = null, tint = primary, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Clipboard", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = cs.onBackground)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(if (isConnected) liveGreen else cs.onSurfaceVariant))
                    Text(
                        if (isConnected) "Live LAN sync" else "Offline • saved locally",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (clipSyncEnabled) liveGreen.copy(alpha = 0.22f) else cs.surfaceVariant)
                    .border(1.dp, if (clipSyncEnabled) liveGreen.copy(alpha = 0.55f) else cs.outline.copy(alpha = 0.25f), CircleShape)
                    .clickable {
                        val next = !clipSyncEnabled
                        clipSyncEnabled = next
                        uiPrefs.edit().putBoolean("pc_perm_clip", next).putBoolean("auto_sync_clipboard", next).apply()
                        Toast.makeText(context, if (next) "Clipboard Sync ON" else "Clipboard Sync OFF", Toast.LENGTH_SHORT).show()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    ActionIcons.Reconnect,
                    contentDescription = if (clipSyncEnabled) "Clipboard Sync ON" else "Clipboard Sync OFF",
                    tint = if (clipSyncEnabled) liveGreen else cs.onSurfaceVariant,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(primary.copy(alpha = 0.14f))
                    .clickable { searchOpen = !searchOpen; if (!searchOpen) search = "" },
                contentAlignment = Alignment.Center
            ) { Icon(ActionIcons.Search, contentDescription = "Search", tint = primary, modifier = Modifier.size(18.dp)) }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(danger.copy(alpha = 0.14f))
                    .clickable { ClipboardHistoryStore.clearTab(isDesk = activeTab == 1) },
                contentAlignment = Alignment.Center
            ) { Icon(ActionIcons.Trash, contentDescription = "Clear", tint = danger, modifier = Modifier.size(18.dp)) }
        }

        if (searchOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(cs.surfaceVariant.copy(alpha = 0.7f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(ActionIcons.Search, contentDescription = null, tint = primary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = search,
                    onValueChange = { search = it },
                    singleLine = true,
                    textStyle = TextStyle(color = cs.onSurface, fontSize = 13.5.sp),
                    cursorBrush = SolidColor(primary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (search.isEmpty()) Text("Search clips...", color = cs.onSurfaceVariant, fontSize = 13.5.sp)
                        inner()
                    }
                )
            }
        }

        // Compact synced Auto-Open Copied Links toggle (OFF by default)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(cs.surface)
                .border(1.dp, cs.outline.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    "Auto-Open Copied Links",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface
                )
                Text(
                    if (autoOpenLinks) "Links open automatically in browser" else "Off — tap Open on notification only",
                    fontSize = 10.5.sp,
                    color = cs.onSurfaceVariant
                )
            }
            androidx.compose.material3.Switch(
                checked = autoOpenLinks,
                onCheckedChange = { enabled ->
                    autoOpenLinks = enabled
                    uiPrefs.edit().putBoolean("auto_open_links", enabled).apply()
                    onToggleAutoOpenLinks(enabled)
                }
            )
        }

        // Sleek Theme-Matched Underline Tabs
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            listOf(
                Triple(0, "Phone", Triple(phoneItems.size, ActionIcons.Phone, primary)),
                Triple(1, "Desk", Triple(deskItems.size, ActionIcons.Desktop, secondary))
            ).forEach { (idx, label, meta) ->
                val active = activeTab == idx
                val count = meta.first
                val icon = meta.second
                val accent = meta.third
                Column(
                    modifier = Modifier.clickable { activeTab = idx }.padding(top = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(icon, contentDescription = null, tint = if (active) accent else cs.onSurfaceVariant, modifier = Modifier.size(15.dp))
                        Text(
                            "$label ($count)",
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) accent else cs.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    Box(
                        modifier = Modifier
                            .width(56.dp)
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (active) accent else Color.Transparent)
                    )
                }
            }
        }

        // Clipped Main Area (prevents empty state from ever overlapping top bar)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .padding(horizontal = 16.dp)
        ) {
            if (filtered.isEmpty()) {
                val accent = if (activeTab == 0) primary else secondary
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.align(Alignment.Center).padding(vertical = 8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(accent.copy(alpha = 0.14f))
                            .border(1.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(if (activeTab == 0) ActionIcons.Phone else ActionIcons.Desktop, contentDescription = null, tint = accent, modifier = Modifier.size(28.dp))
                    }
                    Text(if (activeTab == 0) "No phone clips yet" else "No desk clips yet", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = cs.onBackground)
                    Text(
                        if (activeTab == 0) "Tap Paste & Send below or type a note" else "Copy text on Windows to see it here",
                        fontSize = 12.sp,
                        color = cs.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filtered, key = { it.id }) { item ->
                        val accent = if (activeTab == 0) primary else secondary
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surface,
                            modifier = Modifier.fillMaxWidth().border(1.dp, cs.outline.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.15f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(if (activeTab == 0) ActionIcons.Phone else ActionIcons.Desktop, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        val imgPath = item.imagePath
                                        if (imgPath != null) {
                                            val bmp = remember(imgPath) { BitmapFactory.decodeFile(imgPath) }
                                            if (bmp != null) {
                                                Image(
                                                    bitmap = bmp.asImageBitmap(),
                                                    contentDescription = "Clipboard image",
                                                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(140.dp)
                                                        .clip(RoundedCornerShape(12.dp))
                                                )
                                            }
                                        } else {
                                            Text(item.text, fontSize = 13.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, color = cs.onSurface)
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(DateUtils.getRelativeTimeSpanString(item.timestampMs).toString(), fontSize = 10.5.sp, color = cs.onSurfaceVariant)
                                    }
                                }
                                val firstUrl = remember(item.text) {
                                    Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
                                        .find(item.text)?.value?.trimEnd('.', ',', ')', ';')
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (firstUrl != null) {
                                        Box(
                                            modifier = Modifier.size(32.dp).clip(CircleShape).background(secondary.copy(alpha = 0.16f)).clickable {
                                                runCatching {
                                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(firstUrl)).apply {
                                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    })
                                                }.onFailure {
                                                    Toast.makeText(context, "Could not open link", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            contentAlignment = Alignment.Center
                                        ) { Icon(ActionIcons.ExternalLink, contentDescription = "Visit on phone", tint = secondary, modifier = Modifier.size(15.dp)) }
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier.size(32.dp).clip(CircleShape).background(primary.copy(alpha = 0.16f)).clickable {
                                                if (!isConnected) {
                                                    Toast.makeText(context, "Not connected to PC", Toast.LENGTH_SHORT).show()
                                                } else {
                                                    val ok = onSendTextToDesk("open_url:$firstUrl")
                                                    Toast.makeText(context, if (ok) "Opening on PC browser..." else "Not connected to PC", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            contentAlignment = Alignment.Center
                                        ) { Icon(ActionIcons.Desktop, contentDescription = "Open on PC", tint = primary, modifier = Modifier.size(15.dp)) }
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Box(
                                        modifier = Modifier.size(32.dp).clip(CircleShape).background(primary.copy(alpha = 0.14f)).clickable {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            val imgPath = item.imagePath
                                            if (imgPath != null) {
                                                runCatching {
                                                    val uri = androidx.core.content.FileProvider.getUriForFile(
                                                        context,
                                                        "${context.packageName}.fileprovider",
                                                        java.io.File(imgPath)
                                                    )
                                                    cm?.setPrimaryClip(ClipData.newUri(context.contentResolver, "MovoDesk Image", uri))
                                                    Toast.makeText(context, "Image copied", Toast.LENGTH_SHORT).show()
                                                }.onFailure {
                                                    Toast.makeText(context, "Could not copy image", Toast.LENGTH_SHORT).show()
                                                }
                                            } else {
                                                cm?.setPrimaryClip(ClipData.newPlainText("MovoDesk", item.text))
                                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        contentAlignment = Alignment.Center
                                    ) { Icon(ActionIcons.Copy, contentDescription = "Copy", tint = primary, modifier = Modifier.size(15.dp)) }
                                    if (activeTab == 0) {
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier.size(32.dp).clip(CircleShape).background(liveGreen.copy(alpha = 0.14f)).clickable { sendWithFeedback(item.text) },
                                            contentAlignment = Alignment.Center
                                        ) { Icon(ActionIcons.ArrowUp, contentDescription = "Send", tint = liveGreen, modifier = Modifier.size(16.dp)) }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier.size(32.dp).clip(CircleShape).background(danger.copy(alpha = 0.16f)).clickable { pendingDeleteItem = item },
                                        contentAlignment = Alignment.Center
                                    ) { Icon(ActionIcons.Trash, contentDescription = "Delete", tint = danger, modifier = Modifier.size(15.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom Pill Composer + Quick Paste Chip (properly clears both nav bar and IME keyboard)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(20.dp))
                    .background(primary.copy(alpha = 0.14f))
                    .border(1.dp, primary.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                    .clickable {
                        if (!isConnected) {
                            Toast.makeText(context, "Not connected to PC", Toast.LENGTH_SHORT).show()
                        } else {
                            val result = onPasteAndSend()
                            Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(ActionIcons.Clipboard, contentDescription = null, tint = primary, modifier = Modifier.size(15.dp))
                Text("Paste & Send Phone Clip", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = primary)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(cs.surfaceVariant.copy(alpha = 0.85f))
                    .border(1.dp, cs.outline.copy(alpha = 0.28f), RoundedCornerShape(26.dp))
                    .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicTextField(
                    value = manualText,
                    onValueChange = { manualText = it },
                    singleLine = true,
                    textStyle = TextStyle(color = cs.onSurface, fontSize = 14.sp),
                    cursorBrush = SolidColor(primary),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (manualText.isEmpty()) Text("Type text to send to PC...", color = cs.onSurfaceVariant, fontSize = 13.5.sp)
                        inner()
                    }
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(primary)
                        .clickable {
                            if (manualText.isNotBlank()) {
                                sendWithFeedback(manualText)
                                manualText = ""
                            } else {
                                Toast.makeText(context, "Enter text first", Toast.LENGTH_SHORT).show()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(ActionIcons.ArrowUp, contentDescription = "Send", tint = onPrimary, modifier = Modifier.size(20.dp))
                }
            }
        }
    }

    pendingDeleteItem?.let { delItem ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingDeleteItem = null },
            title = { Text("Delete clipboard item?") },
            text = { Text("Choose whether to remove this item only from your phone or from both devices.") },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        ClipboardHistoryStore.deleteItem(isDesk = activeTab == 1, id = delItem.id)
                        if (isConnected) {
                            if (delItem.imagePath != null && delItem.contentHash.isNotBlank()) {
                                onSendTextToDesk("clip_delete_hash:${delItem.contentHash}")
                            } else if (delItem.text.isNotBlank()) {
                                onSendTextToDesk("clip_delete:${delItem.text}")
                            } else if (delItem.contentHash.isNotBlank()) {
                                onSendTextToDesk("clip_delete_hash:${delItem.contentHash}")
                            }
                        }
                        pendingDeleteItem = null
                    }
                ) { Text("Delete for Both", color = danger) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        ClipboardHistoryStore.deleteItem(isDesk = activeTab == 1, id = delItem.id)
                        pendingDeleteItem = null
                    }
                ) { Text("Delete for Me") }
            }
        )
    }
}
