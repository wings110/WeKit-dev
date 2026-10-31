package dev.ujhhgtg.wekit.features.api.ui

import android.text.Editable
import android.text.TextWatcher
import com.tencent.mm.pluginsdk.ui.chat.ChatFooter
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.api.ui.WeChatInputBarApi.addListener
import dev.ujhhgtg.wekit.features.core.ApiFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.utils.WeLogger
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 聊天输入栏监听服务。
 *
 * 监听聊天界面输入栏的文本变化事件，其他功能可通过 [addListener] 注册实现
 * [IInputBarListener] 接口的监听器来接收文本变化通知。
 */
object WeChatInputBarApi : ApiFeature() {

    override val technicalId = "聊天输入栏监听服务"
    override val nameRes = R.string.feature_we_chat_input_bar_api_name
    override val categoryIds = listOf(FeatureCategoryIds.API)
    override val descriptionRes = R.string.feature_we_chat_input_bar_api_description

    fun interface IInputBarListener {
        fun onTextChanged(chatFooter: ChatFooter, text: String)
    }

    private const val TAG = "WeChatInputBarApi"

    private val listeners = CopyOnWriteArrayList<IInputBarListener>()
    private val hookedFooters = Collections.newSetFromMap(WeakHashMap<ChatFooter, Boolean>())

    // ==========================================
    // 效能優化：對輸入欄文本監聽事件進行全局反射緩存
    // ==========================================
    private var inputEditTextExposedField: java.lang.reflect.Field? = null
    private var addTextChangedListenerMethod: java.lang.reflect.Method? = null

    fun addListener(listener: IInputBarListener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: IInputBarListener) {
        listeners.remove(listener)
    }

    override fun onEnable() {
        ChatFooter::class.java.reflekt()
            .firstMethod { name = "onAttachedToWindow"; parameterCount = 0 }
            .hookAfter {
                val chatFooter = thisObject as ChatFooter

                if (!hookedFooters.add(chatFooter)) return@hookAfter

                // 使用反射緩存避免每次打開對話時重新掃描 ChatFooter
                if (inputEditTextExposedField == null) {
                    inputEditTextExposedField = chatFooter.reflekt().firstField {
                        type { clazz ->
                            clazz.isInterface && clazz.declaredMethods.any { it.name == "addTextChangedListener" }
                        }
                    }.field.apply { isAccessible = true }
                }
                val fieldInstance = inputEditTextExposedField!!.get(chatFooter)!!
                
                if (addTextChangedListenerMethod == null) {
                    addTextChangedListenerMethod = fieldInstance.reflekt().firstMethod {
                        name = "addTextChangedListener"
                        superclass()
                    }.method.apply { isAccessible = true }
                }
                
                addTextChangedListenerMethod!!.invoke(fieldInstance, object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        val text = s?.toString() ?: ""
                        for (listener in listeners) {
                            try {
                                listener.onTextChanged(chatFooter, text)
                            } catch (e: Throwable) {
                                WeLogger.e(TAG, "input bar listener callback failed", e)
                            }
                        }
                    }
                })

                WeLogger.d(TAG, "attached text watcher to ${fieldInstance.javaClass.name}")
            }
    }

    override fun onDisable() {
        listeners.clear()
    }
}
