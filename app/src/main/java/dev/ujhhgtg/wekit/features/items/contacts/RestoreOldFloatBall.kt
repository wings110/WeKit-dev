package dev.ujhhgtg.wekit.features.items.contacts

import android.os.Looper
import android.view.View
import android.widget.ImageView
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.HookCallback
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.HostInfo
import dev.ujhhgtg.wekit.utils.TargetProcess
import dev.ujhhgtg.wekit.utils.TargetProcesses
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookDirectly
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method

object RestoreOldFloatBall : SwitchFeature() {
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

    private const val CLASS_FLOAT_BALL_SWITCH_UTIL = "gy1.s"
    private const val CLASS_MULTITASK_L2 = "com.tencent.mm.plugin.multitask.l2"
    private const val CLASS_MULTITASK_SERVICE = "com.tencent.mm.plugin.multitask.u2"
    private const val CLASS_MULTITASK_UIC = "com.tencent.mm.plugin.multitask.ui.uic.MultiTaskUIC"
    private const val CLASS_VP1_B = "vp1.b"

    // 复用单例回调，零额外对象分配
    private val returnFalseCallback = object : HookCallback() {
        override fun beforeHookedMethod(param: HookParam) {
            param.result = java.lang.Boolean.FALSE
        }
    }

    // 懒缓存高频反射对象（仅主线程读写，无需 @Volatile）
    private var cachedGetCanSlide: Method? = null
    private var cachedSetCanSlide: Method? = null
    private var cachedGetScreenMethod: Method? = null
    private var cachedTaskListField: Field? = null
    private var cachedIsHeaderOpenMethod: Method? = null
    private var cachedIsVasForegroundMethod: Method? = null

    // 替代 View.setTag，规避 IllegalArgumentException 并零开销判重
    private var lastBoundViewRef: WeakReference<ImageView>? = null
    private var lastBoundUicRef: WeakReference<Any>? = null

