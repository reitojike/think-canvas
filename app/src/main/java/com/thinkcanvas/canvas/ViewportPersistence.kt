package com.thinkcanvas.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private const val VIEWPORT_SAVE_DEBOUNCE_MS = 350L

/** Debounced writes exclude active motion; lifecycle boundaries flush the displayed focus. */
@Composable
internal fun PersistViewport(
    navigation: ViewportHistory,
    moving: () -> Boolean,
    onSave: (ViewportFocus) -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    val latestMoving = rememberUpdatedState(moving)
    val latestSave = rememberUpdatedState(onSave)
    LaunchedEffect(navigation, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow {
                if (latestMoving.value()) null else navigation.focus()
            }.collectLatest { focus ->
                if (focus != null) {
                    delay(VIEWPORT_SAVE_DEBOUNCE_MS)
                    latestSave.value(focus)
                }
            }
        }
    }
    DisposableEffect(navigation, owner) {
        fun flush() { navigation.focus()?.let(latestSave.value) }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) flush()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            flush()
        }
    }
}
