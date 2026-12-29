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

    private var cachedGetCanSlide: Method? = null
    private var cachedSetCanSlide: Method? = null
    private var lastBoundViewRef: WeakReference<ImageView>? = null
    private var lastBoundUicRef: WeakReference<Any>? = null

    override fun onEnable() {
        // 1. 主进程与小程序子进程均需要的开关 Hook
        runCatching {
            registerUnhook(methodFloatBallNewStyle.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiFloatBallMode.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiFloatBallModeNonMain.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiTaskStarMigration.method.hookDirectly(returnFalseCallback))
            registerUnhook(methodMultiTaskServiceHk.method.hookDirectly(returnFalseCallback))
            WeLogger.i(TAG, "Hooked float ball switch methods -> false")
        }.onFailure {
            WeLogger.w(TAG, "Failed to hook float ball switch methods", it)
        }

        // 2. 以下仅微信主进程存在
        if (!TargetProcesses.isInMain) return

        try {
            val showPanelMethod = methodMultiTaskUicShowPanel.method
            val enableSlideMethod = methodMultiTaskUicEnableSlide.method
            val isInPanelMethod = methodMultiTaskUicIsInPanel.method
            val hasCardsMethod = runCatching { methodMultiTaskUicHasCards.method }.getOrNull()
            val uicClass = showPanelMethod.declaringClass

            // 按类型动态定位字段，彻底消除硬编码短字段名 d/g/h/p/q/y
            val panelField: Field = uicClass.declaredFields.firstOrNull { field ->
                field.type.methods.any { it.name == "setCanSlide" && it.parameterTypes.size == 1 }
            }?.apply { isAccessible = true }
                ?: error("panelField (with setCanSlide) not found in $CLASS_MULTITASK_UIC")

            val dotsViewField: Field = uicClass.declaredFields.firstOrNull {
                it.type == ImageView::class.java
            }?.apply { isAccessible = true }
                ?: error("dotsViewField (ImageView) not found in $CLASS_MULTITASK_UIC")

            val onResumeMethod = uicClass.getDeclaredMethod("onResume")

            val syncEntryDots: (Any, Boolean, Boolean) -> Unit = { uic, inPanel, hasCardsNow ->
                val dotsView = dotsViewField.get(uic) as? ImageView
                if (dotsView != null) {
                    val shouldShow = !inPanel && hasCardsNow
                    val applyUi = {
                        if (shouldShow) {
                            if (dotsView.visibility != View.VISIBLE) dotsView.visibility = View.VISIBLE
                            if (dotsView.alpha != 1.0f) dotsView.alpha = 1.0f

                            if (lastBoundViewRef?.get() !== dotsView || lastBoundUicRef?.get() !== uic) {
                                lastBoundViewRef = WeakReference(dotsView)
                                val uicRef = WeakReference(uic)
                                lastBoundUicRef = uicRef
                                dotsView.setOnClickListener {
                                    val target = uicRef.get() ?: return@setOnClickListener
                                    runCatching {
                                        showPanelMethod.invoke(target, java.lang.Boolean.TRUE, 1)
                                    }
                                }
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

                    if (Looper.myLooper() === Looper.getMainLooper()) {
                        applyUi()
                    } else {
                        dotsView.post(applyUi)
                    }
                }
            }

            registerUnhook(enableSlideMethod.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    runCatching {
                        val panelObj = panelField.get(uic) ?: return
                        val inPanel = isInPanelMethod.invoke(uic) == java.lang.Boolean.TRUE
                        val hasCardsNow = if (inPanel) {
                            false
                        } else {
                            (hasCardsMethod?.invoke(uic) as? Boolean) == true
                        }

                        val allowSlide = inPanel || (hasCardsNow && (param.args.getOrNull(0) as? Boolean ?: true))
                        val panelClass = panelObj.javaClass
                        val getCanSlide = cachedGetCanSlide ?: panelClass.getMethod("getCanSlide")
                            .also { cachedGetCanSlide = it }
                        val currentCanSlide = getCanSlide.invoke(panelObj) == java.lang.Boolean.TRUE
                        if (currentCanSlide != allowSlide) {
                            val setCanSlide = cachedSetCanSlide ?: panelClass.getMethod(
                                "setCanSlide",
                                Boolean::class.javaPrimitiveType,
                            ).also { cachedSetCanSlide = it }
                            setCanSlide.invoke(panelObj, if (allowSlide) java.lang.Boolean.TRUE else java.lang.Boolean.FALSE)
                        }

                        syncEntryDots(uic, inPanel, hasCardsNow)
                    }
                }
            }))

            registerUnhook(onResumeMethod.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    runCatching {
                        val inPanel = isInPanelMethod.invoke(uic) == java.lang.Boolean.TRUE
                        val hasCardsNow = if (inPanel) {
                            false
                        } else {
                            (hasCardsMethod?.invoke(uic) as? Boolean) == true
                        }
                        syncEntryDots(uic, inPanel, hasCardsNow)
                    }
                }
            }))

            WeLogger.i(TAG, "Hooked MultiTaskUIC dynamically (main process)")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC", e)
        }
    }

    override fun onDisable() {
        lastBoundViewRef = null
        lastBoundUicRef = null
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
