package com.example

import android.content.Context
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

class ComposeOverlayView(context: Context) :
    LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner, OnBackPressedDispatcherOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val backPressedDispatcher = OnBackPressedDispatcher()
    private var isDestroyed = false

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry
    override val onBackPressedDispatcher: OnBackPressedDispatcher get() = backPressedDispatcher

    private val rootContainer = object : FrameLayout(context) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK &&
                event.action == KeyEvent.ACTION_UP &&
                !event.isCanceled
            ) {
                if (backPressedDispatcher.hasEnabledCallbacks()) {
                    backPressedDispatcher.onBackPressed()
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }
    }.apply {
        isFocusable = true
        isFocusableInTouchMode = true
        setViewTreeLifecycleOwner(this@ComposeOverlayView)
        setViewTreeViewModelStoreOwner(this@ComposeOverlayView)
        setViewTreeSavedStateRegistryOwner(this@ComposeOverlayView)
        setViewTreeOnBackPressedDispatcherOwner(this@ComposeOverlayView)
    }

    val composeView = ComposeView(context).apply {
        setViewTreeLifecycleOwner(this@ComposeOverlayView)
        setViewTreeViewModelStoreOwner(this@ComposeOverlayView)
        setViewTreeSavedStateRegistryOwner(this@ComposeOverlayView)
        setViewTreeOnBackPressedDispatcherOwner(this@ComposeOverlayView)
    }

    val rootView: View get() = rootContainer

    init {
        rootContainer.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun setContent(content: @Composable () -> Unit) {
        composeView.setContent(content)
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        runCatching { composeView.disposeComposition() }
        store.clear()
    }
}
