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
            param.result = false
        }
    }

    // 懒缓存高频反射对象（仅主线程读写，无需 @Volatile）
    private var cachedSetCanSlide: Method? = null
    private var cachedGetScreenMethod: Method? = null
    private var cachedTaskListField: Field? = null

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

        // 3. 放开 MultiTaskUIC#X7 侧滑，同步首页左上角「··」入口显示及点击打开面板事件
        runCatching {
            val uicClass = cl.loadClass(CLASS_MULTITASK_UIC)
            val dField = uicClass.getDeclaredField("d").apply { isAccessible = true }
            val gField = uicClass.getDeclaredField("g").apply { isAccessible = true }
            val hField = uicClass.getDeclaredField("h").apply { isAccessible = true }
            val c8Method = uicClass.getDeclaredMethod("c8")
            val o8Method = uicClass.getDeclaredMethod(
                "o8",
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            val x7Method = uicClass.getDeclaredMethod("X7", Boolean::class.javaPrimitiveType)
            val onResumeMethod = uicClass.getDeclaredMethod("onResume")

            val hasCards: (Any) -> Boolean = { uic ->
                runCatching {
                    val iVar = gField.get(uic) ?: return@runCatching false
                    val getScreen = cachedGetScreenMethod ?: iVar.javaClass.getMethod(
                        "a",
                        Int::class.javaPrimitiveType,
                        String::class.java,
                    ).also { cachedGetScreenMethod = it }
                    val v1Var = getScreen.invoke(iVar, 0, "MultiTaskForMinusScreen")
                        ?: return@runCatching false
                    val listField = cachedTaskListField ?: v1Var.javaClass.getDeclaredField("g").apply {
                        isAccessible = true
                    }.also { cachedTaskListField = it }
                    val list = listField.get(v1Var) as? Collection<*>
                    list != null && list.isNotEmpty()
                }.getOrDefault(false)
            }

            val syncEntryDots: (Any) -> Unit = { uic ->
                runCatching {
                    val dotsView = hField.get(uic) as? ImageView ?: return@runCatching
                    val shouldShow = hasCards(uic) &&
                        (runCatching { c8Method.invoke(uic) as? Boolean }.getOrNull() != true)

                    val applyUi = {
                        if (shouldShow) {
                            if (dotsView.visibility != View.VISIBLE) dotsView.visibility = View.VISIBLE
                            if (dotsView.alpha != 1.0f) dotsView.alpha = 1.0f

                            if (lastBoundViewRef?.get() !== dotsView || lastBoundUicRef?.get() !== uic) {
                                lastBoundViewRef = WeakReference(dotsView)
                                val uicRef = WeakReference(uic)
                                lastBoundUicRef = uicRef
                                dotsView.setOnClickListener {
                                    uicRef.get()?.let { target ->
                                        runCatching { o8Method.invoke(target, true, 1) }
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

                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        applyUi()
                    } else {
                        dotsView.post(applyUi)
                    }
                }
            }

            registerUnhook(x7Method.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    val eVar = dField.get(uic) ?: return

                    val origCanSlide = param.args.firstOrNull() as? Boolean ?: false
                    val hasCardsNow = hasCards(uic)
                    val isC8True = runCatching { c8Method.invoke(uic) as? Boolean }.getOrNull() == true
                    val allowSlide = origCanSlide && hasCardsNow

                    WeLogger.d(
                        TAG,
                        "X7 origCanSlide=$origCanSlide hasCards=$hasCardsNow c8=$isC8True -> allowSlide=$allowSlide",
                    )

                    val setCanSlide = cachedSetCanSlide ?: eVar.javaClass.getMethod(
                        "setCanSlide",
                        Boolean::class.javaPrimitiveType,
                    ).also { cachedSetCanSlide = it }
                    setCanSlide.invoke(eVar, allowSlide)

                    syncEntryDots(uic)
                }
            }))

            registerUnhook(onResumeMethod.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    val hasCardsNow = hasCards(uic)
                    val isC8True = runCatching { c8Method.invoke(uic) as? Boolean }.getOrNull() == true
                    WeLogger.d(TAG, "onResume hasCards=$hasCardsNow c8=$isC8True")
                    syncEntryDots(uic)
                }
            }))

            WeLogger.i(TAG, "Hooked MultiTaskUIC#X7 & onResume (main process)")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC", e)
        }
    }

    private fun hookReturnFalse(cl: ClassLoader, className: String, vararg methodNames: String) {
        runCatching {
            val clazz = cl.loadClass(className)
            for (name in methodNames) {
                registerUnhook(clazz.getDeclaredMethod(name).hookDirectly(returnFalseCallback))
            }
            WeLogger.i(TAG, "Hooked $className#${methodNames.joinToString("/")} -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $className", e)
        }
    }

    override fun onDisable() {
        lastBoundViewRef = null
        lastBoundUicRef = null
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
