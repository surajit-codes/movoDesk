package com.movodesk.platform.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.movodesk.domain.TvHidKeyMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Serverless native Bluetooth HID service (Android 9+ BluetoothHidDevice API).
 * Registers this phone as a composite HID device:
 * - Report ID 1: Mouse (buttons, dx, dy, wheel)
 * - Report ID 2: Keyboard (arrows, Enter, Escape, Backspace, digits)
 * - Report ID 3: Consumer Control (TV Remote: Home, Back, Volume +/-, Mute, Play/Pause, Next/Prev)
 * Works directly with Smart TVs (Android TV / Google TV), PCs, Macs, and Linux with ZERO companion app.
 */
@SuppressLint("MissingPermission")
class BtHidController(private val context: Context) {
    private val _status = MutableStateFlow("BT HID: Off")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow<String?>(null)
    val connectedDeviceName: StateFlow<String?> = _connectedDeviceName.asStateFlow()

    private val _isConnectedFlow = MutableStateFlow(false)
    val isConnectedFlow: StateFlow<Boolean> = _isConnectedFlow.asStateFlow()

    private var hidDevice: BluetoothHidDevice? = null
    private var hostDevice: BluetoothDevice? = null
    private val executor = Executors.newSingleThreadExecutor()

    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    val isConnected: Boolean
        get() = hostDevice != null && hidDevice != null

