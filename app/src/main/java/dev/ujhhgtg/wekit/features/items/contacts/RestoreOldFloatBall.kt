package dev.ujhhgtg.wekit.features.items.contacts

import android.os.Looper
import android.view.View
import android.widget.ImageView
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.HookCallback
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.TargetProcess
import dev.ujhhgtg.wekit.utils.TargetProcesses
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookDirectly
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method

object RestoreOldFloatBall : SwitchFeature(), IResolveDex {
    override val technicalId = "恢复旧版浮窗样式"
    override val nameRes = R.string.feature_restore_old_float_ball_name
    override val categoryIds = listOf(FeatureCategoryIds.CONTACTS_GROUPS)
    override val descriptionRes = R.string.feature_restore_old_float_ball_description
    override val defaultEnabled: Boolean = false

    override val targetProcesses: Set<TargetProcess> = setOf(
        TargetProcess.MAIN,
        TargetProcess.APPBRAND,
    )

    private const val TAG = "RestoreOldFloatBall"
    private const val CLASS_MULTITASK_UIC = "com.tencent.mm.plugin.multitask.ui.uic.MultiTaskUIC"

    // 1. FloatBallSwitchUtil
    private val methodFloatBallNewStyle by dexMethod {
        matcher {
            usingStrings("MicroMsg.FloatBallSwitchUtil", "key_float_ball_new_style")
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
        }
    }

    private val methodMultiFloatBallMode by dexMethod {
        matcher {
            usingStrings("MicroMsg.FloatBallSwitchUtil", "multiFloatBallMode: current=")
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
        }
    }

    private val methodMultiFloatBallModeNonMain by dexMethod {
        matcher {
            usingStrings("MicroMsg.FloatBallSwitchUtil", "multiFloatBallModeForNoneMainProcess: ")
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
        }
    }

    // 2. PluginMultiTask
    private val methodMultiTaskStarMigration by dexMethod {
        matcher {
            declaredClass {
                usingStrings("MicroMsg.MultiTask.PluginMultiTask", "multitask_star_migration_enable")
            }
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
            addInvoke { name = "getBoolean" }
            addInvoke {
                paramCount(0)
                returnType(Boolean::class.javaPrimitiveType!!)
                addInvoke { name = "getBoolean" }
            }
        }
    }

    // 3. PluginMultiTaskService
    private val methodMultiTaskServiceHk by dexMethod {
        matcher {
            declaredClass {
                usingStrings("MicroMsg.MultiTask.PluginMultiTaskService")
            }
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
            addInvoke { name = "getBoolean" }
        }
    }

    // 4. MultiTaskUIC（类名不混淆，内部全部按特征动态匹配，无混淆名硬编码）
    private val methodMultiTaskUicShowPanel by dexMethod {
        matcher {
            declaredClass = CLASS_MULTITASK_UIC
            usingStrings("showPanel, smoothScroll:")
            paramCount(2)
            returnType(Boolean::class.javaPrimitiveType!!)
        }
    }

    private val methodMultiTaskUicEnableSlide by dexMethod {
        matcher {
            declaredClass = CLASS_MULTITASK_UIC
            usingStrings("enableSlide: ")
            paramCount(1)
            paramTypes("boolean")
            returnType(Void.TYPE)
        }
    }

    private val methodMultiTaskUicIsInPanel by dexMethod {
        matcher {
            declaredClass = CLASS_MULTITASK_UIC
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
            addInvoke { name = "getCurItem" }
        }
    }

    private val methodMultiTaskUicHasCards by dexMethod {
        matcher {
            declaredClass = CLASS_MULTITASK_UIC
            usingStrings("MultiTaskForMinusScreen")
            paramCount(0)
            returnType(Boolean::class.javaPrimitiveType!!)
        }
    }

    private val returnFalseCallback = object : HookCallback() {
        override fun beforeHookedMethod(param: HookParam) {
            param.result = java.lang.Boolean.FALSE
        }
    }

    private var panelField: Field? = null
    private var dotsViewField: Field? = null
    private var showPanelMethod: Method? = null
    private var isInPanelMethod: Method? = null
    private var hasCardsMethod: Method? = null
    private var getCanSlideMethod: Method? = null
    private var setCanSlideMethod: Method? = null

    // 记录最近一次 enableSlide(boolean) 传入的布尔值：
    // 微信原生 HomeUITabChangeEvent 在切到主页时调用 enableSlide(true)，切到通讯录/发现/我时调用 enableSlide(false)
    @Volatile
    private var isOnHomeTab: Boolean = true

    private var lastBoundViewRef: WeakReference<ImageView>? = null
    private var lastBoundUicRef: WeakReference<Any>? = null

    private val dotsClickListener = View.OnClickListener {
        val target = lastBoundUicRef?.get() ?: return@OnClickListener
        val showMethod = showPanelMethod ?: return@OnClickListener
        try {
            showMethod.invoke(target, java.lang.Boolean.TRUE, 1)
        } catch (_: Throwable) {
        }
    }

    private val enableSlideCallback = object : HookCallback() {
        override fun afterHookedMethod(param: HookParam) {
            val uic = param.thisObject ?: return
            val allowFromNative = param.args.firstOrNull() as? Boolean ?: return
            isOnHomeTab = allowFromNative
            syncSlideAndDots(uic)
        }
    }

    // 面板状态切换回调（对应 MultiTaskUIC.c4(View, State, State)）
    private val panelStateChangedCallback = object : HookCallback() {
        override fun afterHookedMethod(param: HookParam) {
            val uic = param.thisObject ?: return
            val prev = param.args.getOrNull(1)
            val next = param.args.getOrNull(2)
            if (prev != next) {
                syncSlideAndDots(uic)
            }
        }
    }

