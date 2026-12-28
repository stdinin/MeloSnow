package com.lladlam.melox.core.network

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Close each public directory response and propagate coroutine cancellation to the actual call. */
internal suspend fun <T> lxCatalogCall(client: OkHttpClient, request: Request, decode: (Response) -> T): T =
    suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use {
                        if (!cont.isActive) return
                        decode(it)
                    }
                    if (cont.isActive) cont.resume(result)
                } catch (error: Exception) {
                    if (cont.isActive) cont.resumeWithException(error)
                }
            }
        })
    }
