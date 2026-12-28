package com.lladlam.melox.ui.layout

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.lladlam.melox.R

@Composable
internal fun MeloXPaneDivider(
    width: Int,
    minimum: Int,
    boundary: Int,
    fraction: MutableState<Float>,
    modifier: Modifier = Modifier,
) {
    val limit = minimum.coerceIn(0, width / 2).toFloat() / width
    fun resize(target: Float) {
        fraction.value = target.coerceIn(limit, 1f - limit)
    }
    val drag = rememberDraggableState { delta ->
        // Use the saved, unrounded fraction so sub-pixel deltas accumulate.
        resize(fraction.value.coerceIn(limit, 1f - limit) + delta / width)
    }
    val label = stringResource(R.string.melosnow_resize_panes)
    Box(
        modifier.fillMaxSize()
            .draggable(drag, Orientation.Horizontal)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(boundary.toFloat() / width, limit..(1f - limit))
                setProgress { target ->
                    resize(target)
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(4.dp, 32.dp).background(MaterialTheme.colorScheme.outline, CircleShape))
    }
}
