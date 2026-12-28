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

internal data class HotSearchSection(
    val words: List<String>,
    val loading: Boolean,
    val failed: Boolean,
    val retry: () -> Unit,
)

@Composable
internal fun rememberLxHotSearch(source: MusicSource? = null, migu: Boolean = false): HotSearchSection? {
    if (!migu && source !in setOf(MusicSource.Netease, MusicSource.QQMusic, MusicSource.Kuwo, MusicSource.Kugou)) return null
    val catalog = remember { LxHotSearchCatalog() }
    var words by remember(source, migu) { mutableStateOf<List<String>>(emptyList()) }
    var failure by remember(source, migu) { mutableStateOf(false) }
    var loading by remember(source, migu) { mutableStateOf(true) }
    var retry by remember(source, migu) { mutableIntStateOf(0) }
    LaunchedEffect(source, migu, retry) {
        loading = true
        failure = false
        try {
            words = when {
                migu -> catalog.migu()
                source == MusicSource.Netease -> withContext(Dispatchers.IO) { NeteaseSearchClient().lxWy.hotSearch() }
                source == MusicSource.QQMusic -> catalog.qq()
                source == MusicSource.Kugou -> catalog.kugou()
                else -> catalog.kuwo()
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
