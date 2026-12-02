package com.flow.flow_player

import android.app.Activity
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding

class FlowPlayerPlugin :
    FlutterPlugin,
    ActivityAware,
    FlowPlayerPluginApi {

    private var applicationContext: android.content.Context? = null
    private var activity: Activity? = null
    private var binaryMessenger: io.flutter.plugin.common.BinaryMessenger? = null

    companion object {
        private const val VIEW_TYPE = "native_video_view"
    }

    // ============================================================
    // FLUTTER ENGINE
    // ============================================================

    override fun onAttachedToEngine(
        binding: FlutterPlugin.FlutterPluginBinding
    ) {
        applicationContext = binding.applicationContext
        binaryMessenger = binding.binaryMessenger

        // Register Pigeon API
        FlowPlayerPluginApi.setUp(
            binding.binaryMessenger,
            this
        )

        // Register Native Video View
        binding.platformViewRegistry.registerViewFactory(
            VIEW_TYPE,
            NativeVideoViewFactory(binding.binaryMessenger)
        )
    }

    override fun getPlatformVersion(): String {
        return "Android ${android.os.Build.VERSION.RELEASE}"
    }

    override fun onDetachedFromEngine(
        binding: FlutterPlugin.FlutterPluginBinding
    ) {
        // Release native player resources
        NativePlayerManager.detachFromEngine()

        // Unregister Pigeon API
        FlowPlayerPluginApi.setUp(
            binding.binaryMessenger,
            null
        )

        activity = null
        applicationContext = null
        binaryMessenger = null
    }

    // ============================================================
    // ACTIVITY LIFECYCLE
    // ============================================================

    override fun onAttachedToActivity(
        binding: ActivityPluginBinding
    ) {
        attachActivity(binding)
    }

    override fun onReattachedToActivityForConfigChanges(
        binding: ActivityPluginBinding
    ) {
        attachActivity(binding)
    }

    private fun attachActivity(
        binding: ActivityPluginBinding
    ) {
        activity = binding.activity

        val context = applicationContext ?: return
        val messenger = binaryMessenger ?: return

        NativePlayerManager.init(
            context,
            binding.activity,
            messenger
        )
    }

    override fun onDetachedFromActivityForConfigChanges() {
        detachActivity()
    }

    override fun onDetachedFromActivity() {
        detachActivity()
    }

    private fun detachActivity() {
        NativePlayerManager.detachActivity()
        activity = null
    }
}