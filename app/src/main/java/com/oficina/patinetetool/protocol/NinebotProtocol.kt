package com.oficina.patinetetool.protocol

import java.util.UUID

/**
 * Protocolo real usado pelos patinetes Xiaomi M365/Pro/1S e pela familia Ninebot
 * (ambos compartilham o mesmo protocolo de transporte, chamado "Ninebot protocol"
 * nas fontes abertas). Baseado em engenharia reversa publicada pela comunidade:
 *
 *  - CamiAlfa/M365-BLE-PROTOCOL (LGPL) - documenta o framing, o servico BLE e
 *    varios registros conhecidos.
 *  - Trabalho original de Paco Gorina sobre o protocolo Ninebot One/E.
 *  - Varias libs independentes (m365-mi, m365 crate em Rust, 9BMetrics) que
 *    implementam o mesmo framing de forma consistente.
 *
 * IMPORTANTE: isso cobre a camada de TRANSPORTE (como montar/ler um pacote) e os
 * registros de LEITURA de telemetria, que sao bem corroborados entre fontes.
 * Os registros marcados como [RegisterConfidence.UNVERIFIED] em RegisterCatalog.kt
 * sao hipoteses da comunidade, nao certezas - trate como experimentais.
 */
object NinebotProtocol {

    // Servico Nordic UART (um design de referencia da Nordic Semiconductor que varias
    // controladoras BLE "clonam"). O M365 usa exatamente esse servico, e e por isso
    // que varias controladoras de outras marcas baseadas no mesmo chipset BLE tambem
    // vao aparecer com este mesmo UUID no Explorer - vale a pena testar nelas tambem.
    val SERVICE_UART: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    val CHAR_RX: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e") // escreve aqui (app -> patinete)
    val CHAR_TX: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e") // notificacao daqui (patinete -> app)

    // Enderecos de dispositivo usados nos pacotes
    const val DEVICE_MASTER: Int = 0x20   // app (mihome) falando
    const val DEVICE_SCOOTER: Int = 0x23  // resposta do patinete
    const val DEVICE_BATTERY_MASTER: Int = 0x22
    const val DEVICE_BATTERY_RESP: Int = 0x25

    const val CMD_READ: Int = 0x01
    const val CMD_WRITE: Int = 0x03

    /**
     * Monta um pacote no formato: 55 AA LEN SRC DST CMD REG [DATA...] CKSUM_L CKSUM_H
     * O checksum e o complemento de 1 (bitwise NOT) da soma de 16 bits de
     * LEN+SRC+DST+CMD+REG+DATA, enviado little-endian. Esse esquema de checksum e
     * o mesmo usado por todas as implementacoes abertas consultadas.
     */
    fun buildPacket(
        src: Int,
        dst: Int,
        cmd: Int,
        register: Int,
        data: ByteArray = ByteArray(0)
    ): ByteArray {
        val len = (2 + data.size) // cmd+reg ja contados como 2 bytes de "payload base"? Nao: len = bytes depois do proprio len, exceto preambulo e checksum
        // len real = src(1) + dst(1) + cmd(1) + reg(1) + data(n)  -> mas pelas fontes abertas,
        // o byte de tamanho conta reg+data+1 (o "+1" cobre o proprio cmd). Para ficar robusto,
        // aqui calculamos de forma explicita e documentada:
        val body = mutableListOf<Int>()
        body.add(data.size + 2) // tamanho = comando + registro + dados
        body.add(src)
        body.add(dst)
        body.add(cmd)
        body.add(register)
        for (b in data) body.add(b.toInt() and 0xFF)

        var sum = 0
        for (b in body) sum += b
        val checksum = (sum.inv()) and 0xFFFF

        val packet = mutableListOf<Int>()
        packet.add(0x55)
        packet.add(0xAA)
        packet.addAll(body)
        packet.add(checksum and 0xFF)
        packet.add((checksum shr 8) and 0xFF)

        return ByteArray(packet.size) { packet[it].toByte() }
    }

    fun buildReadRequest(register: Int, lengthToRead: Int, dst: Int = DEVICE_SCOOTER): ByteArray {
        return buildPacket(DEVICE_MASTER, dst, CMD_READ, register, byteArrayOf(lengthToRead.toByte()))
    }

    fun buildWriteRequest(register: Int, data: ByteArray, dst: Int = DEVICE_SCOOTER): ByteArray {
        return buildPacket(DEVICE_MASTER, dst, CMD_WRITE, register, data)
    }

    data class ParsedFrame(
        val src: Int,
        val dst: Int,
        val cmd: Int,
        val register: Int,
        val data: ByteArray,
        val checksumOk: Boolean
    )

    /**
     * Interpreta um pacote recebido via notificacao. Retorna null se os bytes
     * nao tiverem o preambulo 55 AA esperado (ou seja, nao e um frame valido).
     */
    fun parsePacket(raw: ByteArray): ParsedFrame? {
        if (raw.size < 7) return null
        if ((raw[0].toInt() and 0xFF) != 0x55 || (raw[1].toInt() and 0xFF) != 0xAA) return null

        val len = raw[2].toInt() and 0xFF
        val src = raw[3].toInt() and 0xFF
        val dst = raw[4].toInt() and 0xFF
        val cmd = raw[5].toInt() and 0xFF
        val register = raw[6].toInt() and 0xFF
        val dataLen = len - 2
        if (dataLen < 0 || raw.size < 7 + dataLen + 2) return null
        val data = raw.copyOfRange(7, 7 + dataLen)

        var sum = len + src + dst + cmd + register
        for (b in data) sum += (b.toInt() and 0xFF)
        val expectedChecksum = (sum.inv()) and 0xFFFF
        val actualLow = raw[7 + dataLen].toInt() and 0xFF
        val actualHigh = raw[8 + dataLen].toInt() and 0xFF
        val actualChecksum = actualLow or (actualHigh shl 8)

        return ParsedFrame(src, dst, cmd, register, data, expectedChecksum == actualChecksum)
    }

    /** Leitura rapida de velocidade (m/h, dividir por 1000 para km/h) e bateria (%) de um frame ja decodificado. */
    fun tryParseSpeedAndBattery(frame: ParsedFrame): Pair<Double, Int>? {
        if (frame.data.size < 4) return null
        val battery = frame.data[0].toInt() and 0xFF
        val speedRaw = (frame.data[2].toInt() and 0xFF) or ((frame.data[3].toInt() and 0xFF) shl 8)
        val speedKmh = speedRaw / 1000.0
        return speedKmh to battery
    }
}
