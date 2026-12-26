package com.oficina.patinetetool.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.UUID

/**
 * Dispositivo encontrado no scan BLE.
 */
data class DiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val device: BluetoothDevice
)

/** Uma characteristic descoberta, pronta para ler/escrever/assinar na tela do Explorer. */
data class DiscoveredChar(
    val serviceUuid: UUID,
    val charUuid: UUID,
    val canRead: Boolean,
    val canWrite: Boolean,
    val canWriteNoResponse: Boolean,
    val canNotify: Boolean
)

data class LogEntry(
    val timestampMs: Long,
    val direction: String, // "TX" (enviado) ou "RX" (recebido/notificacao)
    val charUuid: String,
    val hex: String
)

enum class ConnectionState { DISCONNECTED, CONNECTING, DISCOVERING_SERVICES, READY }

/**
 * Motor BLE generico. Nao assume protocolo nenhum: funciona com QUALQUER periferico BLE,
 * porque so faz as operacoes padrao do Bluetooth GATT (scan, connect, discover, read,
 * write, notify). O conhecimento especifico de cada controladora (quais bytes mandar)
 * fica nas classes em protocol/, nao aqui.
 */
class BleManager(private val context: Context) {

    private val adapter: BluetoothAdapter? by lazy {
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
    }

    private var gatt: BluetoothGatt? = null

    // MTU negociado (padrao BLE minimo e 23, 3 bytes sao de cabecalho ATT, entao
    // o espaco util por pacote e mtu-3). Controladoras VESC/Ninebot costumam mandar
    // frames maiores que 20 bytes, entao sem fragmentar a escrita falha silenciosa.
    private var negotiatedMtu: Int = 23
    private var writeQueue = ArrayDeque<ByteArray>()
    private var isWritingQueue = false
    private var queueService: UUID? = null
    private var queueChar: UUID? = null
    private var queueWithResponse: Boolean = true

    private val _scanResults = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val scanResults: StateFlow<List<DiscoveredDevice>> = _scanResults.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _discoveredChars = MutableStateFlow<List<DiscoveredChar>>(emptyList())
    val discoveredChars: StateFlow<List<DiscoveredChar>> = _discoveredChars.asStateFlow()

    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log.asStateFlow()

    /** Callback de alto nivel para quem quiser decodificar notificacoes (ex: protocolo Ninebot). */
    var onNotification: ((UUID, ByteArray) -> Unit)? = null

