package dev.ujhhgtg.wekit.features.items.chat

import android.view.View
import android.widget.FrameLayout
import dev.ujhhgtg.reflekt.utils.toClass
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.WeLogger
import java.util.WeakHashMap

object AutoSelectLivePhotoOnSend : SwitchFeature() {

    private const val TAG = "AutoSelectLivePhoto"

    override val technicalId = "自动勾选实况照片"
    override val nameRes = R.string.feature_auto_select_live_photo_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_auto_select_live_photo_description

    /** 主线程访问，无需加锁；记录每个 v14.y 实例最近已自动勾选过的 mediaId */
    private val lastClickedMediaId = WeakHashMap<Any, String>()

    override fun onEnable() {
        runCatching {
            val yClass = "v14.y".toClass()
            val methodJ = yClass.declaredMethods.firstOrNull {
                it.name == "j" && it.parameterTypes.isEmpty()
            } ?: return@runCatching

            val fieldD = yClass.getDeclaredField("d").apply { isAccessible = true }
            val fieldH = yClass.getDeclaredField("h").apply { isAccessible = true }

            methodJ.hookAfter {
                val instance = thisObject ?: return@hookAfter
                val btn = fieldD.get(instance) as? FrameLayout ?: return@hookAfter
                if (btn.visibility != View.VISIBLE || !btn.isEnabled || !btn.isClickable || btn.isSelected) {
                    return@hookAfter
                }

                val mediaId = fieldH.get(instance) as? String ?: return@hookAfter
                if (mediaId.isEmpty() || lastClickedMediaId[instance] == mediaId) {
                    return@hookAfter
                }

                lastClickedMediaId[instance] = mediaId
                btn.post {
                    if (btn.visibility == View.VISIBLE && btn.isEnabled && btn.isClickable && !btn.isSelected) {
                        btn.performClick()
                        WeLogger.i(TAG, "已自动勾选「实况」: mediaId=$mediaId")
                    }
                }
            }
        }.onFailure {
            WeLogger.w(TAG, "Hook v14.y 失败", it)
        }
    }

    override fun onDisable() {
        lastClickedMediaId.clear()
    }
}
