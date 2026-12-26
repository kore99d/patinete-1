package com.oficina.patinetetool.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Um comando salvo manualmente pelo usuario/mecanico depois de descobrir o que funciona. */
data class SavedCommand(
    val label: String,
    val serviceUuid: String,
    val charUuid: String,
    val hexBytes: String,
    val note: String = ""
)

/** Perfil de um patinete especifico: nome + lista de comandos salvos para ele. */
data class ScooterProfile(
    val name: String,
    val commands: MutableList<SavedCommand> = mutableListOf()
)

/**
 * Persistencia simples em arquivo JSON dentro de filesDir. Nao depende de
 * bibliotecas externas (so org.json, que ja vem no Android), para minimizar
 * risco de erro de dependencia ao compilar pela primeira vez.
 */
class ProfileStore(context: Context) {
    private val file = File(context.filesDir, "scooter_profiles.json")

    fun loadAll(): List<ScooterProfile> {
        if (!file.exists()) return emptyList()
        val text = file.readText()
        if (text.isBlank()) return emptyList()
        val arr = JSONArray(text)
        val result = mutableListOf<ScooterProfile>()
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val cmds = mutableListOf<SavedCommand>()
            val cmdArr = obj.optJSONArray("commands") ?: JSONArray()
            for (j in 0 until cmdArr.length()) {
                val c = cmdArr.getJSONObject(j)
                cmds.add(
                    SavedCommand(
                        label = c.getString("label"),
                        serviceUuid = c.getString("serviceUuid"),
                        charUuid = c.getString("charUuid"),
                        hexBytes = c.getString("hexBytes"),
                        note = c.optString("note", "")
                    )
                )
            }
            result.add(ScooterProfile(obj.getString("name"), cmds))
        }
        return result
    }

    fun saveAll(profiles: List<ScooterProfile>) {
        val arr = JSONArray()
        for (p in profiles) {
            val obj = JSONObject()
            obj.put("name", p.name)
            val cmdArr = JSONArray()
            for (c in p.commands) {
                val cObj = JSONObject()
                cObj.put("label", c.label)
                cObj.put("serviceUuid", c.serviceUuid)
                cObj.put("charUuid", c.charUuid)
                cObj.put("hexBytes", c.hexBytes)
                cObj.put("note", c.note)
                cmdArr.put(cObj)
            }
            obj.put("commands", cmdArr)
            arr.put(obj)
        }
        file.writeText(arr.toString(2))
    }
}
