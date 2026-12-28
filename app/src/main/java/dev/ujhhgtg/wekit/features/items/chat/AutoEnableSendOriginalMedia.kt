package dev.ujhhgtg.wekit.features.items.chat

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import dev.ujhhgtg.reflekt.utils.toClass
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.WeLogger
import java.lang.reflect.Field
import java.lang.reflect.Method

object AutoEnableSendOriginalMedia : SwitchFeature(), IResolveDex {

    private const val TAG = "AutoEnableSendOriginalMedia"

    override val technicalId = "自动启用发送原图"
    override val nameRes = R.string.feature_auto_enable_send_original_media_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_auto_enable_send_original_media_description

    private val methodInitSendBar by dexMethod {
        matcher {
            paramCount(2)
            returnType(Void.TYPE)
            addInvoke {
                declaredClass = "com.tencent.mm.plugin.picker.chrome.LocalMediaPickerSendBarView"
                name = "setCenterContent"
            }
            addInvoke {
                declaredClass = "com.tencent.mm.plugin.picker.chrome.LocalMediaPickerSendBarView"
                name = "setRightClickListener"
            }
        }
    }

    @Volatile
    private var cachedSendBarProviderField: Field? = null

    @Volatile
    private var cachedInvokeMethod: Method? = null

    @Volatile
    private var cachedIsCheckedMethod: Method? = null

    @Volatile
    private var cachedCheckBoxId: Int = View.NO_ID

    override fun onEnable() {
        // 1. 适配截屏快捷发送 / 旧版预览页 (ImagePreviewUI)
        try {
            "com.tencent.mm.plugin.gallery.ui.ImagePreviewUI".toClass().hookBeforeOnCreate {
                val activity = thisObject as? Activity ?: return@hookBeforeOnCreate
                activity.intent?.apply {
                    putExtra("send_raw_img", true)
                    putExtra("key_send_raw_image", true)
                }
            }
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Hook ImagePreviewUI failed", e)
        }

        // 2. 适配新版相册 (LocalMediaPickerUI) —— 动态解析，不再硬编码 y14.s1 和 0x7f0a4ff7
        try {
            val method = methodInitSendBar.method
            val targetClass = method.declaringClass

            method.hookAfter {
                val instance = thisObject ?: return@hookAfter
                val fn0Field = cachedSendBarProviderField ?: targetClass.declaredFields
                    .firstOrNull {
                        it.type.name.startsWith("kotlin.jvm.functions.Function0") ||
                            it.type.methods.any { m -> m.name == "invoke" && m.parameterCount == 0 }
                    }
                    ?.apply { isAccessible = true }
                    ?.also { cachedSendBarProviderField = it }
                    ?: return@hookAfter

                val fn0 = fn0Field.get(instance) ?: return@hookAfter
                val invokeMethod = cachedInvokeMethod
                    ?: fn0.javaClass.getMethod("invoke").also { cachedInvokeMethod = it }
                val sendBarView = invokeMethod.invoke(fn0) as? View ?: return@hookAfter

                sendBarView.post {
                    try {
                        val checkBox = (if (cachedCheckBoxId != View.NO_ID) {
                            sendBarView.findViewById(cachedCheckBoxId)
                        } else null) ?: findWeCheckBox(sendBarView)?.also {
                            if (it.id != View.NO_ID) cachedCheckBoxId = it.id
                        } ?: return@post

                        val isChecked = if (checkBox is CompoundButton) {
                            checkBox.isChecked
                        } else {
                            val m = cachedIsCheckedMethod
                                ?: checkBox.javaClass.getMethod("isChecked").also { cachedIsCheckedMethod = it }
                            m.invoke(checkBox) as? Boolean ?: false
                        }
                        if (!isChecked) {
                            (checkBox.parent as? View)?.performClick() ?: checkBox.performClick()
                        }
                    } catch (e: Throwable) {
                        WeLogger.w(TAG, "Auto check original media failed", e)
                    }
                }
            }
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Hook LocalMediaPickerSendBarView failed", e)
        }
    }

    /** 递归查找底部栏里的 WeCheckBox（替代硬编码 0x7f0a4ff7） */
    private fun findWeCheckBox(view: View): View? {
        if (view.javaClass.name == "com.tencent.mm.ui.base.WeCheckBox" || view is CompoundButton) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findWeCheckBox(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
