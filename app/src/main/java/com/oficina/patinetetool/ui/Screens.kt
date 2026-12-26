package com.oficina.patinetetool.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.oficina.patinetetool.ScooterViewModel
import com.oficina.patinetetool.ble.BleManager
import com.oficina.patinetetool.ble.ConnectionState
import com.oficina.patinetetool.ble.DiscoveredChar
import com.oficina.patinetetool.data.SavedCommand
import com.oficina.patinetetool.protocol.NinebotProtocol
import com.oficina.patinetetool.protocol.RegisterCatalog
import com.oficina.patinetetool.protocol.RegisterConfidence

private enum class Tab { SCAN, EXPLORER, CONTROLE, VESC }

@Composable
fun AppScreen(viewModel: ScooterViewModel, permissionsGranted: MutableState<Boolean>) {
    var tab by remember { mutableStateOf(Tab.SCAN) }
    val connectionState by viewModel.connectionState.collectAsState()

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        if (!permissionsGranted.value) {
            Text(
                "Este app precisa da permissao de Bluetooth para funcionar. " +
                    "Conceda a permissao no dialogo do sistema (ou em Ajustes > Apps > Oficina Patinete Tool > Permissoes).",
                color = MaterialTheme.colorScheme.error
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { tab = Tab.SCAN }) { Text("Procurar") }
            Button(onClick = { tab = Tab.EXPLORER }) { Text("Explorador") }
            Button(onClick = { tab = Tab.CONTROLE }) { Text("Controle") }
            Button(onClick = { tab = Tab.VESC }) { Text("VESC") }
        }

        Text("Estado da conexao: ${connectionState.name}", modifier = Modifier.padding(top = 8.dp))

        when (tab) {
            Tab.SCAN -> ScanScreen(viewModel)
            Tab.EXPLORER -> ExplorerScreen(viewModel)
            Tab.CONTROLE -> ControlScreen(viewModel)
            Tab.VESC -> VescScreen(viewModel)
        }
    }
}