    override fun onEnable() {
        val cl = HostInfo.application.classLoader

        // 1. 主进程与小程序子进程均需要的开关 Hook
        hookReturnFalse(cl, CLASS_FLOAT_BALL_SWITCH_UTIL, "a", "b", "c")
        hookReturnFalse(cl, CLASS_MULTITASK_L2, "kk")
        hookReturnFalse(cl, CLASS_MULTITASK_SERVICE, "hk")

        // 2. 以下仅微信主进程存在，跳过小程序子进程以减少启动开销
        if (!TargetProcesses.isInMain) return

        hookReturnFalse(cl, CLASS_VP1_B, "a")

        // 3. 复用 MultiTaskUIC 原生状态判断控制侧滑，同步首页左上角「··」入口显示及点击打开面板事件
        try {
            val uicClass = cl.loadClass(CLASS_MULTITASK_UIC)
            val dField = uicClass.getDeclaredField("d").apply { isAccessible = true }
            val gField = uicClass.getDeclaredField("g").apply { isAccessible = true }
            val hField = uicClass.getDeclaredField("h").apply { isAccessible = true }
            val pField = uicClass.getDeclaredField("p").apply { isAccessible = true }
            val qField = uicClass.getDeclaredField("q").apply { isAccessible = true }
            val yField = uicClass.getDeclaredField("y").apply { isAccessible = true }
            val c8Method = uicClass.getDeclaredMethod("c8")
            val o8Method = uicClass.getDeclaredMethod(
                "o8",
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            val x7Method = uicClass.getDeclaredMethod("X7", Boolean::class.javaPrimitiveType)
            val onResumeMethod = uicClass.getDeclaredMethod("onResume")

            val hasCards: (Any) -> Boolean = { uic ->
                try {
                    val iVar = gField.get(uic)
                    if (iVar == null) {
                        false
                    } else {
                        val getScreen = cachedGetScreenMethod ?: iVar.javaClass.getMethod(
                            "a",
                            Int::class.javaPrimitiveType,
                            String::class.java,
                        ).also { cachedGetScreenMethod = it }
                        val v1Var = getScreen.invoke(iVar, 0, "MultiTaskForMinusScreen")
                        if (v1Var == null) {
                            false
                        } else {
                            val listField = cachedTaskListField ?: v1Var.javaClass.getDeclaredField("g").apply {
                                isAccessible = true
                            }.also { cachedTaskListField = it }
                            val list = listField.get(v1Var) as? Collection<*>
                            list != null && list.isNotEmpty()
                        }
                    }
                } catch (_: Throwable) {
                    false
                }
            }

            val syncEntryDots: (Any, Boolean, Boolean) -> Unit = { uic, inPanel, hasCardsNow ->
                try {
                    val dotsView = hField.get(uic) as? ImageView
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
                                        try {
                                            o8Method.invoke(target, java.lang.Boolean.TRUE, 1)
                                        } catch (_: Throwable) {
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
                } catch (_: Throwable) {
                }
            }

            registerUnhook(x7Method.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    try {
                        val eVar = dField.get(uic) ?: return
                        val inPanel = c8Method.invoke(uic) == java.lang.Boolean.TRUE
                        val hasCardsNow = if (inPanel) false else hasCards(uic)

                        val allowSlide = if (inPanel) {
                            true
                        } else if (hasCardsNow && pField.getInt(uic) != 2 && qField.getInt(uic) == 0) {
                            val yVar = yField.get(uic)
                            if (yVar == null) {
                                true
                            } else {
                                val isHeaderOpenMethod = cachedIsHeaderOpenMethod
                                    ?: yVar.javaClass.getMethod("a").also { cachedIsHeaderOpenMethod = it }
                                val isVasForegroundMethod = cachedIsVasForegroundMethod
                                    ?: yVar.javaClass.getMethod("e").also { cachedIsVasForegroundMethod = it }
                                isHeaderOpenMethod.invoke(yVar) != java.lang.Boolean.TRUE &&
                                    isVasForegroundMethod.invoke(yVar) != java.lang.Boolean.TRUE
                            }
                        } else {
                            false
                        }

                        val eClass = eVar.javaClass
                        val getCanSlide = cachedGetCanSlide ?: eClass.getMethod("getCanSlide")
                            .also { cachedGetCanSlide = it }
                        val currentCanSlide = getCanSlide.invoke(eVar) == java.lang.Boolean.TRUE
                        if (currentCanSlide != allowSlide) {
                            val setCanSlide = cachedSetCanSlide ?: eClass.getMethod(
                                "setCanSlide",
                                Boolean::class.javaPrimitiveType,
                            ).also { cachedSetCanSlide = it }
                            setCanSlide.invoke(eVar, if (allowSlide) java.lang.Boolean.TRUE else java.lang.Boolean.FALSE)
                        }

                        syncEntryDots(uic, inPanel, hasCardsNow)
                    } catch (_: Throwable) {
                    }
                }
            }))

            registerUnhook(onResumeMethod.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    try {
                        val inPanel = c8Method.invoke(uic) == java.lang.Boolean.TRUE
                        val hasCardsNow = if (inPanel) false else hasCards(uic)
                        syncEntryDots(uic, inPanel, hasCardsNow)
                    } catch (_: Throwable) {
                    }
                }
            }))

            WeLogger.i(TAG, "Hooked MultiTaskUIC#X7 & onResume (main process)")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC", e)
        }
    }

    private fun hookReturnFalse(cl: ClassLoader, className: String, vararg methodNames: String) {
        try {
            val clazz = cl.loadClass(className)
            for (name in methodNames) {
                registerUnhook(clazz.getDeclaredMethod(name).hookDirectly(returnFalseCallback))
            }
            WeLogger.i(TAG, "Hooked $className#${methodNames.joinToString("/")} -> false")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook $className", e)
        }
    }

    override fun onDisable() {
        lastBoundViewRef = null
        lastBoundUicRef = null
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
