package dev.ujhhgtg.wekit.features.items.chat

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.HostInfo
import dev.ujhhgtg.wekit.utils.WeLogger
import java.util.concurrent.atomic.AtomicBoolean

object AutoSelectLivePhotoOnSend : SwitchFeature() {

    private const val TAG = "AutoSelectLivePhoto"

    override val technicalId = "自动勾选实况照片"
    override val nameRes = R.string.feature_auto_select_live_photo_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_auto_select_live_photo_description

    private val PREVIEW_CLASSES = listOf(
        "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI",
        "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI",
        "com.tencent.mm.plugin.picker.LocalMediaPickerUI"
    )

    /** 实况选项的文案（中英文 + 常见变体） */
    private val LIVE_KEYWORDS = listOf("实况", "Live Photo", "LivePhoto", "动态照片")

    private var callbacks: Application.ActivityLifecycleCallbacks? = null

    override fun onEnable() {
        if (callbacks != null) return
        val created = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                val name = activity.javaClass.name
                if (PREVIEW_CLASSES.none { it == name }) return
                val decor = activity.window?.decorView ?: return
                val clicked = AtomicBoolean(false)
                val handler = Handler(Looper.getMainLooper())
                for ((index, delay) in longArrayOf(300L, 1000L, 2500L).withIndex()) {
                    handler.postDelayed({
                        if (clicked.get()) return@postDelayed
                        runCatching {
                            if (checkLive(decor)) clicked.set(true)
                        }.onFailure {
                            WeLogger.w(TAG, "勾选实况失败（第${index + 1}轮）", it)
                        }
                    }, delay)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        runCatching { HostInfo.application.registerActivityLifecycleCallbacks(created) }
            .onSuccess { callbacks = created }
            .onFailure { WeLogger.w(TAG, "注册生命周期失败", it) }
    }

    override fun onDisable() {
        callbacks?.let { runCatching { HostInfo.application.unregisterActivityLifecycleCallbacks(it) } }
        callbacks = null
    }

    private fun checkLive(root: View): Boolean {
        var clicked = false

        fun matchText(t: String?): Boolean {
            if (t.isNullOrBlank()) return false
            val text = t.trim()
            return LIVE_KEYWORDS.any { kw -> text.equals(kw, ignoreCase = true) }
        }

        fun isAlreadyChecked(container: View): Boolean {
            if (container.isSelected) return true
            if (container is CheckBox && container.isChecked) return true
            if (container is ViewGroup) {
                for (i in 0 until container.childCount) {
                    val child = container.getChildAt(i)
                    if (child is CheckBox && child.isChecked) return true
                    val checked = runCatching {
                        child.javaClass.getMethod("isChecked").invoke(child) as? Boolean
                    }.getOrNull()
                    if (checked == true) return true
                }
            }
            return false
        }

        fun walk(view: View, depth: Int) {
            if (clicked || depth > 20) return
            val text = (view as? TextView)?.text?.toString()
            if (view.isShown && matchText(text) && view.isEnabled) {
                val target = if (view.isClickable) view else view.parent as? View
                if (target != null && target.isClickable) {
                    if (isAlreadyChecked(target)) {
                        clicked = true
                        return
                    }
                    target.performClick()
                    clicked = true
                    WeLogger.i(TAG, "已自动勾选「实况」：text=$text")
                    return
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i), depth + 1)
            }
        }

        walk(root, 0)
        return clicked
    }
}
