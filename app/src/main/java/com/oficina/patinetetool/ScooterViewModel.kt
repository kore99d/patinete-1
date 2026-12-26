package com.oficina.patinetetool

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.oficina.patinetetool.ble.BleManager
import com.oficina.patinetetool.ble.ConnectionState
import com.oficina.patinetetool.ble.DiscoveredDevice
import com.oficina.patinetetool.data.ProfileStore
import com.oficina.patinetetool.data.SavedCommand
import com.oficina.patinetetool.data.ScooterProfile
import com.oficina.patinetetool.protocol.NinebotProtocol
import com.oficina.patinetetool.protocol.VescFrameReader
import com.oficina.patinetetool.protocol.VescProtocol
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class ScooterViewModel(app: Application) : AndroidViewModel(app) {

    val ble = BleManager(app.applicationContext)
    private val profileStore = ProfileStore(app.applicationContext)

    val scanResults: StateFlow<List<DiscoveredDevice>> = ble.scanResults
    val isScanning: StateFlow<Boolean> = ble.isScanning
    val connectionState: StateFlow<ConnectionState> = ble.connectionState
    val discoveredChars = ble.discoveredChars
    val log = ble.log

    private val _telemetry = MutableStateFlow<String>("sem leitura ainda")
    val telemetry: StateFlow<String> = _telemetry.asStateFlow()

    private val _profiles = MutableStateFlow<List<ScooterProfile>>(profileStore.loadAll())
    val profiles: StateFlow<List<ScooterProfile>> = _profiles.asStateFlow()

    // ---- Modulo VESC (protocolo real/verificado) ----
    private val vescReader = VescFrameReader()

    private val _vescFirmware = MutableStateFlow("nao lido")
    val vescFirmware: StateFlow<String> = _vescFirmware.asStateFlow()

    private val _vescTelemetry = MutableStateFlow<VescProtocol.VescValues?>(null)
    val vescTelemetry: StateFlow<VescProtocol.VescValues?> = _vescTelemetry.asStateFlow()

    private val _standstillConfirmed = MutableStateFlow(false)
    val standstillConfirmed: StateFlow<Boolean> = _standstillConfirmed.asStateFlow()

    private val _safetyTripped = MutableStateFlow(false)
    val safetyTripped: StateFlow<Boolean> = _safetyTripped.asStateFlow()

    private val _rampRunning = MutableStateFlow(false)
    val rampRunning: StateFlow<Boolean> = _rampRunning.asStateFlow()

    private val _vescPolling = MutableStateFlow(false)
    val vescPolling: StateFlow<Boolean> = _vescPolling.asStateFlow()

    // Parametros mecanicos do patinete, usados so para converter km/h <-> ERPM.
    // Valores default tipicos de hub motor de patinete; ajustaveis na tela.
    var polePairs: Int = 15
    var gearRatio: Float = 1.0f
    var wheelDiameterInches: Float = 10.0f

    // Cortes de seguranca independentes do que a controladora aceitar ou nao.
    // Se a telemetria reportar valores acima disso, o app forca corrente zero
    // e trava a saida, mesmo que ninguem tenha mandado isso manualmente.
    var hardCutoffCurrentA: Float = 45f
    var hardCutoffTempC: Float = 80f

    private var standstillSinceMs: Long? = null
    private var rampJob: Job? = null
    private var pollJob: Job? = null

    init {
        // Sempre que uma notificacao chegar, tenta decodificar como frame Ninebot/M365.
        // Se nao for esse protocolo, simplesmente nao decodifica nada (o log cru
        // continua disponivel no Explorer de qualquer forma).
        ble.onNotification = { _, bytes ->
            // Tenta decodificar como Ninebot/M365...
            val frame = NinebotProtocol.parsePacket(bytes)
            if (frame != null && frame.checksumOk) {
                val parsed = NinebotProtocol.tryParseSpeedAndBattery(frame)
                if (parsed != null) {
                    val (speed, battery) = parsed
                    _telemetry.value = "Velocidade: %.1f km/h | Bateria: %d%%".format(speed, battery)
                }
            }
            // ...e tambem alimenta o remontador de frames VESC. Os dois podem
            // coexistir sem problema: se os bytes nao forem de um frame VESC
            // valido (CRC nao bate), o reader so descarta e nao acontece nada.
            for (payload in vescReader.feed(bytes)) {
                VescProtocol.parseFirmwareVersion(payload)?.let { fw -> _vescFirmware.value = fw }
                VescProtocol.parseValues(payload)?.let { values -> onVescValues(values) }
            }
        }
    }

    private fun onVescValues(values: VescProtocol.VescValues) {
        _vescTelemetry.value = values

        val isStill = kotlin.math.abs(values.erpm) < 50f // ruido tipico de ERPM parado
        val now = System.currentTimeMillis()
        if (isStill) {
            val since = standstillSinceMs ?: now.also { standstillSinceMs = it }
            _standstillConfirmed.value = (now - since) >= 1500L
        } else {
            standstillSinceMs = null
            _standstillConfirmed.value = false
        }

        if (values.motorCurrentA >= hardCutoffCurrentA || values.mosfetTempC >= hardCutoffTempC) {
            if (!_safetyTripped.value) {
                _safetyTripped.value = true
                stopCurrentRamp()
                ble.writeChunked(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, VescProtocol.zeroCurrent(), withResponse = false)
            }
        }
    }

    // ---------- Controles VESC ----------

    fun vescReadFirmware() {
        ble.setNotify(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_TX, true)
        ble.writeChunked(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, VescProtocol.requestFirmware(), withResponse = false)
    }

    fun vescPollOnce() {
        ble.writeChunked(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, VescProtocol.requestValues(), withResponse = false)
    }

    fun toggleVescPolling() {
        if (_vescPolling.value) {
            pollJob?.cancel()
            pollJob = null
            _vescPolling.value = false
            return
        }
        _vescPolling.value = true
        pollJob = viewModelScope.launch {
            while (_vescPolling.value) {
                vescPollOnce()
                delay(500L)
            }
        }
    }

    /** Aplica velocidade alvo (0-70 km/h) convertendo para ERPM com os parametros mecanicos atuais. */
    fun vescApplySpeedLimit(speedKmh: Float) {
        if (_safetyTripped.value) return
        val clamped = speedKmh.coerceIn(0f, 70f)
        val erpm = VescProtocol.erpmForTargetSpeed(clamped, polePairs, gearRatio, wheelDiameterInches)
        ble.writeChunked(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, VescProtocol.setErpm(erpm), withResponse = false)
    }

    /** Sobe a corrente gradualmente ate o alvo, em degraus, parando se o corte de seguranca disparar. */
    fun vescStartCurrentRamp(startA: Float, targetA: Float, stepA: Float, intervalSec: Int) {
        if (_safetyTripped.value) return
        stopCurrentRamp()
        val safeStep = stepA.coerceAtLeast(0.5f)
        val safeTarget = targetA.coerceIn(0f, hardCutoffCurrentA)
        val intervalMs = intervalSec.coerceIn(1, 30) * 1000L

        _rampRunning.value = true
        rampJob = viewModelScope.launch {
            var current = startA.coerceIn(0f, safeTarget)
            while (_rampRunning.value && !_safetyTripped.value) {
                ble.writeChunked(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, VescProtocol.setCurrentAmps(current), withResponse = false)
                if (current >= safeTarget) break
                delay(intervalMs)
                current = (current + safeStep).coerceAtMost(safeTarget)
            }
            _rampRunning.value = false
        }
    }

    fun stopCurrentRamp() {
        rampJob?.cancel()
        rampJob = null
        _rampRunning.value = false
    }

    /** Trava a saida (corrente zero). So aceita travar se a roda estiver confirmada parada ha 1,5s. */
    fun vescSetOutputLock(lock: Boolean) {
        if (lock && !_standstillConfirmed.value) return
        val bytes = if (lock) VescProtocol.zeroCurrent() else VescProtocol.setCurrentAmps(0f)
        ble.writeChunked(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, bytes, withResponse = false)
    }

    fun resetSafetyTrip() {
        if (!_standstillConfirmed.value) return
        _safetyTripped.value = false
    }

    fun startScan() = ble.startScan()
    fun stopScan() = ble.stopScan()
    fun connect(device: DiscoveredDevice) = ble.connect(device.device)
    fun disconnect() = ble.disconnect()

    fun tryEnableNinebotTelemetry() {
        viewModelScope.launch {
            ble.setNotify(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_TX, true)
            val req = NinebotProtocol.buildReadRequest(register = 0xB0, lengthToRead = 10)
            ble.write(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, req, withResponse = false)
        }
    }

    fun saveCommand(profileName: String, command: SavedCommand) {
        val current = _profiles.value.toMutableList()
        val existing = current.find { it.name == profileName }
        if (existing != null) {
            existing.commands.add(command)
        } else {
            current.add(ScooterProfile(profileName, mutableListOf(command)))
        }
        _profiles.value = current
        profileStore.saveAll(current)
    }

    fun runSavedCommand(command: SavedCommand) {
        val service = UUID.fromString(command.serviceUuid)
        val char = UUID.fromString(command.charUuid)
        val bytes = BleManager.hexToBytes(command.hexBytes)
        ble.write(service, char, bytes)
    }
}
