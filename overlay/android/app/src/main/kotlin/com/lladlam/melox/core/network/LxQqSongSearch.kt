package com.lladlam.melox.core.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.random.Random

private const val QQ_SEARCH_MODULE = "music.search.SearchCgiService"

/** Marker for anonymous, read-only signed song metadata requests only. */
internal object LxQqPublicSearchTag

/** LX tx catalog's public zzc checksum; not a session credential or playback signature. */
internal fun lxQqSearchSign(text: String): String {
    val hash = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
    val hex = hash.joinToString("") { "%02X".format(it.toInt() and 0xff) }
    // The reference script's JS join skips an out-of-range character at index 40.
    val prefix = listOf(23, 14, 6, 36, 16, 40, 7, 19).mapNotNull { hex.getOrNull(it) }.joinToString("")
    val suffix = listOf(16, 1, 32, 12, 19, 27, 8, 5).mapNotNull { hex.getOrNull(it) }.joinToString("")
    val mask = intArrayOf(89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179)
    val mixed = ByteArray(hash.size) { (mask[it] xor (hash[it].toInt() and 0xff)).toByte() }
    val middle = Base64.getEncoder().encodeToString(mixed).replace(Regex("[/+=]"), "")
    return "zzc$prefix$middle$suffix".lowercase()
}

private fun qqSearchGuid() = UUID.randomUUID().toString().replace("-", "").uppercase()

internal fun lxQqSongSearchRequest(query: String, page: Int, limit: Int): Request {
    val comm = JSONObject()
        .put("_channelid", "0").put("_os_version", "6.2.9200-2")
        .put("ct", "19").put("cv", "2151").put("guid", qqSearchGuid())
        .put("patch", "118")
        .put("psrf_access_token_expiresAt", 0).put("psrf_qqaccess_token", "")
        .put("psrf_qqopenid", "").put("psrf_qqunionid", "")
        .put("tmeAppID", "qqmusic").put("tmeLoginType", 0).put("uin", "0")
    val params = JSONObject().put("grp", 1).put("query", query).put("search_type", 0)
        .put("num_per_page", limit).put("page_num", page).put("remoteplace", "txt.newclient.top")
        .put("searchid", qqSearchGuid() + Random.nextInt(100_000).toString().padStart(5, '0'))
    val request = JSONObject().put("module", QQ_SEARCH_MODULE)
        .put("method", "DoSearchForQQMusicDesktop").put("param", params)
    // Serialize once: the checksum covers the exact UTF-8 bytes sent in the POST.
    val payload = JSONObject().put("comm", comm).put(QQ_SEARCH_MODULE, request).toString()
    return Request.Builder()
        .url("https://u.y.qq.com/cgi-bin/musics.fcg?sign=${lxQqSearchSign(payload)}")
        .header("User-Agent", "QQMusic 14090508(android 12)")
        .header("Referer", "https://y.qq.com/")
        .tag(LxQqPublicSearchTag::class.java, LxQqPublicSearchTag)
        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
}

/** A valid empty page is distinguishable from an incomplete/error response. */
internal fun lxQqSongRows(root: JSONObject): Pair<JSONArray, Long> {
    val result = root.optJSONObject(QQ_SEARCH_MODULE) ?: root.optJSONObject("req") ?: root.optJSONObject("req_0")
        ?: throw IOException("LX tx search response is missing its result")
    if (root.optInt("code", 0) != 0 || result.optInt("code", 0) != 0) {
        throw IOException("LX tx search returned an error")
    }
    val data = result.optJSONObject("data") ?: throw IOException("LX tx search response is missing data")
    val total = data.optJSONObject("meta")?.optLong("sum", -1L) ?: -1L
    val body = data.optJSONObject("body")
    val list = body?.optJSONObject("song")?.optJSONArray("list") ?: body?.optJSONArray("item_song")
        ?: if (total == 0L) JSONArray() else throw IOException("LX tx search response is missing songs")
    return list to total
}

/** Retry business/format errors with a fresh request ID, at most three successful HTTP calls. */
internal inline fun lxQqSearchResult(read: () -> JSONObject): JSONObject {
    var failure: Exception? = null
    repeat(3) {
        // Transport/HTTP errors from read() are already handled by the shared retry layer.
        val root = try {
            read()
        } catch (error: JSONException) {
            failure = error
            return@repeat
        }
        try {
            lxQqSongRows(root)
            return root
        } catch (error: IOException) {
            failure = error
        }
    }
    throw IOException("LX tx search failed after 3 attempts", failure)
}
