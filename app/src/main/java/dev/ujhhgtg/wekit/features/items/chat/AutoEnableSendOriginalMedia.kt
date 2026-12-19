package dev.ujhhgtg.wekit.features.items.chat

import android.app.Activity
import dev.ujhhgtg.reflekt.utils.toClass
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature

object AutoEnableSendOriginalMedia : SwitchFeature() {
    override val technicalId = "自动启用发送原图"
    override val nameRes = R.string.feature_auto_enable_send_original_media_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_auto_enable_send_original_media_description

    private const val ALBUM_PREVIEW_UI = "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI"
    private const val IMAGE_PREVIEW_UI = "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI"

    override fun onEnable() {
        // 1. 适配相册选择页 (AlbumPreviewUI)
        runCatching {
            val clazz = ALBUM_PREVIEW_UI.toClass()
            clazz.getDeclaredMethod("initView").hookAfter {
                val activity = thisObject as Activity
                // 先修改 Intent，防止后续其他逻辑再读 Intent
                activity.intent?.apply {
                    putExtra("send_raw_img", true)
                    putExtra("key_send_raw_image", true)
                }
                // 直接修改原图状态字段 E = true
                clazz.getDeclaredField("E").apply { isAccessible = true }.set(activity, true)
                // 调用刷新原图按钮图标的方法 v9(true)
                clazz.getDeclaredMethod("v9", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                    .invoke(activity, true)
            }
        }

        // 2. 适配大图预览页 (ImagePreviewUI)
        runCatching {
            val clazz = IMAGE_PREVIEW_UI.toClass()
            clazz.getDeclaredMethod("initView").hookAfter {
                val activity = thisObject as Activity
                activity.intent?.putExtra("send_raw_img", true)
                // 直接修改原图状态字段 q = true
                clazz.getDeclaredField("q").apply { isAccessible = true }.set(activity, true)
                // 调用刷新原图按钮图标的方法 Q8(true)
                clazz.getDeclaredMethod("Q8", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                    .invoke(activity, true)
            }
        }
    }
}
