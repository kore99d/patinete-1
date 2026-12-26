package com.oficina.patinetetool.protocol

/**
 * Nivel de confianca de um registro, honesto sobre o que e fonte aberta confirmada
 * e o que e hipotese da comunidade (NAO testada por mim, nem compilada/validada
 * neste app - o app so te ajuda a testar com seguranca, com leitura de volta
 * e possibilidade de reverter).
 */
enum class RegisterConfidence {
    CONFIRMED,   // consistente em multiplas fontes abertas independentes
    COMMUNITY,   // citado por pelo menos uma fonte da comunidade, nao confirmado por mim
    UNVERIFIED   // hipotese / nome sugestivo, trate como experimental
}

data class RegisterInfo(
    val address: Int,
    val label: String,
    val description: String,
    val confidence: RegisterConfidence,
    val writable: Boolean
)

/**
 * Catalogo de registros conhecidos do protocolo Xiaomi M365 / Ninebot.
 * Isso NAO e uma lista de "comandos magicos" - e um ponto de partida para voce
 * testar no Explorer/Registry Lab com o patinete na sua frente, olhando a
 * telemetria mudar (ou nao) antes de confiar no resultado.
 *
 * Em especial: nao existe aqui nenhum registro de "aumentar velocidade maxima"
 * ou "aumentar corrente maxima" marcado como CONFIRMED, porque nas fontes
 * publicas que consultei isso normalmente nao e feito por escrita de registro
 * em tempo real no M365/Ninebot - e feito via firmware customizado (CFW), que
 * e um processo de flash separado, bem mais arriscado, e que este app
 * deliberadamente NAO tenta automatizar sem voce confirmar que entende o risco.
 */
object RegisterCatalog {
    val knownRegisters = listOf(
        RegisterInfo(
            address = 0xB0,
            label = "Telemetria (bateria/velocidade)",
            description = "Leitura ciclica usada pelo app oficial: bateria %, velocidade atual, velocidade media.",
            confidence = RegisterConfidence.CONFIRMED,
            writable = false
        ),
        RegisterInfo(
            address = 0x1A,
            label = "Numero de serie / versao de firmware",
            description = "Consulta inicial feita pelo app oficial ao conectar.",
            confidence = RegisterConfidence.CONFIRMED,
            writable = false
        ),
        RegisterInfo(
            address = 0x7B,
            label = "Nivel de regeneracao (KERS)",
            description = "Frenagem regenerativa: fraco/medio/forte. Documentado como escrevivel pela comunidade.",
            confidence = RegisterConfidence.COMMUNITY,
            writable = true
        ),
        RegisterInfo(
            address = 0x74,
            label = "Modo de conducao (riding mode)",
            description = "Citado por fontes da comunidade (familia Ninebot) como alternando entre modos eco/padrao/esportivo. Nao confirmado em todos os firmwares.",
            confidence = RegisterConfidence.UNVERIFIED,
            writable = true
        ),
        RegisterInfo(
            address = 0x93,
            label = "Limite de velocidade (suspeito)",
            description = "Citado por uma fonte da comunidade como registro de limite de velocidade em alguns modelos Ninebot. NAO confirmado de forma independente - teste com cautela, em local seguro, sem andar no patinete durante o teste.",
            confidence = RegisterConfidence.UNVERIFIED,
            writable = true
        )
    )
}