    fun start() {
        if (!isSupported) {
            _status.value = "BT HID requires Android 9+"
            return
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            _status.value = "Enable Bluetooth first"
            return
        }

        _status.value = "BT HID: Registering..."
        adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val hid = proxy as BluetoothHidDevice
                hidDevice = hid
                val sdp = BluetoothHidDeviceAppSdpSettings(
                    "MovoDesk TV Remote",
                    "Wireless Mouse, Keyboard & TV Remote",
                    "MovoDesk",
                    BluetoothHidDevice.SUBCLASS1_COMBO,
                    COMBO_HID_DESCRIPTOR
                )
                hid.registerApp(sdp, null, null, executor, object : BluetoothHidDevice.Callback() {
                    override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                        _status.value = if (registered) {
                            "BT HID: Ready (pair from TV / PC / Mac Bluetooth)"
                        } else {
                            "BT HID: Unregistered"
                        }
                        if (registered && pluggedDevice != null) {
                            hostDevice = pluggedDevice
                            _connectedDeviceName.value = pluggedDevice.name ?: pluggedDevice.address
                            _isConnectedFlow.value = true
                        }
                    }

                    override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
                        when (state) {
                            BluetoothProfile.STATE_CONNECTED -> {
                                hostDevice = device
                                _connectedDeviceName.value = device.name ?: device.address
                                _isConnectedFlow.value = true
                                _status.value = "BT HID: Connected to ${device.name ?: device.address}"
                            }
                            BluetoothProfile.STATE_DISCONNECTED -> {
                                if (hostDevice?.address == device.address) {
                                    hostDevice = null
                                    _connectedDeviceName.value = null
                                    _isConnectedFlow.value = false
                                }
                                _status.value = "BT HID: Disconnected"
                            }
                        }
                    }
                })
            }

            override fun onServiceDisconnected(profile: Int) {
                hidDevice = null
                hostDevice = null
                _connectedDeviceName.value = null
                _isConnectedFlow.value = false
                _status.value = "BT HID: Service disconnected"
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    fun sendMouseReport(buttonsMask: Int, dx: Int, dy: Int, wheel: Int = 0) {
        val hid = hidDevice ?: return
        val host = hostDevice ?: return
        hid.sendReport(
            host,
            REPORT_ID_MOUSE,
            byteArrayOf(
                buttonsMask.toByte(),
                dx.coerceIn(-127, 127).toByte(),
                dy.coerceIn(-127, 127).toByte(),
                wheel.coerceIn(-127, 127).toByte()
            )
        )
    }

    fun sendKeyboardKey(modifierMask: Int, hidUsageCode: Int) {
        val hid = hidDevice ?: return
        val host = hostDevice ?: return
        hid.sendReport(
            host,
            REPORT_ID_KEYBOARD,
            byteArrayOf(modifierMask.toByte(), 0, hidUsageCode.toByte(), 0, 0, 0, 0, 0)
        )
        hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
    }

    /**
     * Sends a simultaneous multi-key keyboard report (up to 6 non-modifier keys + modifier byte)
     * so Gamepad/FPS movement (e.g., W + D + Shift + Space) holds cleanly without auto-release.
     */
    fun sendKeyboardState(modifierMask: Int, heldUsages: Set<Int>) {
        val hid = hidDevice ?: return
        val host = hostDevice ?: return
        val report = ByteArray(8)
        report[0] = modifierMask.toByte()
        var slot = 2
        for (usage in heldUsages) {
            if (slot >= 8) break
            report[slot++] = usage.toByte()
        }
        hid.sendReport(host, REPORT_ID_KEYBOARD, report)
    }

    fun releaseAll() {
        val hid = hidDevice ?: return
        val host = hostDevice ?: return
        hid.sendReport(host, REPORT_ID_KEYBOARD, ByteArray(8))
        hid.sendReport(host, REPORT_ID_MOUSE, ByteArray(4))
        hid.sendReport(host, REPORT_ID_CONSUMER, ByteArray(2))
    }

    fun sendConsumerControl(usage16: Int) {
        val hid = hidDevice ?: return
        val host = hostDevice ?: return
        val lo = (usage16 and 0xFF).toByte()
        val hi = ((usage16 ushr 8) and 0xFF).toByte()
        hid.sendReport(host, REPORT_ID_CONSUMER, byteArrayOf(lo, hi))
        hid.sendReport(host, REPORT_ID_CONSUMER, byteArrayOf(0, 0))
    }

    fun sendTvKey(name: String) {
        when (val action = TvHidKeyMap.resolve(name)) {
            is TvHidKeyMap.HidAction.Keyboard -> sendKeyboardKey(0, action.usageCode)
            is TvHidKeyMap.HidAction.Consumer -> sendConsumerControl(action.usage16)
            null -> {}
        }
    }

    fun typeText(text: String) {
        text.take(200).forEach { ch ->
            com.movodesk.domain.ClipboardValidation.asciiToHidKey(ch)?.let { (mods, usage) ->
                sendKeyboardKey(mods, usage)
                try { Thread.sleep(10L) } catch (_: InterruptedException) {}
            }
        }
    }

    fun stop() {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        hidDevice?.let { hid ->
            try { hid.unregisterApp() } catch (_: Exception) { }
            try { manager?.adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid) } catch (_: Exception) { }
        }
        hidDevice = null
        hostDevice = null
        _connectedDeviceName.value = null
        _isConnectedFlow.value = false
        _status.value = "BT HID: Off"
    }

    companion object {
        private const val REPORT_ID_MOUSE = 1
        private const val REPORT_ID_KEYBOARD = 2
        private const val REPORT_ID_CONSUMER = 3

        // USB HID Consumer Page (0x0C) usage IDs for Smart TV / Media Control
        const val CONSUMER_PLAY_PAUSE = 0x00CD
        const val CONSUMER_NEXT_TRACK = 0x00B5
        const val CONSUMER_PREV_TRACK = 0x00B6
        const val CONSUMER_MUTE = 0x00E2
        const val CONSUMER_VOLUME_UP = 0x00E9
        const val CONSUMER_VOLUME_DOWN = 0x00EA
        const val CONSUMER_AC_HOME = 0x0223
        const val CONSUMER_AC_BACK = 0x0224

        // Composite USB-HID Descriptor: Mouse (ID 1) + Keyboard (ID 2) + Consumer Control (ID 3)
        private val COMBO_HID_DESCRIPTOR = byteArrayOf(
            // Mouse (ID 1)
            0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01, 0x85.toByte(), REPORT_ID_MOUSE.toByte(),
            0x09, 0x01, 0xA1.toByte(), 0x00, 0x05, 0x09, 0x19, 0x01, 0x29, 0x03,
            0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03, 0x75, 0x01, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x01,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38,
            0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x03, 0x81.toByte(), 0x06,
            0xC0.toByte(), 0xC0.toByte(),
            // Keyboard (ID 2)
            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01, 0x85.toByte(), REPORT_ID_KEYBOARD.toByte(),
            0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(),
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x01,
            0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81.toByte(), 0x00,
            0xC0.toByte(),
            // Consumer Control — 16-bit usage (ID 3) for TV Remote / Media / Volume
            0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01, 0x85.toByte(), REPORT_ID_CONSUMER.toByte(),
            0x15, 0x00, 0x26, 0xFF.toByte(), 0x03, 0x19, 0x00, 0x2A, 0xFF.toByte(), 0x03,
            0x75, 0x10, 0x95.toByte(), 0x01, 0x81.toByte(), 0x00,
            0xC0.toByte()
        )
    }
}
