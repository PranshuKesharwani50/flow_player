package com.flow.flow_player

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.platform.PlatformView

class NativeVideoView(
    private val context: Context,
    messenger: BinaryMessenger,
    viewId: Int,
    args: Any?
) : PlatformView {

    private val container = FrameLayout(context)
    private var playerView: PlayerView? = null
    private var isDisposed = false

    init {
        setupPlayerView()
    }

    private fun setupPlayerView() {
        val view = PlayerView(context).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
            setKeepContentOnPlayerReset(false)
            keepScreenOn = false
        }

        playerView = view

        NativePlayerManager.attachPlayerView(view)

        container.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    override fun getView(): View = container

    override fun dispose() {
        if (isDisposed) return
        isDisposed = true

        playerView?.let { view ->
            view.player = null
            container.removeView(view)
        }

        playerView = null
        NativePlayerManager.detachPlayerView()
    }
}