    fun bluetoothEnabled(): Boolean = adapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        _scanResults.value = emptyList()
        _isScanning.value = true
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        _isScanning.value = false
        try {
            scanner.stopScan(scanCallback)
        } catch (_: Exception) {
            // scanner ja pode ter parado sozinho (timeout do sistema); seguro ignorar
        }
    }

    @SuppressLint("MissingPermission")
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = device.name ?: result.scanRecord?.deviceName ?: "(sem nome)"
            val current = _scanResults.value.toMutableList()
            val idx = current.indexOfFirst { it.address == device.address }
            val entry = DiscoveredDevice(name, device.address, result.rssi, device)
            if (idx >= 0) current[idx] = entry else current.add(entry)
            _scanResults.value = current.sortedByDescending { it.rssi }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        _connectionState.value = ConnectionState.CONNECTING
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _connectionState.value = ConnectionState.DISCONNECTED
        _discoveredChars.value = emptyList()
    }

    @SuppressLint("MissingPermission")
    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    _connectionState.value = ConnectionState.DISCOVERING_SERVICES
                    // Pede um MTU maior antes de descobrir servicos. Se a controladora
                    // recusar (muitas aceitam, algumas ignoram), o codigo de escrita em
                    // write()/writeChunked() ja fragmenta pelo MTU que sobrou (23 de serie).
                    if (!g.requestMtu(185)) {
                        g.discoverServices()
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _discoveredChars.value = emptyList()
                    negotiatedMtu = 23
                    writeQueue.clear()
                    isWritingQueue = false
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                negotiatedMtu = mtu
            }
            g.discoverServices()
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            isWritingQueue = false
            drainQueue()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val chars = mutableListOf<DiscoveredChar>()
            for (service: BluetoothGattService in g.services) {
                for (c: BluetoothGattCharacteristic in service.characteristics) {
                    val props = c.properties
                    chars.add(
                        DiscoveredChar(
                            serviceUuid = service.uuid,
                            charUuid = c.uuid,
                            canRead = props and BluetoothGattCharacteristic.PROPERTY_READ != 0,
                            canWrite = props and BluetoothGattCharacteristic.PROPERTY_WRITE != 0,
                            canWriteNoResponse = props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0,
                            canNotify = props and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                        )
                    )
                }
            }
            _discoveredChars.value = chars
            _connectionState.value = ConnectionState.READY
        }

        // Android 13 (API 33) mudou a assinatura destes callbacks para incluir o
        // ByteArray diretamente. Em celulares mais antigos (muito comuns em oficina),
        // so o metodo "antigo" (sem o parametro value) e chamado pelo sistema, e nele
        // os bytes vem em characteristic.getValue(). Por isso sobrescrevemos os DOIS
        // pares de metodos: se so implementassemos a versao nova, o app simplesmente
        // nao receberia nenhuma leitura/notificacao em Android 12 ou anterior.
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            val value = characteristic.value ?: return
            appendLog("RX", characteristic.uuid, value)
            onNotification?.invoke(characteristic.uuid, value)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            appendLog("RX", characteristic.uuid, value)
            onNotification?.invoke(characteristic.uuid, value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            val value = characteristic.value ?: return
            appendLog("RX", characteristic.uuid, value)
            onNotification?.invoke(characteristic.uuid, value)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            appendLog("RX", characteristic.uuid, value)
            onNotification?.invoke(characteristic.uuid, value)
        }
    }

    private fun appendLog(direction: String, uuid: UUID, bytes: ByteArray) {
        val entry = LogEntry(System.currentTimeMillis(), direction, uuid.toString(), bytes.toHex())
        val current = _log.value.toMutableList()
        current.add(0, entry)
        _log.value = current.take(300) // nao deixa o log crescer sem limite
    }

    fun clearLog() {
        _log.value = emptyList()
    }

    @SuppressLint("MissingPermission")
    fun findCharacteristic(serviceUuid: UUID, charUuid: UUID): BluetoothGattCharacteristic? {
        return gatt?.getService(serviceUuid)?.getCharacteristic(charUuid)
    }

    @SuppressLint("MissingPermission")
    fun read(serviceUuid: UUID, charUuid: UUID): Boolean {
        val c = findCharacteristic(serviceUuid, charUuid) ?: return false
        return gatt?.readCharacteristic(c) ?: false
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun write(serviceUuid: UUID, charUuid: UUID, bytes: ByteArray, withResponse: Boolean = true): Boolean {
        val g = gatt ?: return false
        val c = findCharacteristic(serviceUuid, charUuid) ?: return false
        appendLog("TX", charUuid, bytes)
        val writeType = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        return if (android.os.Build.VERSION.SDK_INT >= 33) {
            val result = g.writeCharacteristic(c, bytes, writeType)
            result == BluetoothGatt.GATT_SUCCESS || result == 0
        } else {
            // API < 33: a API nova (3 parametros) nao existe, precisa setar o campo
            // "value" da characteristic manualmente antes de mandar escrever.
            c.writeType = writeType
            c.value = bytes
            g.writeCharacteristic(c)
        }
    }

    /**
     * Escreve um payload potencialmente maior que o MTU atual, fragmentando em
     * pedacos e enfileirando para enviar um de cada vez (so manda o proximo
     * depois que o anterior for confirmado em onCharacteristicWrite). Use isso
     * para frames de protocolo (VESC/Ninebot); use write() para bytes avulsos
     * do Explorador.
     */
    @SuppressLint("MissingPermission")
    fun writeChunked(serviceUuid: UUID, charUuid: UUID, bytes: ByteArray, withResponse: Boolean = true) {
        if (bytes.isEmpty()) return
        val maxChunk = (negotiatedMtu - 3).coerceIn(20, 180)
        queueService = serviceUuid
        queueChar = charUuid
        queueWithResponse = withResponse
        var offset = 0
        while (offset < bytes.size) {
            val end = (offset + maxChunk).coerceAtMost(bytes.size)
            writeQueue.addLast(bytes.copyOfRange(offset, end))
            offset = end
        }
        if (!isWritingQueue) drainQueue()
    }

    private fun drainQueue() {
        val service = queueService ?: return
        val charId = queueChar ?: return
        val next = writeQueue.pollFirst() ?: run {
            isWritingQueue = false
            return
        }
        isWritingQueue = true
        write(service, charId, next, withResponse = queueWithResponse)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun setNotify(serviceUuid: UUID, charUuid: UUID, enable: Boolean): Boolean {
        val g = gatt ?: return false
        val c = findCharacteristic(serviceUuid, charUuid) ?: return false
        if (!g.setCharacteristicNotification(c, enable)) return false
        // CCCD padrao (0x2902) precisa ser escrito manualmente para notificacoes funcionarem de verdade
        val cccd = c.getDescriptor(CCCD_UUID) ?: return true
        val value = if (enable) {
            android.bluetooth.BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            android.bluetooth.BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }
        return if (android.os.Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, value) == BluetoothGatt.GATT_SUCCESS
        } else {
            cccd.value = value
            g.writeDescriptor(cccd)
        }
    }

    companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }

        fun hexToBytes(hex: String): ByteArray {
            val clean = hex.replace(" ", "").replace("0x", "", ignoreCase = true)
            require(clean.length % 2 == 0) { "Hex precisa ter numero par de digitos" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }
    }
}
