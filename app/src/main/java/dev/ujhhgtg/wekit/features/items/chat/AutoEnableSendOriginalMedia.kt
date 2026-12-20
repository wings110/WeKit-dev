package dev.ujhhgtg.wekit.features.items.chat

import android.app.Activity
import android.view.View
import android.widget.CheckBox
import dev.ujhhgtg.reflekt.utils.toClass
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature

object AutoEnableSendOriginalMedia : SwitchFeature() {
    override val technicalId = "自动启用发送原图"
    override val nameRes = R.string.feature_auto_enable_send_original_media_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_auto_enable_send_original_media_description

    override fun onEnable() {
        // 1. 适配截屏快捷发送 / 旧版预览页 (ImagePreviewUI)
        runCatching {
            "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI".toClass().hookBeforeOnCreate {
                val activity = thisObject as Activity
                activity.intent?.apply {
                    putExtra("send_raw_img", true)
                    putExtra("key_send_raw_image", true)
                }
            }
        }

        // 2. 适配微信 8.0.81 新版相册 (LocalMediaPickerUI -> y14.s1)
        runCatching {
            val s1Class = "y14.s1".toClass()
            val methodA = s1Class.declaredMethods.firstOrNull {
                it.name == "a" && it.parameterTypes.size == 2
            } ?: return@runCatching

            val fieldD = s1Class.getDeclaredField("d").apply { isAccessible = true }

            methodA.hookAfter {
                val sendBarView = runCatching {
                    val fn0 = fieldD.get(thisObject) ?: return@runCatching null
                    fn0.javaClass.getMethod("invoke").invoke(fn0) as? View
                }.getOrNull() ?: return@hookAfter

                sendBarView.post {
                    runCatching {
                        val checkBox = sendBarView.findViewById<View>(0x7f0a4ff7) ?: return@post
                        val isChecked = (checkBox as? CheckBox)?.isChecked
                            ?: checkBox.javaClass.getMethod("isChecked").invoke(checkBox) as? Boolean
                            ?: false
                        if (!isChecked) {
                            (checkBox.parent as? View)?.performClick() ?: checkBox.performClick()
                        }
                    }
                }
            }
        }
    }
}
