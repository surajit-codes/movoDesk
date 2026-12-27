package com.movodesk.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.movodesk.data.transport.BleGattClient
import com.movodesk.data.transport.MdnsDiscoveryClient
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.PairedHost
import com.movodesk.domain.PairingUriParser
import com.movodesk.domain.SessionState
import com.movodesk.platform.android.AndroidKeystoreIdentity
import com.movodesk.platform.android.PairedHostStore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val identity = AndroidKeystoreIdentity(this)
        val hostStore = PairedHostStore(this)
        val mdns = MdnsDiscoveryClient(this)
        val bleClient = BleGattClient(
            context = this,
            deviceId = identity.deviceId,
            signTranscriptP1363 = { transcript -> identity.signTranscriptP1363(transcript) }
        )
        val prefs = getSharedPreferences("movodesk_ui_prefs", MODE_PRIVATE)

        setContent {
            var pairedHosts by remember { mutableStateOf(hostStore.listHosts()) }
            var showOnboarding by remember { mutableStateOf(!prefs.getBoolean("onboarding_done", false)) }
            var darkTheme by remember { mutableStateOf(prefs.getBoolean("dark_theme", false)) }
            var useBleTransport by remember { mutableStateOf(false) }
            val sessionClient = remember {
                MovoDeskSessionClient(
                    deviceId = identity.deviceId,
                    deviceName = identity.deviceName,
                    publicKeySpkiBase64Url = identity.publicKeySpkiBase64Url(),
                    publicKeySpkiBytes = identity.publicKeySpkiBytes(),
                    signTranscriptP1363 = { transcript -> identity.signTranscriptP1363(transcript) },
                    onHostPaired = { host ->
                        hostStore.saveHost(host)
                        pairedHosts = hostStore.listHosts()
                    }
                )
            }

            val blePermLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) { perms ->
                if (perms.values.all { it }) {
                    useBleTransport = true
                    sessionClient.disconnect()
                    bleClient.scanAndConnect()
                }
            }

            DisposableEffect(Unit) {
                mdns.start()
                onDispose {
                    mdns.stop()
                    bleClient.disconnect()
                    sessionClient.disconnect()
                }
            }

            MovoDeskTheme(darkTheme = darkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MovoDeskAppShell(
                        deviceName = identity.deviceName,
                        deviceId = identity.deviceId,
                        sessionClient = sessionClient,
                        bleClient = bleClient,
                        useBleTransport = useBleTransport,
                        onSelectBleTransport = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                blePermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.BLUETOOTH_SCAN,
                                        Manifest.permission.BLUETOOTH_CONNECT
                                    )
                                )
                            } else {
                                useBleTransport = true
                                sessionClient.disconnect()
                                bleClient.scanAndConnect()
                            }
                        },
                        onSelectWifiTransport = {
                            useBleTransport = false
                            bleClient.disconnect()
                        },
                        mdns = mdns,
                        pairedHosts = pairedHosts,
                        darkTheme = darkTheme,
                        onToggleTheme = {
                            darkTheme = !darkTheme
                            prefs.edit().putBoolean("dark_theme", darkTheme).apply()
                        },
                        showOnboarding = showOnboarding,
                        onDismissOnboarding = {
                            showOnboarding = false
                            prefs.edit().putBoolean("onboarding_done", true).apply()
                        },
                        onRemoveHost = { hostId ->
                            hostStore.removeHost(hostId)
                            pairedHosts = hostStore.listHosts()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun MovoDeskAppShell(
    deviceName: String,
    deviceId: String,
    sessionClient: MovoDeskSessionClient,
    bleClient: BleGattClient,
    useBleTransport: Boolean,
    onSelectBleTransport: () -> Unit,
    onSelectWifiTransport: () -> Unit,
    mdns: MdnsDiscoveryClient,
    pairedHosts: List<PairedHost>,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    showOnboarding: Boolean,
    onDismissOnboarding: () -> Unit,
    onRemoveHost: (String) -> Unit
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val bleStatus by bleClient.status.collectAsState()
    val tabs = listOf("Connect", "Trackpad", "Air", "Keys", "Remote")
    var selectedTab by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Persistent connection banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (snapshot.state == SessionState.AUTHENTICATED)
                        MaterialTheme.colorScheme.primaryContainer
                    else
                        MaterialTheme.colorScheme.surfaceVariant
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = if (useBleTransport) "MovoDesk • BLE" else "MovoDesk • ${snapshot.state}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (useBleTransport)
                        bleStatus
                    else
                        "${snapshot.transportLabel} • RTT: ${snapshot.lastRttMs?.let { "$it ms" } ?: "—"}",
                    style = MaterialTheme.typography.labelSmall
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = if (useBleTransport) onSelectWifiTransport else onSelectBleTransport) {
                    Text(if (useBleTransport) "Wi-Fi" else "BLE")
                }
                TextButton(onClick = onToggleTheme) {
                    Text(if (darkTheme) "Light" else "Dark")
                }
                if (snapshot.state != SessionState.CLOSED) {
                    TextButton(onClick = { sessionClient.disconnect() }) { Text("Disconnect") }
                }
            }
        }

        if (showOnboarding) {
            Card(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Local Wi-Fi Control (No Cloud)", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Connect phone and PC to the same Private Wi-Fi network. Internet/multicast permissions are used solely for local discovery and encrypted wss:// pairing. BLE is deferred pending hardware spike.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    TextButton(onClick = onDismissOnboarding) { Text("Got it") }
                }
            }
        }

        // Warning banner for UIPI_BLOCKED / SESSION_BUSY
        snapshot.warningCode?.let { code ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (code == "UIPI_BLOCKED")
                        "Foreground window is elevated (UIPI blocked)"
                    else
                        snapshot.statusMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                TextButton(onClick = { sessionClient.clearWarning() }) { Text("Dismiss") }
            }
        }

        TabRow(selectedTabIndex = selectedTab) {
            tabs.forEachIndexed { idx, title ->
                Tab(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    text = { Text(title) }
                )
            }
        }

        when (selectedTab) {
            0 -> ConnectScreen(deviceName, deviceId, sessionClient, mdns, pairedHosts, onRemoveHost)
            1 -> TrackpadScreen(sessionClient)
            2 -> AirMouseScreen(sessionClient)
            3 -> KeyboardScreen(sessionClient)
            4 -> RemoteScreen(sessionClient)
        }
    }
}

