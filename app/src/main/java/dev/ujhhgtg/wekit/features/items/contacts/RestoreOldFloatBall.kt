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

    // 1. FloatBallSwitchUtil (gy1.s)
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

    // 2. PluginMultiTask (l2.Fk / 原 kk) —— 纯特征匹配，零硬编码类名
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

    // 3. PluginMultiTaskService (u2.hk)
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

    // 4. MultiTaskUIC 内部混淆方法（类名本身不混淆）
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

    // 运行期零查找缓存（全部在 onEnable 阶段一次性初始化）
    private var panelField: Field? = null
    private var dotsViewField: Field? = null
    private var showPanelMethod: Method? = null
    private var isInPanelMethod: Method? = null
    private var hasCardsMethod: Method? = null
    private var getCanSlideMethod: Method? = null
    private var setCanSlideMethod: Method? = null

    private var lastBoundViewRef: WeakReference<ImageView>? = null
    private var lastBoundUicRef: WeakReference<Any>? = null

    // 记录最近一次原生 a8(boolean) 的判定结果；启动默认在微信主页 (Tab 0)
    @Volatile
    private var lastIsHomeTab: Boolean = true

    // 单例点击监听器，避免重复创建匿名对象
    private val dotsClickListener = View.OnClickListener {
        val target = lastBoundUicRef?.get() ?: return@OnClickListener
        val showMethod = showPanelMethod ?: return@OnClickListener
        try {
            showMethod.invoke(target, java.lang.Boolean.TRUE, 1)
        } catch (_: Throwable) {
        }
    }

    // 在 MultiTaskUIC.java 中，a8(boolean) 是唯一调用 eVar.setCanSlide(...) 的地方
    private val enableSlideCallback = object : HookCallback() {
        override fun afterHookedMethod(param: HookParam) {
            val uic = param.thisObject ?: return
            val args = param.args
            if (args.isNotEmpty()) {
                val arg = args[0] as? Boolean
                if (arg != null && lastIsHomeTab != arg) {
                    lastIsHomeTab = arg
                }
            }
            syncSlideAndDots(uic, lastIsHomeTab)
        }
    }

    private val onResumeCallback = object : HookCallback() {
        override fun afterHookedMethod(param: HookParam) {
            val uic = param.thisObject ?: return
            // 回到主界面（例如小程序最小化）时，用最近一次的 Tab 状态同步 canSlide 和左上角两个点
            syncSlideAndDots(uic, lastIsHomeTab)
        }
    }

    private fun syncSlideAndDots(uic: Any, isHomeTab: Boolean) {
        try {
            val panelObj = panelField?.get(uic) ?: return
            val inPanel = isInPanelMethod?.invoke(uic) == java.lang.Boolean.TRUE
            val hasCardsNow = !inPanel && hasCardsMethod?.invoke(uic) == java.lang.Boolean.TRUE

            // 仅在「面板内」或「主页(Tab 0)且存在浮窗卡片」时允许右滑
            val allowSlide = inPanel || (hasCardsNow && isHomeTab)
            val getCanSlide = getCanSlideMethod
            val setCanSlide = setCanSlideMethod
            if (getCanSlide != null && setCanSlide != null) {
                val currentCanSlide = getCanSlide.invoke(panelObj) == java.lang.Boolean.TRUE
                // 临时诊断日志：若确认首次主页仍无法右滑，查看 isHome / hasCards / allow / prevCanSlide 即可定案；验证完成后可删除
                WeLogger.i(TAG, "sync: isHome=$isHomeTab inPanel=$inPanel hasCards=$hasCardsNow allow=$allowSlide prevCanSlide=$currentCanSlide")
                if (currentCanSlide != allowSlide) {
                    setCanSlide.invoke(
                        panelObj,
                        if (allowSlide) java.lang.Boolean.TRUE else java.lang.Boolean.FALSE
                    )
                }
            }

            val dotsView = dotsViewField?.get(uic) as? ImageView ?: return
            val shouldShow = !inPanel && hasCardsNow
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
        // 1. 主进程与小程序子进程均需要的开关 Hook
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

            // 按类型动态定位字段，零硬编码短字段名
            val foundPanelField = uicClass.declaredFields.firstOrNull { field ->
                field.type.methods.any { it.name == "setCanSlide" && it.parameterTypes.size == 1 }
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

            val onResumeMethod = uicClass.getDeclaredMethod("onResume")
            registerUnhook(enableSlideMethod.hookDirectly(enableSlideCallback))
            registerUnhook(onResumeMethod.hookDirectly(onResumeCallback))

            WeLogger.i(TAG, "Hooked MultiTaskUIC dynamically (main process)")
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
        lastBoundViewRef = null
        lastBoundUicRef = null
        lastIsHomeTab = true
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
