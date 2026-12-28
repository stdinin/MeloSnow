package com.lladlam.melox.ui.discovery

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.provider.DiscoveryPages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class DiscoveryPageLoader<T>(private val key: (T) -> Any) {
    var pages by mutableStateOf(DiscoveryPages<T>())
        private set
    var loading by mutableStateOf(true)
        private set
    var failed by mutableStateOf(false)
        private set
    var request by mutableIntStateOf(0)
        private set

    fun refresh() {
        if (loading) return
        pages = DiscoveryPages()
        loadMore()
    }

    fun loadMore() {
        if (loading || !pages.hasMore) return
        loading = true
        request++
    }

    suspend fun load(fetch: suspend (Int) -> MusicPage<T>) {
        loading = true
        failed = false
        try {
            val page = fetch(pages.nextPage)
            currentCoroutineContext().ensureActive()
            pages = pages.append(page, key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
}
