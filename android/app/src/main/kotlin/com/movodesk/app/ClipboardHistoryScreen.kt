package com.movodesk.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Local-only Clipboard History screen with `Phone | Desk` segmented tabs,
 * prominent `Send Phone Clip to PC` button (always bypasses lastSyncedHash),
 * manual paste/type send box, search, Copy / Send / Del actions, and Clear Tab.
 */
@Composable
fun ClipboardHistoryScreen(
    isConnected: Boolean,
    onSendTextToDesk: (String) -> Boolean,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Phone, 1 = Desk
    var search by remember { mutableStateOf("") }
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
        // Manual send ALWAYS bypasses lastSyncedHash
        ClipboardHistoryStore.recordPhoneCopyForce(clean)
        val ok = onSendTextToDesk(clean)
        Toast.makeText(context, if (ok) "Sent to PC clipboard" else "Not connected to PC", Toast.LENGTH_SHORT).show()
    }

    BackHandler(enabled = true) { onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose) {
                Text("Back", color = MaterialTheme.colorScheme.primary)
            }
            Text(
                text = "Clipboard History",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { ClipboardHistoryStore.clearTab(isDesk = activeTab == 1) }) {
                Text("Clear", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Spacer(Modifier.height(6.dp))

        // Prominent one-tap Send Phone Clip to PC button (bypasses lastSyncedHash)
        Button(
            onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip
                if (clip == null || clip.itemCount == 0) {
                    Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                } else {
                    val txt = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
                    sendWithFeedback(txt)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text("Send Phone Clip to PC")
        }

        Spacer(Modifier.height(8.dp))

        // Compact manual paste/type box + Send button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = manualText,
                onValueChange = { manualText = it },
                placeholder = { Text("Paste or type text to send...") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    if (manualText.isNotBlank()) {
                        sendWithFeedback(manualText)
                        manualText = ""
                    } else {
                        Toast.makeText(context, "Enter or paste text first", Toast.LENGTH_SHORT).show()
                    }
                },
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Send")
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (activeTab == 0) {
                Button(onClick = { activeTab = 0 }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                    Text("Phone (${phoneItems.size})")
                }
                OutlinedButton(onClick = { activeTab = 1 }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                    Text("Desk (${deskItems.size})")
                }
            } else {
                OutlinedButton(onClick = { activeTab = 0 }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                    Text("Phone (${phoneItems.size})")
                }
                Button(onClick = { activeTab = 1 }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                    Text("Desk (${deskItems.size})")
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search clips...") },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (activeTab == 0) "No phone clips recorded yet." else "No desktop clips synced yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.id }) { item ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp)
                    ) {
                        Text(
                            text = item.text,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onBackground,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = DateUtils.getRelativeTimeSpanString(item.timestampMs).toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(ClipData.newPlainText("MovoDesk", item.text))
                                Toast.makeText(context, "Copied to phone", Toast.LENGTH_SHORT).show()
                            }) { Text("Copy") }
                            TextButton(onClick = {
                                sendWithFeedback(item.text)
                            }) { Text("Send") }
                            TextButton(onClick = {
                                ClipboardHistoryStore.deleteItem(isDesk = activeTab == 1, id = item.id)
                            }) { Text("Del") }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}