@Composable
private fun ConnectScreen(
    deviceName: String,
    deviceId: String,
    sessionClient: MovoDeskSessionClient,
    mdns: MdnsDiscoveryClient,
    pairedHosts: List<PairedHost>,
    onRemoveHost: (String) -> Unit
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val discovered by mdns.hosts.collectAsState()
    var qrUriInput by remember { mutableStateOf("") }
    var manualEndpoint by remember { mutableStateOf("192.168.1.100:47650") }
    var localError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("This device: $deviceName ($deviceId)", style = MaterialTheme.typography.labelSmall)
        Text(snapshot.statusMessage, style = MaterialTheme.typography.bodySmall)

        snapshot.pendingSasCode?.let { sas ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Verify 6-Digit SAS Code", fontWeight = FontWeight.SemiBold)
                    Text(sas, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("Confirm this code matches your Windows PC.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sessionClient.confirmSasMatch() }) { Text("Codes Match") }
                        OutlinedButton(onClick = { sessionClient.disconnect() }) { Text("Cancel") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("QR Pairing (Paste URI)", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = qrUriInput,
                    onValueChange = {
                        qrUriInput = it
                        localError = null
                    },
                    label = { Text("movodesk://pair?v=1&...") },
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = {
                    try {
                        sessionClient.connectQrPairing(PairingUriParser.parse(qrUriInput))
                    } catch (ex: Exception) {
                        localError = ex.message
                    }
                }) { Text("Pair with QR URI") }
                localError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Manual IP Pairing (SAS)", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = manualEndpoint,
                    onValueChange = { manualEndpoint = it },
                    label = { Text("Host IP:Port") },
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = { sessionClient.connectManualSasPairing(manualEndpoint.trim()) }) {
                    Text("Start SAS Pairing")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Discovered Hosts (mDNS)", fontWeight = FontWeight.SemiBold)
                if (discovered.isEmpty()) {
                    Text("Searching for _movodesk._tcp...", style = MaterialTheme.typography.bodySmall)
                } else {
                    discovered.forEach { host ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${host.serviceName} (${host.hostAddress}:${host.port})")
                            OutlinedButton(onClick = {
                                manualEndpoint = "${host.hostAddress}:${host.port}"
                                sessionClient.connectManualSasPairing(manualEndpoint)
                            }) { Text("Pair") }
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Paired PCs", fontWeight = FontWeight.SemiBold)
                if (pairedHosts.isEmpty()) {
                    Text("No paired PCs yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    pairedHosts.forEach { host ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(host.hostName, fontWeight = FontWeight.SemiBold)
                                Text(host.endpoint, style = MaterialTheme.typography.labelSmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { sessionClient.connectPairedHost(host) }) { Text("Connect") }
                                OutlinedButton(onClick = { onRemoveHost(host.hostId) }) { Text("Forget") }
                            }
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
