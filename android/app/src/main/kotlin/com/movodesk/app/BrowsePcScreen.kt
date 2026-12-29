package com.movodesk.app

import androidx.activity.compose.BackHandler
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.FileOrganizer
import com.movodesk.domain.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val PC_ROOTS = listOf("Downloads", "Pictures", "Videos", "Desktop", "Documents")
private val thumbCache = LruCache<String, Bitmap>(72)

private val PlayTriangleIcon: ImageVector by lazy {
    ImageVector.Builder("PlayOnly", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
        }
    }.build()
}

private val FolderVectorIcon: ImageVector by lazy {
    ImageVector.Builder("FolderVec", 24.dp, 24.dp, 24f, 24f).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(3f, 7f); lineTo(9f, 7f); lineTo(11f, 9f); lineTo(21f, 9f)
            lineTo(21f, 18f); quadTo(21f, 19.5f, 19.5f, 19.5f); lineTo(4.5f, 19.5f)
            quadTo(3f, 19.5f, 3f, 18f); close()
        }
    }.build()
}

/**
 * Live Files & Gallery screen bound strictly to MaterialTheme.colorScheme and typography.
 * Fetches real 320px JPEG thumbnails for PC photos AND videos from /api/v1/files/thumb
 * over the pinned TLS OkHttpClient, with crisp folder names and bottom filename scrims.
 */
