package com.movodesk.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.movodesk.data.transport.MdnsDiscoveryClient
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.PairedHost
import com.movodesk.domain.PairingUriParser
import com.movodesk.platform.android.AndroidKeystoreIdentity
import com.movodesk.platform.android.PairedHostStore

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val identity = AndroidKeystoreIdentity(this)
        val hostStore = PairedHostStore(this)
        val mdns = MdnsDiscoveryClient(this)

        setContent {
            var pairedHosts by remember { mutableStateOf(hostStore.listHosts()) }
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

            DisposableEffect(Unit) {
                mdns.start()
                onDispose {
                    mdns.stop()
                    sessionClient.disconnect()
                }
            }

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MovoDeskM2Screen(
                        deviceName = identity.deviceName,
                        deviceId = identity.deviceId,
                        sessionClient = sessionClient,
                        mdns = mdns,
                        pairedHosts = pairedHosts,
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
private fun MovoDeskM2Screen(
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
        Text("MovoDesk", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Milestone 2 — Wi-Fi WebSocket (wss://) & Secure Pairing",
            style = MaterialTheme.typography.bodySmall
        )
        Text("This device: $deviceName ($deviceId)", style = MaterialTheme.typography.labelSmall)

        // Connection status card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Connection Status", fontWeight = FontWeight.SemiBold)
                Text("State: ${snapshot.state}")
                Text("Transport: ${snapshot.transportLabel}")
                Text("RTT: ${snapshot.lastRttMs?.let { "$it ms" } ?: "—"}")
                Text(snapshot.statusMessage, style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(onClick = { sessionClient.disconnect() }) {
                    Text("Disconnect")
                }
            }
        }

        // SAS verification prompt
        snapshot.pendingSasCode?.let { sas ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Verify 6-Digit SAS Code", fontWeight = FontWeight.SemiBold)
                    Text(sas, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Confirm this code matches the code shown on your Windows PC before approving.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sessionClient.confirmSasMatch() }) {
                            Text("Codes Match")
                        }
                        OutlinedButton(onClick = { sessionClient.disconnect() }) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }

        // QR Pairing URI entry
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
                        val payload = PairingUriParser.parse(qrUriInput)
                        sessionClient.connectQrPairing(payload)
                    } catch (ex: Exception) {
                        localError = ex.message
                    }
                }) {
                    Text("Pair with QR URI")
                }
                localError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }

        // Manual SAS Pairing
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Manual IP Pairing (SAS Numeric Comparison)", fontWeight = FontWeight.SemiBold)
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

        // Discovered hosts (mDNS)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Discovered Hosts (mDNS)", fontWeight = FontWeight.SemiBold)
                if (discovered.isEmpty()) {
                    Text("Searching for _movodesk._tcp...", style = MaterialTheme.typography.bodySmall)
                } else {
                    discovered.forEach { host ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("${host.serviceName} (${host.hostAddress}:${host.port})")
                            OutlinedButton(onClick = {
                                manualEndpoint = "${host.hostAddress}:${host.port}"
                                sessionClient.connectManualSasPairing(manualEndpoint)
                            }) {
                                Text("Pair")
                            }
                        }
                    }
                }
            }
        }

        // Paired hosts list
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Paired PCs", fontWeight = FontWeight.SemiBold)
                if (pairedHosts.isEmpty()) {
                    Text("No paired PCs yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    pairedHosts.forEach { host ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(host.hostName, fontWeight = FontWeight.SemiBold)
                                Text(host.endpoint, style = MaterialTheme.typography.labelSmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { sessionClient.connectPairedHost(host) }) {
                                    Text("Connect")
                                }
                                OutlinedButton(onClick = { onRemoveHost(host.hostId) }) {
                                    Text("Forget")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
