package com.oficina.patinetetool.protocol

/**
 * Protocolo VESC real: VESC (Vedder Electronic Speed Controller) e um projeto de
 * controladora open-source/open-hardware. O protocolo UART/BLE dele e publicamente
 * documentado no proprio firmware ("bldc", datatypes.h) e usado por varias libs
 * independentes (pyvesc, vesc_uart, etc.) de forma consistente. Isso cobre
 * controladoras baseadas em VESC de verdade (comuns em montagens customizadas/
 * "bancada"), nao controladoras genericas chinesas fechadas.
 *
 * IMPORTANTE: isso so funciona se a controladora do patinete FOR de fato baseada
 * em firmware VESC (ou um fork compativel, como VESC_BMS/Trampa/FlexiBMS etc.) e
 * tiver uma ponte serial-BLE (Nordic UART) ligada nela. Controladora de fabrica de
 * Xiaomi/Kugoo/etc. nao fala esse protocolo.
 */
object VescProtocol {
    // Subconjunto do enum COMM_PACKET_ID do firmware VESC (ordem e valores estaveis
    // e usados por todas as implementacoes abertas consultadas).
    const val COMM_FW_VERSION = 0
    const val COMM_GET_VALUES = 4
    const val COMM_SET_DUTY = 5
    const val COMM_SET_CURRENT = 6
    const val COMM_SET_CURRENT_BRAKE = 7
    const val COMM_SET_RPM = 8

    fun crc16Ccitt(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }

    /** Monta um frame VESC: 02 LEN PAYLOAD CRC_HI CRC_LO 03 (ou 03 LEN_HI LEN_LO ... para payload > 255 bytes). */
    fun buildFrame(payload: ByteArray): ByteArray {
        val crc = crc16Ccitt(payload)
        return if (payload.size <= 255) {
            ByteArray(2 + payload.size + 3).apply {
                this[0] = 0x02
                this[1] = payload.size.toByte()
                payload.copyInto(this, 2)
                this[2 + payload.size] = ((crc shr 8) and 0xFF).toByte()
                this[3 + payload.size] = (crc and 0xFF).toByte()
                this[4 + payload.size] = 0x03
            }
        } else {
            ByteArray(3 + payload.size + 3).apply {
                this[0] = 0x03
                this[1] = ((payload.size shr 8) and 0xFF).toByte()
                this[2] = (payload.size and 0xFF).toByte()
                payload.copyInto(this, 3)
                this[3 + payload.size] = ((crc shr 8) and 0xFF).toByte()
                this[4 + payload.size] = (crc and 0xFF).toByte()
                this[5 + payload.size] = 0x03
            }
        }
    }

    private fun int32Be(value: Int): ByteArray = byteArrayOf(
        ((value shr 24) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte()
    )

    fun requestFirmware(): ByteArray = buildFrame(byteArrayOf(COMM_FW_VERSION.toByte()))
    fun requestValues(): ByteArray = buildFrame(byteArrayOf(COMM_GET_VALUES.toByte()))

    /** Define a corrente do motor em Amperes (aplicada imediatamente pela controladora). */
    fun setCurrentAmps(amps: Float): ByteArray {
        val milliAmps = (amps * 1000f).toInt()
        return buildFrame(byteArrayOf(COMM_SET_CURRENT.toByte()) + int32Be(milliAmps))
    }

    /** Zera a corrente (equivalente a soltar o acelerador / travar saida). */
    fun zeroCurrent(): ByteArray = setCurrentAmps(0f)

    /** Define a velocidade alvo em ERPM (rotacoes eletricas por minuto). */
    fun setErpm(erpm: Int): ByteArray = buildFrame(byteArrayOf(COMM_SET_RPM.toByte()) + int32Be(erpm))

    data class VescValues(
        val mosfetTempC: Float,
        val motorCurrentA: Float,
        val erpm: Float,
        val inputVoltageV: Float
    )

    /**
     * Converte km/h alvo em ERPM, a partir dos dados mecanicos do patinete.
     * polePairs = numero de pares de polos do motor (tipico 15 ou 20 em hub motors
     * de patinete); gearRatio = reducao (1.0 se motor direto na roda - a maioria);
     * wheelDiameterInches = diametro da roda em polegadas.
     */
    fun erpmForTargetSpeed(
        speedKmh: Float,
        polePairs: Int,
        gearRatio: Float,
        wheelDiameterInches: Float
    ): Int {
        if (polePairs <= 0 || gearRatio <= 0f || wheelDiameterInches <= 0f) return 0
        val wheelCircumferenceMeters = wheelDiameterInches * 0.0254f * Math.PI.toFloat()
        val wheelRpm = (speedKmh * 1000f) / (60f * wheelCircumferenceMeters)
        val motorRpm = wheelRpm * gearRatio
        return (motorRpm * polePairs).toInt().coerceAtLeast(0)
    }

    fun speedKmhFromErpm(
        erpm: Float,
        polePairs: Int,
        gearRatio: Float,
        wheelDiameterInches: Float
    ): Float {
        if (polePairs <= 0 || gearRatio <= 0f || wheelDiameterInches <= 0f) return 0f
        val motorRpm = erpm / polePairs
        val wheelRpm = motorRpm / gearRatio
        val wheelCircumferenceMeters = wheelDiameterInches * 0.0254f * Math.PI.toFloat()
        return (wheelRpm * wheelCircumferenceMeters * 60f) / 1000f
    }

    /** Interpreta a resposta de COMM_GET_VALUES. O layout de bytes segue o firmware VESC padrao. */
    fun parseValues(payload: ByteArray): VescValues? {
        if (payload.size < 29 || (payload[0].toInt() and 0xFF) != COMM_GET_VALUES) return null

        fun i16(offset: Int): Int {
            val combined = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
            return combined.toShort().toInt() // reinterpreta como inteiro COM sinal (temperatura/corrente podem ser negativas)
        }
        fun i32(offset: Int): Int =
            ((payload[offset].toInt() and 0xFF) shl 24) or
                ((payload[offset + 1].toInt() and 0xFF) shl 16) or
                ((payload[offset + 2].toInt() and 0xFF) shl 8) or
                (payload[offset + 3].toInt() and 0xFF)

        val tempMos = i16(1) / 10f
        val avgMotorCurrent = i32(5) / 100f
        val erpm = i32(23).toFloat()
        val voltage = i16(27) / 10f
        return VescValues(tempMos, avgMotorCurrent, erpm, voltage)
    }

    fun parseFirmwareVersion(payload: ByteArray): String? {
        if (payload.size < 3 || (payload[0].toInt() and 0xFF) != COMM_FW_VERSION) return null
        val major = payload[1].toInt() and 0xFF
        val minor = payload[2].toInt() and 0xFF
        return "VESC $major.$minor"
    }
}
