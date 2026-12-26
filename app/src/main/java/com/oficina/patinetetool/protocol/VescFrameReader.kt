package com.oficina.patinetetool.protocol

/**
 * BLE entrega notificacoes em pedacos limitados pelo MTU (normalmente 20-180 bytes),
 * entao um frame VESC pode chegar fatiado em varias notificacoes. Esta classe
 * acumula os bytes recebidos e extrai frames completos e com CRC valido,
 * descartando lixo entre frames (ruido, reconexao no meio de um pacote, etc).
 */
class VescFrameReader {
    private val buffer = ArrayDeque<Byte>()

    /** Alimenta bytes recem-chegados e retorna a lista de payloads validos (sem header/CRC) encontrados. */
    fun feed(bytes: ByteArray): List<ByteArray> {
        for (b in bytes) buffer.addLast(b)
        val result = mutableListOf<ByteArray>()

        while (buffer.size >= 5) {
            // procura o proximo byte de inicio de frame (0x02 ou 0x03)
            while (buffer.isNotEmpty() && buffer.first() != 0x02.toByte() && buffer.first() != 0x03.toByte()) {
                buffer.removeFirst()
            }
            if (buffer.size < 3) return result

            val header = buffer.first().toInt() and 0xFF
            val headerSize = if (header == 0x02) 2 else 3
            if (buffer.size < headerSize) return result

            val len = if (header == 0x02) {
                buffer.elementAt(1).toInt() and 0xFF
            } else {
                ((buffer.elementAt(1).toInt() and 0xFF) shl 8) or (buffer.elementAt(2).toInt() and 0xFF)
            }
            val totalFrameSize = headerSize + len + 3 // + 2 bytes de CRC + 1 byte terminador 0x03
            if (totalFrameSize <= 0 || totalFrameSize > 4096) {
                // tamanho absurdo: o 0x02/0x03 encontrado nao era de fato um inicio de frame
                buffer.removeFirst()
                continue
            }
            if (buffer.size < totalFrameSize) return result

            val frameBytes = ByteArray(totalFrameSize) { i -> buffer.elementAt(i) }
            val terminator = frameBytes[totalFrameSize - 1]
            if (terminator != 0x03.toByte()) {
                buffer.removeFirst()
                continue
            }

            val payload = frameBytes.copyOfRange(headerSize, headerSize + len)
            val rxCrc = ((frameBytes[headerSize + len].toInt() and 0xFF) shl 8) or
                (frameBytes[headerSize + len + 1].toInt() and 0xFF)

            repeat(totalFrameSize) { buffer.removeFirst() }

            if (VescProtocol.crc16Ccitt(payload) == rxCrc) {
                result.add(payload)
            }
            // CRC invalido: descarta silenciosamente e continua procurando o proximo frame
        }
        return result
    }

    fun clear() = buffer.clear()
}
