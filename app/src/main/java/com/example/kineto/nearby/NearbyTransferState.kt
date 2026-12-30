package com.example.kineto.nearby

import org.json.JSONObject

internal fun encodeNearbyHistory(transfers: List<NearbyTransferManager.Transfer>): String {
    val array = org.json.JSONArray()
    transfers.forEach { t ->
        array.put(
            JSONObject()
                .put("id", t.payloadId)
                .put("name", t.fileName)
                .put("send", t.direction == NearbyTransferManager.Direction.SEND)
                .put("bytes", t.bytesTransferred)
                .put("total", t.totalBytes)
                .put("state", t.state.name)
                .put("note", t.note)
                .put("saved", t.savedUri?.toString())
                .put("source", t.sourceUri?.toString())
                .put("peer", t.peerName)
                .put("host", t.peerHost)
                .put("port", t.peerPort)
                .put("incognito", t.incognito)
        )
    }
    return array.toString()
}

internal fun decodeNearbyHistory(raw: String): List<NearbyTransferManager.Transfer> {
    val array = org.json.JSONArray(raw)
    return (0 until array.length()).mapNotNull { index ->
        val obj = array.optJSONObject(index) ?: return@mapNotNull null
        NearbyTransferManager.Transfer(
            payloadId = obj.optLong("id"),
            fileName = obj.optString("name", "file"),
            direction = if (obj.optBoolean("send")) {
                NearbyTransferManager.Direction.SEND
            } else {
                NearbyTransferManager.Direction.RECEIVE
            },
            totalBytes = obj.optLong("total"),
            bytesTransferred = obj.optLong("bytes"),
            state = runCatching { NearbyTransferManager.State.valueOf(obj.optString("state")) }
                .getOrDefault(NearbyTransferManager.State.DONE),
            note = obj.optString("note").takeIf { it.isNotBlank() },
            savedUri = obj.optString("saved").takeIf { it.isNotBlank() }?.let(android.net.Uri::parse),
            sourceUri = obj.optString("source").takeIf { it.isNotBlank() }?.let(android.net.Uri::parse),
            peerName = obj.optString("peer").takeIf { it.isNotBlank() },
            peerHost = obj.optString("host").takeIf { it.isNotBlank() },
            peerPort = obj.optInt("port"),
            incognito = obj.optBoolean("incognito", false)
        )
    }
}