    private fun syncSlideAndDots(uic: Any) {
        try {
            val panelObj = panelField?.get(uic) ?: return
            val inPanel = isInPanelMethod?.invoke(uic) == java.lang.Boolean.TRUE
            val hasCardsNow = !inPanel && hasCardsMethod?.invoke(uic) == java.lang.Boolean.TRUE

            // 仅在「面板内」或「有浮窗卡片且处于微信主页 Tab」时允许右滑
            val allowSlide = inPanel || (hasCardsNow && isOnHomeTab)

            val getCanSlide = getCanSlideMethod
            val setCanSlide = setCanSlideMethod
            if (getCanSlide != null && setCanSlide != null) {
                val currentCanSlide = getCanSlide.invoke(panelObj) == java.lang.Boolean.TRUE
                if (currentCanSlide != allowSlide) {
                    setCanSlide.invoke(
                        panelObj,
                        if (allowSlide) java.lang.Boolean.TRUE else java.lang.Boolean.FALSE
                    )
                }
            }

            // 两个点严格只在「非面板内 && 有浮窗卡片 && 处于微信主页 Tab」时显示
            val dotsView = dotsViewField?.get(uic) as? ImageView ?: return
            val shouldShow = !inPanel && hasCardsNow && isOnHomeTab
            if (Looper.myLooper() === Looper.getMainLooper()) {
                applyDotsUi(dotsView, uic, shouldShow)
            } else {
                dotsView.post { applyDotsUi(dotsView, uic, shouldShow) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun applyDotsUi(dotsView: ImageView, uic: Any, shouldShow: Boolean) {
        if (shouldShow) {
            if (dotsView.visibility != View.VISIBLE) dotsView.visibility = View.VISIBLE
            if (dotsView.alpha != 1.0f) dotsView.alpha = 1.0f
            if (lastBoundViewRef?.get() !== dotsView || lastBoundUicRef?.get() !== uic) {
                lastBoundViewRef = WeakReference(dotsView)
                lastBoundUicRef = WeakReference(uic)
                dotsView.setOnClickListener(dotsClickListener)
            }
        } else {
            if (dotsView.alpha != 0.0f) dotsView.alpha = 0.0f
            if (dotsView.isClickable) {
                dotsView.isClickable = false
                dotsView.setOnClickListener(null)
                lastBoundViewRef = null
                lastBoundUicRef = null
            }
        }
    }

    override fun onEnable() {
        // 1. 主进程与小程序子进程均需要的 5 个开关 Hook
        try {
            registerUnhook(methodFloatBallNewStyle.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiFloatBallMode.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiFloatBallModeNonMain.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiTaskStarMigration.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiTaskServiceHk.method.hookDirectly(returnFalseCallback))
            WeLogger.i(TAG, "Hooked float ball switch methods -> false")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook float ball switch methods", e)
        }

        // 2. 以下仅微信主进程存在
        if (!TargetProcesses.isInMain) return

        try {
            val showMethod = methodMultiTaskUicShowPanel.method
            val enableSlideMethod = methodMultiTaskUicEnableSlide.method
            val inPanelMethod = methodMultiTaskUicIsInPanel.method
            val cardsMethod = try {
                methodMultiTaskUicHasCards.method
            } catch (_: Throwable) {
                null
            }
            val uicClass = showMethod.declaringClass

            // 过滤掉基础类型与系统/Kotlin 类，减少无效反射扫描
            val foundPanelField = uicClass.declaredFields.firstOrNull { field ->
                val t = field.type
                if (t.isPrimitive || t.isArray) return@firstOrNull false
                val n = t.name
                if (n.startsWith("java.") || n.startsWith("android.") || n.startsWith("kotlin.")) {
                    return@firstOrNull false
                }
                t.methods.any { it.name == "setCanSlide" && it.parameterTypes.size == 1 }
            }?.apply { isAccessible = true }
                ?: error("panelField (with setCanSlide) not found in $CLASS_MULTITASK_UIC")

            val foundDotsField = uicClass.declaredFields.firstOrNull {
                it.type == ImageView::class.java
            }?.apply { isAccessible = true }
                ?: error("dotsViewField (ImageView) not found in $CLASS_MULTITASK_UIC")

            val panelType = foundPanelField.type
            getCanSlideMethod = panelType.getMethod("getCanSlide")
            setCanSlideMethod = panelType.getMethod("setCanSlide", Boolean::class.javaPrimitiveType)
            panelField = foundPanelField
            dotsViewField = foundDotsField
            showPanelMethod = showMethod
            isInPanelMethod = inPanelMethod
            hasCardsMethod = cardsMethod

            registerUnhook(enableSlideMethod.hookDirectly(enableSlideCallback))

            // 按签名动态定位状态切换方法 c4(View, prevState, newState)（无混淆名硬编码）
            val stateChangedMethod = uicClass.declaredMethods.firstOrNull { m ->
                m.parameterTypes.size == 3 &&
                    m.parameterTypes[0] == View::class.java &&
                    m.parameterTypes[1].isEnum &&
                    m.parameterTypes[2] == m.parameterTypes[1] &&
                    m.returnType == Void.TYPE
            }
            if (stateChangedMethod != null) {
                registerUnhook(stateChangedMethod.hookDirectly(panelStateChangedCallback))
            }

            WeLogger.i(TAG, "Hooked MultiTaskUIC dynamically (main process, zero hardcode)")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC", e)
        }
    }

    override fun onDisable() {
        panelField = null
        dotsViewField = null
        showPanelMethod = null
        isInPanelMethod = null
        hasCardsMethod = null
        getCanSlideMethod = null
        setCanSlideMethod = null
        isOnHomeTab = true
        lastBoundViewRef = null
        lastBoundUicRef = null
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
