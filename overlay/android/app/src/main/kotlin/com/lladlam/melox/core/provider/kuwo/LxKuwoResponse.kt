package com.lladlam.melox.core.provider.kuwo

import okhttp3.ResponseBody
import com.lladlam.melox.core.network.LX_SONG_RESPONSE_LIMIT
import com.lladlam.melox.core.network.readBoundedBytes
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** The public Kuwo catalog requests UTF-8, but its Content-Type may claim GB2312. */
internal fun kwDecodePayload(body: ResponseBody): String = KuwoJsonNormalizer.normalize(
    body.byteStream().readBoundedBytes(LX_SONG_RESPONSE_LIMIT).toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart(),
)

internal fun kwDecodeResponse(body: ResponseBody): JSONObject = JSONObject(kwDecodePayload(body))

/** LX retries transient SHOW=0 results, but accepts a genuine zero-result query. */
internal inline fun kwSearchResult(read: () -> JSONObject): JSONObject {
    repeat(3) {
        val result = read()
        if (result.optLong("TOTAL", -1L) == 0L || result.optString("SHOW") != "0") return result
    }
    throw IOException("LX kw search returned incomplete results after 3 attempts")
}

internal fun kwSearchRows(body: JSONObject): JSONArray = body.optJSONArray("abslist")
    ?: if (body.optLong("TOTAL", -1L) == 0L) JSONArray() else body.getJSONArray("abslist")
