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
        // 1. 兼容旧版微信相册与预览页
        listOf(
            "com.tencent.mm.plugin.gallery.ui.AlbumPreviewUI",
            "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI"
        ).forEach { className ->
            runCatching {
                className.toClass().hookBeforeOnCreate {
                    val activity = thisObject as Activity
                    activity.intent?.apply {
                        putExtra("send_raw_img", true)
                        putExtra("key_send_raw_image", true)
                    }
                }
            }
        }

        // 2. 适配微信 8.0.81 新版相册 (LocalMediaPickerUI -> y14.s1)
        runCatching {
            val s1Class = "y14.s1".toClass()
            val methodA = s1Class.declaredMethods.firstOrNull {
                it.name == "a" && it.parameterTypes.size == 2
            } ?: return@runCatching

            methodA.hookAfter {
                val sendBarView = runCatching {
                    // this.d.invoke() 返回 LocalMediaPickerSendBarView
                    val fieldD = s1Class.getDeclaredField("d").apply { isAccessible = true }
                    val fn0 = fieldD.get(thisObject) ?: return@runCatching null
                    fn0.javaClass.getMethod("invoke").invoke(fn0) as? View
                }.getOrNull() ?: return@hookAfter

                sendBarView.post {
                    runCatching {
                        val checkBox = sendBarView.findViewById<View>(0x7f0a4ff7) ?: return@post
                        // WeCheckBox 继承自 CompoundButton/CheckBox，支持 isChecked
                        val isChecked = (checkBox as? CheckBox)?.isChecked
                            ?: checkBox.javaClass.getMethod("isChecked").invoke(checkBox) as? Boolean
                            ?: false
                        if (!isChecked) {
                            // 触发原图容器点击事件，走微信原生状态更新逻辑
                            (checkBox.parent as? View)?.performClick() ?: checkBox.performClick()
                        }
                    }
                }
            }
        }
    }
}
