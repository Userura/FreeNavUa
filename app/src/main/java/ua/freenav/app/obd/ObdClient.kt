package ua.freenav.app.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

data class ObdDevice(val name: String, val address: String)

data class ObdState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val deviceName: String = "",
    val speedKmh: Int? = null,
    val rpm: Int? = null,
    val coolantC: Int? = null,
    val error: String = ""
)

/** Talks to an ELM327 OBD-II adapter over Bluetooth Classic (SPP). Local only. */
class ObdClient {
    private val _state = MutableStateFlow(ObdState())
    val state: StateFlow<ObdState> = _state.asStateFlow()

    private var job: Job? = null
    @Volatile
    private var socket: BluetoothSocket? = null

    @SuppressLint("MissingPermission")
    fun bondedDevices(): List<ObdDevice> = try {
        BluetoothAdapter.getDefaultAdapter()
            ?.bondedDevices
            ?.map { ObdDevice(it.name ?: it.address, it.address) }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    fun hasBluetooth(): Boolean = BluetoothAdapter.getDefaultAdapter() != null

    /** The UI asks for BLUETOOTH_CONNECT first; a denied permission is caught below. */
    @SuppressLint("MissingPermission")
    fun connect(address: String, scope: CoroutineScope) {
        disconnect()
        _state.value = ObdState(connecting = true)
        job = scope.launch(Dispatchers.IO) {
            var sock: BluetoothSocket? = null
            try {
                val adapter = BluetoothAdapter.getDefaultAdapter()
                    ?: throw IllegalStateException("Bluetooth недоступний")
                val device = adapter.getRemoteDevice(address)
                val name = device.name ?: address
                sock = device.createRfcommSocketToServiceRecord(SPP_UUID)
                socket = sock
                sock.connect()
                val input = sock.inputStream
                val output = sock.outputStream
                _state.value = ObdState(connected = true, deviceName = name)
                for (cmd in Elm327.INIT_COMMANDS) query(input, output, cmd)
                while (isActive) {
                    val speed = Elm327.parseSpeed(query(input, output, Elm327.CMD_SPEED))
                    val rpm = Elm327.parseRpm(query(input, output, Elm327.CMD_RPM))
                    val coolant = Elm327.parseCoolantC(query(input, output, Elm327.CMD_COOLANT))
                    _state.value = _state.value.copy(
                        speedKmh = speed ?: _state.value.speedKmh,
                        rpm = rpm ?: _state.value.rpm,
                        coolantC = coolant ?: _state.value.coolantC
                    )
                    Thread.sleep(POLL_MS)
                }
            } catch (e: Exception) {
                if (isActive) {
                    _state.value = ObdState(
                        error = if (e is SecurityException) "Немає дозволу на Bluetooth" else (e.message ?: "адаптер не відповідає")
                    )
                }
            } finally {
                runCatching { sock?.close() }
                // A newer connect() may already own the field.
                if (socket === sock) socket = null
            }
        }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        val sock = socket
        socket = null
        runCatching { sock?.close() }
        _state.value = ObdState()
    }

    private fun query(input: InputStream, output: OutputStream, cmd: String): String {
        output.write((cmd + "\r").toByteArray())
        output.flush()
        return readUntilPrompt(input)
    }

    /** ELM327 ends every reply with '>'. Stops on timeout or a full buffer. */
    private fun readUntilPrompt(input: InputStream): String {
        val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + READ_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && sb.length < 512) {
            if (input.available() > 0) {
                val b = input.read()
                if (b < 0) break
                val c = b.toChar()
                if (c == '>') break
                sb.append(c)
            } else {
                Thread.sleep(10)
            }
        }
        return sb.toString()
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val POLL_MS = 500L
        private const val READ_TIMEOUT_MS = 1500L
    }
}
