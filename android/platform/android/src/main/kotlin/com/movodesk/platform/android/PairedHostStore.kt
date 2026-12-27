package com.movodesk.platform.android

import android.content.Context
import com.movodesk.domain.PairedHost
import org.json.JSONArray
import org.json.JSONObject

class PairedHostStore(context: Context) {
    private val prefs = context.getSharedPreferences("movodesk_paired_hosts", Context.MODE_PRIVATE)

    fun listHosts(): List<PairedHost> {
        val raw = prefs.getString("hosts", null) ?: return emptyList()
        val arr = JSONArray(raw)
        return List(arr.length()) { i ->
            val obj = arr.getJSONObject(i)
            PairedHost(
                hostId = obj.getString("hostId"),
                hostName = obj.getString("hostName"),
                endpoint = obj.getString("endpoint"),
                certSha256Base64Url = obj.getString("certSha256Base64Url")
            )
        }
    }

    fun saveHost(host: PairedHost) {
        val updated = listHosts().filterNot { it.hostId == host.hostId } + host
        persist(updated)
    }

    fun removeHost(hostId: String) {
        persist(listHosts().filterNot { it.hostId == hostId })
    }

    private fun persist(hosts: List<PairedHost>) {
        val arr = JSONArray()
        hosts.forEach { h ->
            arr.put(
                JSONObject()
                    .put("hostId", h.hostId)
                    .put("hostName", h.hostName)
                    .put("endpoint", h.endpoint)
                    .put("certSha256Base64Url", h.certSha256Base64Url)
            )
        }
        prefs.edit().putString("hosts", arr.toString()).apply()
    }
}