@Composable
fun BrowsePcScreen(
    sessionClient: MovoDeskSessionClient,
    onSendFilesClick: () -> Unit,
    onSendAnyFilesClick: () -> Unit,
    onClose: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val snapshot by sessionClient.snapshot.collectAsState()
    val listing by sessionClient.pcFiles.collectAsState()
    val isConnected = snapshot.state == SessionState.AUTHENTICATED

    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var viewMode by rememberSaveable { mutableStateOf("Grid") }
    var sortBy by rememberSaveable { mutableStateOf("Name") }

    LaunchedEffect(isConnected) {
        if (isConnected) {
            sessionClient.browsePc(listing.root, listing.path)
        }
    }

    val filtered = remember(listing.entries, searchQuery, sortBy) {
        val q = searchQuery.trim().lowercase()
        val base = if (q.isEmpty()) listing.entries else listing.entries.filter { it.name.lowercase().contains(q) }
        when (sortBy) {
            "Size" -> base.sortedWith(compareByDescending<MovoDeskSessionClient.PcFileEntry> { it.isDirectory }.thenByDescending { it.sizeBytes })
            "Type" -> base.sortedWith(compareByDescending<MovoDeskSessionClient.PcFileEntry> { it.isDirectory }.thenBy { it.category }.thenBy { it.name.lowercase() })
            else -> base.sortedWith(compareByDescending<MovoDeskSessionClient.PcFileEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    fun openEntry(entry: MovoDeskSessionClient.PcFileEntry) {
        if (entry.isDirectory) {
            searchQuery = ""
            searchOpen = false
            sessionClient.browsePc(listing.root, entry.relativePath)
            return
        }
        val mime = when (entry.category) {
            "Videos" -> "video/*"
            "Audio" -> "audio/*"
            "Photos" -> "image/*"
            "Docs" -> when {
                entry.name.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
                entry.name.endsWith(".txt", ignoreCase = true) -> "text/plain"
                else -> "*/*"
            }
            "APKs" -> "application/vnd.android.package-archive"
            else -> "*/*"
        }
        android.widget.Toast.makeText(context, "Opening ${entry.name}...", android.widget.Toast.LENGTH_SHORT).show()
        val rootCopy = listing.root
        val relCopy = entry.relativePath
        val safeName = entry.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        Thread {
            val dir = java.io.File(context.cacheDir, "preview")
            val dest = java.io.File(dir, safeName)
            val ok = sessionClient.downloadPcFile(rootCopy, relCopy, dest)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!ok) {
                    android.widget.Toast.makeText(context, "Failed to open ${entry.name}", android.widget.Toast.LENGTH_SHORT).show()
                    return@post
                }
                try {
                    val contentUri = androidx.core.content.FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        dest
                    )
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(contentUri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Open ${entry.name}"))
                } catch (_: Exception) {
                    android.widget.Toast.makeText(context, "No app found to open ${entry.name}", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    BackHandler(enabled = true) {
        when {
            searchOpen -> {
                searchOpen = false
                searchQuery = ""
            }
            listing.path.isNotEmpty() -> {
                val parent = listing.path.trimEnd('/').substringBeforeLast('/', "")
                sessionClient.browsePc(listing.root, parent)
            }
            onClose != null -> onClose()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onClose != null) {
                TextButton(onClick = onClose) {
                    Icon(RemoteIcons.Back, contentDescription = "Back", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp))
                }
            }
            Text(
                text = listing.root,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f).padding(start = 4.dp)
            )
            androidx.compose.material3.IconButton(onClick = { searchOpen = !searchOpen }) {
                Icon(
                    imageVector = ActionIcons.Search,
                    contentDescription = "Search",
                    tint = if (searchOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(21.dp)
                )
            }
            TextButton(onClick = { viewMode = if (viewMode == "Grid") "List" else "Grid" }) {
                Text(if (viewMode == "Grid") "List" else "Grid", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            TextButton(onClick = { sortBy = when (sortBy) { "Name" -> "Size"; "Size" -> "Type"; else -> "Name" } }) {
                Text(sortBy, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (searchOpen) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search ${listing.root}...") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        // Underline folder tab strip
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            PC_ROOTS.forEach { root ->
                val active = listing.root == root
                Column(
                    modifier = Modifier.clickable {
                        searchQuery = ""
                        searchOpen = false
                        if (isConnected) sessionClient.browsePc(root, "")
                    }.padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = root,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .height(2.5.dp)
                            .width(36.dp)
                            .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background)
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                onClick = onSendFilesClick
            ) {
                Icon(ActionIcons.Media, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Media")
            }
            OutlinedButton(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                onClick = onSendAnyFilesClick
            ) {
                Icon(ActionIcons.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Files")
            }
        }

        snapshot.uploadProgress?.let { frac ->
            androidx.compose.material3.LinearProgressIndicator(
                progress = { frac.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            )
            TextButton(onClick = { sessionClient.cancelUploadQueue() }, modifier = Modifier.padding(horizontal = 12.dp)) {
                Text("Cancel Queue")
            }
        }
        snapshot.fileTransferStatus?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        }

        if (listing.path.isNotBlank() && isConnected) {
            TextButton(
                onClick = {
                    val parent = listing.path.substringBeforeLast('/', missingDelimiterValue = "")
                    sessionClient.browsePc(listing.root, parent)
                },
                modifier = Modifier.padding(horizontal = 12.dp)
            ) { Text("Back to parent folder") }
        }

        if (!isConnected) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Connect to your Windows PC to browse files.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No files in this folder.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (viewMode == "Grid") {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp)
            ) {
                items(filtered, key = { it.relativePath }) { entry ->
                    RemoteGridTile(sessionClient, listing.root, entry) { openEntry(entry) }
                }
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.relativePath }) { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { openEntry(entry) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RemoteThumbBox(sessionClient, listing.root, entry, modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (entry.isDirectory) "Folder" else "${entry.category} • ${FileOrganizer.formatBytes(entry.sizeBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun RemoteGridTile(
    sessionClient: MovoDeskSessionClient,
    root: String,
    entry: MovoDeskSessionClient.PcFileEntry,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
    ) {
        if (entry.isDirectory) {
            Column(
                modifier = Modifier.fillMaxSize().padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(FolderVectorIcon, contentDescription = "Folder", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else if (entry.category == "Photos" || entry.category == "Videos") {
            RemoteThumbBox(sessionClient, root, entry, modifier = Modifier.fillMaxSize())
            if (entry.category == "Videos") {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .align(Alignment.Center),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(PlayTriangleIcon, contentDescription = "Play video", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                Text(
                    text = FileOrganizer.formatBytes(entry.sizeBytes),
                    fontSize = 9.sp,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .background(Color.Black.copy(alpha = 0.58f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
            // Subtle bottom gradient scrim with 1-line filename
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))))
                    .padding(horizontal = 6.dp, vertical = 5.dp)
            ) {
                Text(
                    text = entry.name,
                    fontSize = 9.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(entry.category.take(3).uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text(entry.name, fontSize = 9.sp, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(FileOrganizer.formatBytes(entry.sizeBytes), fontSize = 8.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun RemoteThumbBox(
    sessionClient: MovoDeskSessionClient,
    root: String,
    entry: MovoDeskSessionClient.PcFileEntry,
    modifier: Modifier = Modifier
) {
    val canThumb = !entry.isDirectory && (entry.category == "Photos" || entry.category == "Videos")
    val cacheKey = "$root/${entry.relativePath}"
    val bitmap by produceState<Bitmap?>(initialValue = if (canThumb) thumbCache.get(cacheKey) else null, cacheKey) {
        if (canThumb && value == null) {
            val loaded = withContext(Dispatchers.IO) {
                val bytes = sessionClient.fetchPcThumbnailBytes(root, entry.relativePath, 320)
                if (bytes != null && bytes.isNotEmpty()) {
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also {
                        thumbCache.put(cacheKey, it)
                    }
                } else null
            }
            value = loaded
        }
    }

    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = entry.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (entry.isDirectory) {
            Icon(FolderVectorIcon, contentDescription = "Folder", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        } else {
            Text(entry.category.take(3).uppercase(), fontSize = 9.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}