@Composable
private fun VescScreen(viewModel: ScooterViewModel) {
    val firmware by viewModel.vescFirmware.collectAsState()
    val telemetry by viewModel.vescTelemetry.collectAsState()
    val standstill by viewModel.standstillConfirmed.collectAsState()
    val tripped by viewModel.safetyTripped.collectAsState()
    val ramping by viewModel.rampRunning.collectAsState()
    val polling by viewModel.vescPolling.collectAsState()

    var targetSpeed by remember { mutableStateOf(25f) }
    var rampStart by remember { mutableStateOf("5") }
    var rampTarget by remember { mutableStateOf("20") }
    var rampStep by remember { mutableStateOf("2") }
    var rampInterval by remember { mutableStateOf("3") }

    Column(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
        Text(
            "So funciona em controladoras baseadas em firmware VESC real, ligadas por " +
                "ponte serial-BLE (Nordic UART). Nao funciona em controladora de fabrica " +
                "Xiaomi/Kugoo/etc.",
            style = MaterialTheme.typography.bodySmall
        )
        Text("Firmware: $firmware", modifier = Modifier.padding(top = 6.dp))

        if (tripped) {
            Card(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(modifier = Modifier.padding(8.dp)) {
                    Text("CORTE DE SEGURANCA ATIVO (corrente ou temperatura acima do limite)")
                    Button(onClick = { viewModel.resetSafetyTrip() }, enabled = standstill) {
                        Text("Rearmar (precisa roda parada >=1.5s)")
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.vescReadFirmware() }) { Text("Ler firmware") }
            Button(onClick = { viewModel.toggleVescPolling() }) {
                Text(if (polling) "Parar leitura" else "Ler a cada 500ms")
            }
        }

        telemetry?.let { t ->
            Text(
                "Tensao: %.1f V | Corrente motor: %.1f A | Temp. MOSFET: %.1f C | ERPM: %.0f".format(
                    t.inputVoltageV, t.motorCurrentA, t.mosfetTempC, t.erpm
                ),
                modifier = Modifier.padding(top = 6.dp)
            )
        } ?: Text("Sem telemetria ainda.", modifier = Modifier.padding(top = 6.dp))

        Text("Velocidade alvo: %.0f km/h".format(targetSpeed), modifier = Modifier.padding(top = 12.dp))
        androidx.compose.material3.Slider(
            value = targetSpeed,
            onValueChange = { targetSpeed = it },
            valueRange = 0f..70f
        )
        Button(onClick = { viewModel.vescApplySpeedLimit(targetSpeed) }, enabled = !tripped) {
            Text("Aplicar velocidade (escreve ERPM)")
        }

        Text("Rampa gradual de corrente:", modifier = Modifier.padding(top = 12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = rampStart, onValueChange = { rampStart = it }, label = { Text("Inicio A") })
            OutlinedTextField(value = rampTarget, onValueChange = { rampTarget = it }, label = { Text("Alvo A") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = rampStep, onValueChange = { rampStep = it }, label = { Text("Degrau A") })
            OutlinedTextField(value = rampInterval, onValueChange = { rampInterval = it }, label = { Text("Intervalo s") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    viewModel.vescStartCurrentRamp(
                        rampStart.toFloatOrNull() ?: 5f,
                        rampTarget.toFloatOrNull() ?: 20f,
                        rampStep.toFloatOrNull() ?: 2f,
                        rampInterval.toIntOrNull() ?: 3
                    )
                },
                enabled = !tripped && !ramping
            ) { Text("Iniciar rampa") }
            Button(onClick = { viewModel.stopCurrentRamp() }) { Text("Parar rampa") }
        }

        Text(
            if (standstill) "Roda parada confirmada (>=1.5s)" else "Aguardando roda parada...",
            modifier = Modifier.padding(top = 12.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.vescSetOutputLock(true) }, enabled = standstill) {
                Text("Forcar corrente zero")
            }
            Button(onClick = { viewModel.vescSetOutputLock(false) }) { Text("Liberar") }
        }
        Text(
            "Atencao: isto NAO e uma trava mecanica/permanente. E so um comando de corrente " +
                "zero que vale ate a proxima vez que algo mandar outro comando pra controladora " +
                "(inclusive o acelerador fisico, se estiver ligado). Nao e antifurto.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
private fun ScanScreen(viewModel: ScooterViewModel) {
    val results by viewModel.scanResults.collectAsState()
    val scanning by viewModel.isScanning.collectAsState()

    Column(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
        Button(onClick = { if (scanning) viewModel.stopScan() else viewModel.startScan() }) {
            Text(if (scanning) "Parar busca" else "Procurar patinetes/controladoras BLE")
        }
        LazyColumn {
            items(results) { device ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text("${device.name}  (${device.address})  RSSI ${device.rssi}")
                        Button(onClick = { viewModel.connect(device) }) {
                            Text("Conectar")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerScreen(viewModel: ScooterViewModel) {
    val chars by viewModel.discoveredChars.collectAsState()
    val log by viewModel.log.collectAsState()

    Column(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
        Text(
            "Servicos/characteristics descobertos (${chars.size}). Toque para ler, escrever hex, ou ativar notificacao.",
            modifier = Modifier.padding(bottom = 4.dp)
        )
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(chars) { c -> CharacteristicRow(viewModel, c) }
        }
        Text("Log (mais recente primeiro):", modifier = Modifier.padding(top = 8.dp))
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(log) { entry ->
                Text("[${entry.direction}] ${entry.charUuid}: ${entry.hex}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun CharacteristicRow(viewModel: ScooterViewModel, c: DiscoveredChar) {
    var hexInput by remember { mutableStateOf("") }
    var saveLabel by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text("Servico: ${c.serviceUuid}")
            Text("Characteristic: ${c.charUuid}")
            Text(
                "Propriedades: " +
                    (if (c.canRead) "LER " else "") +
                    (if (c.canWrite) "ESCREVER " else "") +
                    (if (c.canWriteNoResponse) "ESCREVER(sem resposta) " else "") +
                    (if (c.canNotify) "NOTIFICAR" else "")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (c.canRead) {
                    Button(onClick = { viewModel.ble.read(c.serviceUuid, c.charUuid) }) { Text("Ler") }
                }
                if (c.canNotify) {
                    Button(onClick = { viewModel.ble.setNotify(c.serviceUuid, c.charUuid, true) }) {
                        Text("Assinar notificacao")
                    }
                }
            }
            if (c.canWrite || c.canWriteNoResponse) {
                OutlinedTextField(
                    value = hexInput,
                    onValueChange = { hexInput = it },
                    label = { Text("Bytes em hex, ex: 55 AA 03 20 23 03 7B 01 00") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        runCatching {
                            val bytes = BleManager.hexToBytes(hexInput)
                            viewModel.ble.write(c.serviceUuid, c.charUuid, bytes, withResponse = c.canWrite)
                        }
                    }) { Text("Escrever") }
                }
                OutlinedTextField(
                    value = saveLabel,
                    onValueChange = { saveLabel = it },
                    label = { Text("Nome para salvar este comando (opcional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = {
                    if (saveLabel.isNotBlank() && hexInput.isNotBlank()) {
                        viewModel.saveCommand(
                            profileName = "Meu patinete",
                            command = SavedCommand(
                                label = saveLabel,
                                serviceUuid = c.serviceUuid.toString(),
                                charUuid = c.charUuid.toString(),
                                hexBytes = hexInput
                            )
                        )
                    }
                }) { Text("Salvar comando no perfil") }
            }
        }
    }
}

@Composable
private fun ControlScreen(viewModel: ScooterViewModel) {
    val telemetry by viewModel.telemetry.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    var showRiskDialog by remember { mutableStateOf<com.oficina.patinetetool.protocol.RegisterInfo?>(null) }
    var writeValueHex by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().padding(top = 8.dp)) {
        Text("Telemetria Xiaomi/Ninebot (se o patinete usar esse protocolo):")
        Text(telemetry, style = MaterialTheme.typography.titleMedium)
        Button(onClick = { viewModel.tryEnableNinebotTelemetry() }) {
            Text("Ativar leitura de telemetria")
        }

        Text(
            "Laboratorio de registros (avancado) - teste com o patinete apoiado, sem andar nele:",
            modifier = Modifier.padding(top = 16.dp)
        )
        LazyColumn {
            items(RegisterCatalog.knownRegisters) { reg ->
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text("${reg.label}  (registro 0x${reg.address.toString(16).uppercase()})")
                        Text(reg.description, style = MaterialTheme.typography.bodySmall)
                        Text("Confianca: ${reg.confidence.name}", style = MaterialTheme.typography.labelSmall)
                        if (reg.writable) {
                            Button(onClick = { showRiskDialog = reg }) { Text("Tentar escrever") }
                        }
                    }
                }
            }
        }

        Text("Comandos salvos:", modifier = Modifier.padding(top = 16.dp))
        LazyColumn {
            items(profiles.flatMap { it.commands }) { cmd ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(cmd.label)
                    Button(onClick = { viewModel.runSavedCommand(cmd) }) { Text("Rodar") }
                }
            }
        }
    }

    val dialogReg = showRiskDialog
    if (dialogReg != null) {
        AlertDialog(
            onDismissRequest = { showRiskDialog = null },
            title = { Text("Atencao - registro ${dialogReg.confidence.name}") },
            text = {
                Column {
                    Text(
                        if (dialogReg.confidence == RegisterConfidence.CONFIRMED)
                            "Este registro e bem documentado, mas ainda assim teste com o patinete apoiado em um cavalete, sem peso na roda."
                        else
                            "Este registro NAO foi confirmado de forma independente. Pode nao fazer nada, ou pode se comportar de forma inesperada. " +
                                "So prossiga se o patinete estiver apoiado, desligado de qualquer uso na via, e voce estiver acompanhando a telemetria."
                    )
                    OutlinedTextField(
                        value = writeValueHex,
                        onValueChange = { writeValueHex = it },
                        label = { Text("Valor em hex a escrever (ex: 01 00)") }
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    runCatching {
                        val bytes = BleManager.hexToBytes(writeValueHex)
                        val packet = NinebotProtocol.buildWriteRequest(dialogReg.address, bytes)
                        viewModel.ble.write(NinebotProtocol.SERVICE_UART, NinebotProtocol.CHAR_RX, packet, withResponse = false)
                    }
                    showRiskDialog = null
                }) { Text("Confirmo, entendo o risco") }
            },
            dismissButton = {
                Button(onClick = { showRiskDialog = null }) { Text("Cancelar") }
            }
        )
    }
}
