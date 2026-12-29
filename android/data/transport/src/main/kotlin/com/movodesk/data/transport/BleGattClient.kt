package com.movodesk.data.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import com.movodesk.domain.CryptoTranscripts
import com.movodesk.protocol.BinaryFrame
import com.movodesk.protocol.BinaryFrameCodec
import com.movodesk.protocol.BleChunkCodec
import com.movodesk.protocol.BleConstants
import com.movodesk.protocol.BleSessionCrypto
import com.movodesk.protocol.ControlEnvelope
import com.movodesk.protocol.ControlEnvelopeCodec
import com.movodesk.protocol.ProtocolConstants
import com.movodesk.protocol.TranscriptBuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.UUID

/**
 * Secondary BLE GATT client (ADR-002) with mandatory application-level AEAD:
 * - In-RAM ephemeral ECDH P-256 (standard JCA, minSdk 26 compatible).
 * - Signed by Android Keystore ECDSA P-256 identity key.
 * - Chunked handshake JSON (ble.hello / ble.hello_ack / ble.confirm) + encrypted chunking fallback if MTU < 33.
 * - Adaptive pointer-rate throttling based on negotiated MTU.
 */
@SuppressLint("MissingPermission")
class BleGattClient(
    private val context: Context,
    private val deviceId: String,
    private val signTranscriptP1363: (ByteArray) -> ByteArray
) {
    private val _status = MutableStateFlow("BLE Idle")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _authenticated = MutableStateFlow(false)
    val authenticated: StateFlow<Boolean> = _authenticated.asStateFlow()

    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val random = SecureRandom()
    private val controlReassembler = BleChunkCodec.Reassembler()

    private var gatt: BluetoothGatt? = null
    private var controlRx: BluetoothGattCharacteristic? = null
    private var controlTx: BluetoothGattCharacteristic? = null
    private var fastInputRx: BluetoothGattCharacteristic? = null
    private var negotiatedMtu = BleConstants.MINIMUM_ATT_MTU
    private var sessionCrypto: BleSessionCrypto? = null
    private var clientEphemeralKp: java.security.KeyPair? = null
    private var clientNonce: ByteArray? = null
    private var outboundControlSeq: UInt = 0u
    private var fastPathSeq: UShort = 0u
    private var lastFastSendMs = 0L

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var activeScanCallback: ScanCallback? = null
    private var scanTimeoutRunnable: Runnable? = null
    private val writeQueue = ArrayDeque<PendingWrite>()
    private var writeInFlight = false

    private data class PendingWrite(
        val characteristic: BluetoothGattCharacteristic,
        val chunk: ByteArray,
        val writeType: Int
    )

    fun scanAndConnect() {
        stopScan()
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bm.adapter
        if (adapter == null || !adapter.isEnabled) {
            _status.value = "Bluetooth is OFF — turn it ON first"
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            _status.value = "BLE scanner unavailable"
            return
        }

        _status.value = "Scanning for MovoDesk BLE host..."
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val targetUuid = ParcelUuid(BleConstants.SERVICE_UUID)

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val uuids = result.scanRecord?.serviceUuids
                if (uuids != null && uuids.contains(targetUuid)) {
                    stopScan()
                    _status.value = "Found host (RSSI ${result.rssi}) — connecting..."
                    connect(result.device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                stopScan()
                _status.value = "BLE scan failed (code $errorCode)"
            }
        }
        activeScanCallback = callback
        try {
            // Unfiltered scan checks serviceUuids in callback because some Windows Realtek/Intel adapters
            // put the 128-bit UUID in the scan response instead of the primary advertisement packet.
            scanner.startScan(null, settings, callback)
            val timeout = Runnable {
                if (activeScanCallback === callback) {
                    stopScan()
                    _status.value = "No MovoDesk BLE host found — click Start BLE on PC & retry"
                }
            }
            scanTimeoutRunnable = timeout
            mainHandler.postDelayed(timeout, 10_000L)
        } catch (ex: Exception) {
            stopScan()
            _status.value = "BLE scan error: ${ex.message}"
        }
    }

    private fun stopScan() {
        scanTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        scanTimeoutRunnable = null
        val cb = activeScanCallback ?: return
        activeScanCallback = null
        try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            bm.adapter?.bluetoothLeScanner?.stopScan(cb)
        } catch (_: Exception) { }
    }

    fun disconnect() {
        stopScan()
        _authenticated.value = false
        synchronized(writeQueue) {
            writeQueue.clear()
            writeInFlight = false
        }
        sessionCrypto?.close()
        sessionCrypto = null
        clientEphemeralKp = null
        clientNonce = null
        controlReassembler.reset()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        controlRx = null
        controlTx = null
        fastInputRx = null
        _status.value = "BLE Disconnected"
    }

    fun sendFastFrameEncrypted(buildFrame: (UShort) -> BinaryFrame): Boolean {
        val crypto = sessionCrypto ?: return false
        val rx = fastInputRx ?: return false
        val g = gatt ?: return false
        if (!_authenticated.value) return false

        // Adaptive pointer-rate throttle (~80 Hz when MTU >= 64, ~45 Hz at minimum MTU).
        val minIntervalMs = if (negotiatedMtu >= 64) 12L else 22L
        val now = SystemClock.elapsedRealtime()
        if (now - lastFastSendMs < minIntervalMs) return false
        lastFastSendMs = now

        val seq = fastPathSeq
        fastPathSeq = (fastPathSeq + 1u).toUShort()
        val plaintext = BinaryFrameCodec.encode(buildFrame(seq))
        val encrypted = crypto.encrypt(BleConstants.HEADER_FAST_INPUT, plaintext)
        writeChunked(g, rx, encrypted, noResponse = true)
        return true
    }

    fun sendControlEncrypted(type: String, payload: JsonObject) {
        val crypto = sessionCrypto ?: return
        val rx = controlRx ?: return
        val g = gatt ?: return
        if (!_authenticated.value) return

        val env = ControlEnvelope(
            version = ProtocolConstants.MAJOR_VERSION,
            type = type,
            id = "ble-${++outboundControlSeq}",
            sequence = outboundControlSeq,
            timestampMs = System.currentTimeMillis(),
            payload = payload
        )
        val encrypted = crypto.encrypt(BleConstants.HEADER_CONTROL, ControlEnvelopeCodec.encode(env).encodeToByteArray())
        writeChunked(g, rx, encrypted, noResponse = false)
    }

    private fun connect(device: BluetoothDevice) {
        disconnect()
        gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    _status.value = "Connected — negotiating MTU..."
                    g.requestMtu(BleConstants.TARGET_ATT_MTU)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    disconnect()
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS) mtu else BleConstants.MINIMUM_ATT_MTU
                _status.value = "MTU $negotiatedMtu — discovering GATT..."
                g.discoverServices()
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val svc = g.getService(BleConstants.SERVICE_UUID)
                controlRx = svc?.getCharacteristic(BleConstants.CONTROL_RX_UUID)
                controlTx = svc?.getCharacteristic(BleConstants.CONTROL_TX_UUID)
                fastInputRx = svc?.getCharacteristic(BleConstants.FAST_INPUT_RX_UUID)
                val tx = controlTx ?: run {
                    _status.value = "MovoDesk GATT characteristics missing"
                    return
                }
                g.setCharacteristicNotification(tx, true)
                val cccd = tx.getDescriptor(cccdUuid)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(cccd)
                    }
                }
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    _status.value = "BLE CCCD subscribe failed ($status)"
                    return
                }
                sendBleHello()
            }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                synchronized(writeQueue) {
                    writeInFlight = false
                }
                drainWriteQueue(g)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                handleControlTxChunk(c.value ?: return)
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
                handleControlTxChunk(value)
            }
        }, BluetoothDevice.TRANSPORT_LE)
    }

    private fun sendBleHello() {
        val rx = controlRx ?: return
        val g = gatt ?: return
        val kp = BleSessionCrypto.generateEphemeralEcdhKeyPair()
        val nonce = ByteArray(32).also { random.nextBytes(it) }
        val ephSpki = kp.public.encoded
        clientEphemeralKp = kp
        clientNonce = nonce

        val transcript = TranscriptBuilder()
            .appendUtf8("MovoDesk-BLE-Hello-v1")
            .appendUtf8(deviceId)
            .appendBytes(ephSpki)
            .appendBytes(nonce)
            .build()
        val sigP1363 = signTranscriptP1363(transcript)

        val env = ControlEnvelope(
            version = ProtocolConstants.MAJOR_VERSION,
            type = "ble.hello",
            id = "ble-hello",
            sequence = ++outboundControlSeq,
            timestampMs = System.currentTimeMillis(),
            payload = buildJsonObject {
                put("deviceId", deviceId)
                put("ephPubSpki", CryptoTranscripts.toBase64Url(ephSpki))
                put("nonce", CryptoTranscripts.toBase64Url(nonce))
                put("signature", CryptoTranscripts.toBase64Url(sigP1363))
            }
        )
        _status.value = "Sending BLE handshake (MTU $negotiatedMtu)..."
        writeChunked(g, rx, ControlEnvelopeCodec.encode(env).encodeToByteArray(), noResponse = false)
    }

    private fun handleControlTxChunk(chunk: ByteArray) {
        val full = try {
            controlReassembler.feed(chunk)
        } catch (ex: Exception) {
            _status.value = "BLE chunk error: ${ex.message}"
            disconnect()
            return
        } ?: return

        val crypto = sessionCrypto
        if (crypto == null) {
            handleBleHelloAck(full)
        } else {
            val decrypted = try {
                crypto.decryptAndCheckReplay(full)
            } catch (_: Exception) {
                disconnect()
                return
            } ?: return
            if (decrypted.first == BleConstants.HEADER_CONTROL) {
                // Authenticated host notifications handled here.
                _status.value = "BLE Connected & Encrypted (MTU $negotiatedMtu)"
            }
        }
    }

    private fun handleBleHelloAck(rawJsonBytes: ByteArray) {
        val env = ControlEnvelopeCodec.decode(rawJsonBytes.decodeToString())
        if (env.type != "ble.hello_ack") return
        val kp = clientEphemeralKp ?: return
        val cNonce = clientNonce ?: return

        val hostEphSpki = CryptoTranscripts.fromBase64Url(env.payload["ephPubSpki"]!!.jsonPrimitive.content)
        val hostNonce = CryptoTranscripts.fromBase64Url(env.payload["nonce"]!!.jsonPrimitive.content)

        val hostPub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(hostEphSpki))
        val shared = BleSessionCrypto.computeEcdhSharedSecret(kp.private, hostPub)
        val derived = BleSessionCrypto.derive(shared, cNonce, hostNonce, isHost = false)
        shared.fill(0)

        sessionCrypto = derived
        fastPathSeq = 0u
        _authenticated.value = true

        // Unified handshake confirmation message: ble.confirm (encrypted under K_c2h).
        sendControlEncrypted(BleConstants.CONFIRM_MESSAGE_TYPE, buildJsonObject { })
        _status.value = "BLE Authenticated (AES-256-GCM, MTU $negotiatedMtu)"
    }

    private fun writeChunked(
        g: BluetoothGatt,
        char: BluetoothGattCharacteristic,
        payload: ByteArray,
        noResponse: Boolean
    ) {
        val writeType = if (noResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        val chunks = BleChunkCodec.split(payload, negotiatedMtu)
        synchronized(writeQueue) {
            for (chunk in chunks) {
                writeQueue.addLast(PendingWrite(char, chunk, writeType))
            }
        }
        drainWriteQueue(g)
    }

    private fun drainWriteQueue(g: BluetoothGatt) {
        val next = synchronized(writeQueue) {
            if (writeInFlight || writeQueue.isEmpty()) return
            writeInFlight = true
            writeQueue.removeFirst()
        }
        val started = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(next.characteristic, next.chunk, next.writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            next.characteristic.writeType = next.writeType
            @Suppress("DEPRECATION")
            next.characteristic.value = next.chunk
            @Suppress("DEPRECATION")
            g.writeCharacteristic(next.characteristic)
        }
        if (!started) {
            synchronized(writeQueue) {
                writeInFlight = false
            }
        }
    }
}
