package com.movodesk.app

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import org.json.JSONArray

private const val SENTINEL = "\u200B"

/**
 * Integrated mobile keyboard experience:
 * - Clean tonal typing view using the native Android IME with instant keypress streaming
 * - Sleek Termux/Gboard-style compact extra-key bar (sticky Ctrl/Alt/Shift/Win, Esc, Tab, Del, Arrows)
 * - Portrait: F1–F12, Numpad & Snippets in a smooth drawer sheet
 * - Landscape: true side-by-side split-pane (typing + extra keys on left, Numpad/F-keys on right)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyboardPanel(sessionClient: MovoDeskSessionClient) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val prefs = remember(context) { context.getSharedPreferences("movodesk_snippets", Context.MODE_PRIVATE) }

    var liveField by remember { mutableStateOf(TextFieldValue(SENTINEL, selection = TextRange(SENTINEL.length))) }
    var lastSentBuffer by remember { mutableStateOf("") }
    var ctrlOn by remember { mutableStateOf(false) }
    var altOn by remember { mutableStateOf(false) }
    var shiftOn by remember { mutableStateOf(false) }
    var winOn by remember { mutableStateOf(false) }
    var showExtrasSheet by remember { mutableStateOf(false) }
    var extrasTab by remember { mutableStateOf("numpad") } // numpad | fn | snippets
    var numLockOn by remember { mutableStateOf(true) }

    var snippets by remember {
        val raw = prefs.getString("saved_snippets", "") ?: ""
        mutableStateOf(
            if (raw.isBlank()) listOf("npm run dev", "git status", "https://")
            else raw.split("\u001F").filter { it.isNotBlank() }
        )
    }
    var newSnippet by remember { mutableStateOf("") }
    var showMacroJsonDialog by remember { mutableStateOf(false) }
    var macroJsonText by remember { mutableStateOf("") }
    var macroError by remember { mutableStateOf<String?>(null) }

    fun saveSnippets(list: List<String>) {
        snippets = list
        prefs.edit().putString("saved_snippets", list.joinToString("\u001F")).apply()
    }

    fun modMask(): Int =
        (if (ctrlOn) 1 else 0) or (if (altOn) 2 else 0) or (if (shiftOn) 4 else 0) or (if (winOn) 8 else 0)

    fun clearMods() {
        ctrlOn = false; altOn = false; shiftOn = false; winOn = false
    }

    fun sendKey(key: String, useMods: Boolean = true) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val mask = if (useMods) modMask() else 0
        sessionClient.sendKey(key, action = "press", modifiers = mask)
        if (useMods && mask != 0) clearMods()
    }

    fun handleLiveDiff(incoming: TextFieldValue) {
        val raw = incoming.text
        val stripped = raw.replace(SENTINEL, "")

        if (!raw.startsWith(SENTINEL) && stripped.length < lastSentBuffer.length) {
            sendKey("Backspace", useMods = false)
            liveField = TextFieldValue(SENTINEL, selection = TextRange(SENTINEL.length))
            lastSentBuffer = ""
            return
        }
        if (raw.isEmpty()) {
            sendKey("Backspace", useMods = false)
            liveField = TextFieldValue(SENTINEL, selection = TextRange(SENTINEL.length))
            lastSentBuffer = ""
            return
        }

        val prev = lastSentBuffer
        var common = 0
        val minLen = minOf(prev.length, stripped.length)
        while (common < minLen && prev[common] == stripped[common]) common++

        repeat(prev.length - common) {
            sessionClient.sendKey("Backspace", action = "press", modifiers = 0)
        }

        val added = stripped.substring(common)
        if (added.isNotEmpty()) {
            val mask = modMask()
            if (mask != 0 && added.length == 1 && added[0].isLetter()) {
                sessionClient.sendKey(added.uppercase(), action = "press", modifiers = mask)
                clearMods()
            } else {
                added.split("\n").forEachIndexed { idx, chunk ->
                    if (chunk.isNotEmpty()) sessionClient.sendText(chunk)
                    if (idx < added.split("\n").lastIndex) {
                        sessionClient.sendKey("Enter", action = "press", modifiers = 0)
                    }
                }
            }
        }

        if (stripped.length > 48) {
            lastSentBuffer = ""
            liveField = TextFieldValue(SENTINEL, selection = TextRange(SENTINEL.length))
        } else {
            lastSentBuffer = stripped
            liveField = TextFieldValue(SENTINEL + stripped, selection = TextRange((SENTINEL + stripped).length))
        }
    }

    val typingColumn: @Composable (Modifier) -> Unit = { mod ->
        Column(
            modifier = mod.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                color = MovoSurface,
                shape = RoundedCornerShape(22.dp),
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live Typing", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MovoText)
                        Text("Instant stream", fontSize = 11.sp, color = MovoSecondary)
                    }
                    OutlinedTextField(
                        value = liveField,
                        onValueChange = { handleLiveDiff(it) },
                        placeholder = { Text("Tap to open Android keyboard…", fontSize = 14.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { sendKey("Enter", useMods = false) }),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Sleek Gboard/Termux-style compact extra-key bar
            Surface(
                color = MovoSurface,
                shape = RoundedCornerShape(18.dp),
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        PillKey("Esc") { sendKey("Escape", false) }
                        PillKey("Tab") { sendKey("Tab") }
                        PillKey("Ctrl", active = ctrlOn) { ctrlOn = !ctrlOn }
                        PillKey("Alt", active = altOn) { altOn = !altOn }
                        PillKey("Shift", active = shiftOn) { shiftOn = !shiftOn }
                        PillKey("Win", active = winOn) {
                            if (winOn) {
                                winOn = false
                                sendKey("LeftWin", false)
                            } else {
                                winOn = true
                            }
                        }
                        PillKey("Del") { sendKey("Delete") }
                        PillKey("◀") { sendKey("Left") }
                        PillKey("▲") { sendKey("Up") }
                        PillKey("▼") { sendKey("Down") }
                        PillKey("▶") { sendKey("Right") }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        PillKey("Win Start") { clearMods(); sendKey("LeftWin", false) }
                        PillKey("Ctrl+C") { sessionClient.sendKey("C", "press", 1) }
                        PillKey("Ctrl+V") { sessionClient.sendKey("V", "press", 1) }
                        PillKey("Ctrl+Z") { sessionClient.sendKey("Z", "press", 1) }
                        PillKey("Alt+Tab") { sessionClient.sendKey("Tab", "press", 2) }
                        PillKey("Clipboard") {
                            val act = context as? android.app.Activity
                            if (act != null && !act.hasWindowFocus()) {
                                android.widget.Toast.makeText(context, "Open MovoDesk in foreground to read clipboard", android.widget.Toast.LENGTH_SHORT).show()
                                return@PillKey
                            }
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip
                            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0)?.coerceToText(context)?.toString() else null
                            if (!text.isNullOrEmpty()) {
                                sessionClient.sendClipboardText(text, pasteAfterAck = false)
                            } else {
                                android.widget.Toast.makeText(context, "Nothing copied or clipboard blocked by Android", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        PillKey("Paste Ctrl+V") {
                            val act = context as? android.app.Activity
                            if (act != null && !act.hasWindowFocus()) {
                                android.widget.Toast.makeText(context, "Open MovoDesk in foreground to read clipboard", android.widget.Toast.LENGTH_SHORT).show()
                                return@PillKey
                            }
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip
                            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0)?.coerceToText(context)?.toString() else null
                            if (!text.isNullOrEmpty()) {
                                // ACK-gated: waits for Windows clipboard.result ok:true before sending Ctrl+V
                                sessionClient.sendClipboardText(text, pasteAfterAck = true)
                            } else {
                                android.widget.Toast.makeText(context, "Nothing copied or clipboard blocked by Android", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        PillKey("Voice") { sessionClient.sendKey("H", "press", 8) }
                    }
                }
            }

            if (!isLandscape) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(16.dp),
                        onClick = { extrasTab = "numpad"; showExtrasSheet = true }
                    ) { Text("Numpad & F-Keys", fontWeight = FontWeight.SemiBold) }
                    TextButton(
                        modifier = Modifier.height(48.dp),
                        onClick = { extrasTab = "snippets"; showExtrasSheet = true }
                    ) { Text("Snippets") }
                }
            }
        }
    }

    if (isLandscape) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MovoBg)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            typingColumn(Modifier.weight(1.25f).fillMaxHeight())
            Surface(
                color = MovoSurface,
                shape = RoundedCornerShape(22.dp),
                tonalElevation = 2.dp,
                modifier = Modifier.weight(0.95f).fillMaxHeight()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = extrasTab == "numpad", onClick = { extrasTab = "numpad" }, label = { Text("Numpad", fontSize = 11.sp) })
                        FilterChip(selected = extrasTab == "fn", onClick = { extrasTab = "fn" }, label = { Text("F1–F12", fontSize = 11.sp) })
                        FilterChip(selected = extrasTab == "snippets", onClick = { extrasTab = "snippets" }, label = { Text("Snippets", fontSize = 11.sp) })
                    }
                    when (extrasTab) {
                        "fn" -> FunctionRow { sendKey(it, false) }
                        "snippets" -> SnippetsContent(
                            snippets = snippets,
                            newSnippet = newSnippet,
                            onNewSnippetChange = { newSnippet = it },
                            onUse = { sessionClient.sendText(it) },
                            onRemove = { saveSnippets(snippets - it) },
                            onAdd = {
                                val t = newSnippet.trim()
                                if (t.isNotEmpty() && t !in snippets) { saveSnippets(snippets + t); newSnippet = "" }
                            },
                            onOpenJson = {
                                val arr = JSONArray(); snippets.forEach { arr.put(it) }
                                macroJsonText = arr.toString(2); macroError = null; showMacroJsonDialog = true
                            }
                        )
                        else -> NumpadSection(numLockOn, { numLockOn = !numLockOn }, { sessionClient.sendText(it) }) { sendKey(it, false) }
                    }
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MovoBg)
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            typingColumn(Modifier.fillMaxSize())
        }
    }

    if (showExtrasSheet && !isLandscape) {
        ModalBottomSheet(
            onDismissRequest = { showExtrasSheet = false },
            containerColor = MovoSurface
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = extrasTab == "numpad", onClick = { extrasTab = "numpad" }, label = { Text("Numpad") })
                    FilterChip(selected = extrasTab == "fn", onClick = { extrasTab = "fn" }, label = { Text("F1–F12") })
                    FilterChip(selected = extrasTab == "snippets", onClick = { extrasTab = "snippets" }, label = { Text("Snippets") })
                }
                when (extrasTab) {
                    "fn" -> FunctionRow { sendKey(it, false) }
                    "snippets" -> SnippetsContent(
                        snippets = snippets,
                        newSnippet = newSnippet,
                        onNewSnippetChange = { newSnippet = it },
                        onUse = { sessionClient.sendText(it) },
                        onRemove = { saveSnippets(snippets - it) },
                        onAdd = {
                            val t = newSnippet.trim()
                            if (t.isNotEmpty() && t !in snippets) { saveSnippets(snippets + t); newSnippet = "" }
                        },
                        onOpenJson = {
                            val arr = JSONArray(); snippets.forEach { arr.put(it) }
                            macroJsonText = arr.toString(2); macroError = null; showMacroJsonDialog = true
                        }
                    )
                    else -> NumpadSection(numLockOn, { numLockOn = !numLockOn }, { sessionClient.sendText(it) }) { sendKey(it, false) }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showMacroJsonDialog) {
        AlertDialog(
            onDismissRequest = { showMacroJsonDialog = false },
            title = { Text("Macro / Snippet JSON Pack") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Edit or paste a JSON string array to import macros.", fontSize = 12.sp)
                    OutlinedTextField(
                        value = macroJsonText,
                        onValueChange = { macroJsonText = it; macroError = null },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                    macroError?.let { Text(it, fontSize = 11.sp, color = MovoDanger) }
                }
            },
            confirmButton = {
                Button(onClick = {
                    try {
                        val arr = JSONArray(macroJsonText)
                        val imported = (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
                        if (imported.isNotEmpty()) saveSnippets(imported)
                        showMacroJsonDialog = false
                    } catch (ex: Exception) {
                        macroError = "Invalid JSON: ${ex.message}"
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showMacroJsonDialog = false }) { Text("Close") } }
        )
    }
}

@Composable
private fun PillKey(label: String, active: Boolean = false, onClick: () -> Unit) {
    val bg = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SnippetsContent(
    snippets: List<String>,
    newSnippet: String,
    onNewSnippetChange: (String) -> Unit,
    onUse: (String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit,
    onOpenJson: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            snippets.forEach { snip ->
                Surface(
                    color = MovoSurfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.clickable { onUse(snip) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(snip, fontSize = 12.sp, color = MovoText, maxLines = 1)
                        Text("×", fontSize = 14.sp, color = MovoMuted, modifier = Modifier.clickable { onRemove(snip) })
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newSnippet,
                onValueChange = onNewSnippetChange,
                placeholder = { Text("Add snippet…", fontSize = 12.sp) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f)
            )
            Button(onClick = onAdd, modifier = Modifier.height(48.dp)) { Text("Save") }
        }
        TextButton(onClick = onOpenJson) { Text("Import / Export JSON Pack", fontSize = 12.sp) }
    }
}

@Composable
private fun FunctionRow(onKey: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            (1..6).forEach { i -> KeyCap("F$i", Modifier.weight(1f).height(44.dp)) { onKey("F$i") } }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            (7..12).forEach { i -> KeyCap("F$i", Modifier.weight(1f).height(44.dp)) { onKey("F$i") } }
        }
    }
}

@Composable
private fun NumpadSection(
    numLockOn: Boolean,
    onToggleNumLock: () -> Unit,
    onSendText: (String) -> Unit,
    onKey: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            KeyCap("Num", Modifier.weight(1f).height(44.dp), active = numLockOn) { onToggleNumLock() }
            KeyCap("/", Modifier.weight(1f).height(44.dp)) { onSendText("/") }
            KeyCap("*", Modifier.weight(1f).height(44.dp)) { onSendText("*") }
            KeyCap("-", Modifier.weight(1f).height(44.dp)) { onSendText("-") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            KeyCap("7", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D7" else "Home") }
            KeyCap("8", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D8" else "Up") }
            KeyCap("9", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D9" else "PageUp") }
            KeyCap("+", Modifier.weight(1f).height(46.dp)) { onSendText("+") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            KeyCap("4", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D4" else "Left") }
            KeyCap("5", Modifier.weight(1f).height(46.dp)) { onKey("D5") }
            KeyCap("6", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D6" else "Right") }
            KeyCap("⌫", Modifier.weight(1f).height(46.dp)) { onKey("Backspace") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            KeyCap("1", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D1" else "End") }
            KeyCap("2", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D2" else "Down") }
            KeyCap("3", Modifier.weight(1f).height(46.dp)) { onKey(if (numLockOn) "D3" else "PageDown") }
            KeyCap("↵", Modifier.weight(1f).height(46.dp), active = true) { onKey("Enter") }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            KeyCap("0", Modifier.weight(2f).height(46.dp)) { onKey(if (numLockOn) "D0" else "Insert") }
            KeyCap(".", Modifier.weight(1f).height(46.dp)) { if (numLockOn) onSendText(".") else onKey("Delete") }
            KeyCap("Del", Modifier.weight(1f).height(46.dp)) { onKey("Delete") }
        }
    }
}

@Composable
private fun KeyCap(label: String, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    val bg = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
    }
}
