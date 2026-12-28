package com.lladlam.melox.ui.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.network.LxHotSearchCatalog
import com.lladlam.melox.core.network.NeteaseSearchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal data class HotSearchSection(
    val words: List<String>,
    val loading: Boolean,
    val failed: Boolean,
    val retry: () -> Unit,
)

internal fun lxHotSearchCacheKey(source: MusicSource?, migu: Boolean): String? = when {
    migu -> "mg"
    source == MusicSource.Netease -> "wy"
    source == MusicSource.QQMusic -> "tx"
    source == MusicSource.Kuwo -> "kw"
    source == MusicSource.Kugou || source == MusicSource.KugouLite -> "kg"
    else -> null
}

@Composable
internal fun rememberLxHotSearch(source: MusicSource? = null, migu: Boolean = false): HotSearchSection? {
    val cacheKey = lxHotSearchCacheKey(source, migu) ?: return null
    val catalog = LxHotSearchCatalog.shared
    var words by remember(cacheKey) { mutableStateOf<List<String>>(emptyList()) }
    var failure by remember(cacheKey) { mutableStateOf(false) }
    var loading by remember(cacheKey) { mutableStateOf(true) }
    var retry by remember(cacheKey) { mutableIntStateOf(0) }
    LaunchedEffect(cacheKey, retry) {
        loading = true
        failure = false
        try {
            words = withTimeout(10_000L) {
                catalog.cached(cacheKey, forceRefresh = retry > 0) {
                    when (cacheKey) {
                        "mg" -> catalog.migu()
                        "wy" -> withContext(Dispatchers.IO) { NeteaseSearchClient().lxWy.hotSearch() }
                        "tx" -> catalog.qq()
                        "kg" -> catalog.kugou()
                        else -> catalog.kuwo()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = true
        } finally {
            loading = false
        }
    }
    return HotSearchSection(words, loading, failure) { if (!loading) retry++ }
}
