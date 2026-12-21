package dev.ujhhgtg.wekit.features.items.contacts

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.HookCallback
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.HostInfo
import dev.ujhhgtg.wekit.utils.TargetProcess
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookDirectly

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

    private const val CLASS_VP1_B = "vp1.b"
    private const val CLASS_APPBRAND_MENU_Y0 = "com.tencent.mm.plugin.appbrand.menu.y0"
    private const val CLASS_MULTITASK_SERVICE = "com.tencent.mm.plugin.multitask.u2"
    private const val CLASS_MULTITASK_UIC = "com.tencent.mm.plugin.multitask.ui.uic.MultiTaskUIC"
    private const val CLASS_MULTITASK_INFO = "com.tencent.mm.plugin.multitask.model.MultiTaskInfo"
    private const val CLASS_NEW_UI_MANAGER = "kw3.t"
    private const val CLASS_NEW_FLOAT_BALL_VIEW = "com.tencent.mm.plugin.multitask.ui.floatball.MultiTaskNewFloatBallView"

    override fun onEnable() {
        val cl = HostInfo.application.classLoader

        // 0. 临时诊断：打印所有悬浮窗 addView 的 View 类名、尺寸、坐标与调用栈
        runCatching {
            val wmImpl = cl.loadClass("android.view.WindowManagerImpl")
            val addViewMethod = wmImpl.getDeclaredMethod(
                "addView",
                View::class.java,
                ViewGroup.LayoutParams::class.java,
            )
            registerUnhook(addViewMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    val v = param.args.getOrNull(0) as? View ?: return
                    val lp = param.args.getOrNull(1) as? WindowManager.LayoutParams
                    val isOverlay = lp?.type == 2038 || lp?.type == 2002 || lp?.type == 2003
                    val name = v.javaClass.name
                    if (isOverlay ||
                        name.contains("Float", true) ||
                        name.contains("Ball", true) ||
                        name.contains("MultiTask", true)
                    ) {
                        val stack = Throwable().stackTrace
                            .filter {
                                it.className.startsWith("com.tencent.mm") ||
                                    it.className.startsWith("kw3")
                            }
                            .take(6)
                            .joinToString(" <- ") { "${it.className}#${it.methodName}:${it.lineNumber}" }
                        WeLogger.i(
                            TAG,
                            "addView: view=$name, type=${lp?.type}, w=${lp?.width}, h=${lp?.height}, x=${lp?.x}, y=${lp?.y} | stack=$stack",
                        )
                    }
                }
            }))
            WeLogger.i(TAG, "Hooked WindowManagerImpl#addView for diagnostics")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook WindowManagerImpl#addView", e)
        }

        // 1. 视图层直接隐藏新版竖向 ⋮ 胶囊（如实际为该类则立即生效）
        runCatching {
            val viewClass = cl.loadClass(CLASS_NEW_FLOAT_BALL_VIEW)
            val setVisMethod = viewClass.getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType)
            registerUnhook(setVisMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    if (param.args[0] != View.GONE) {
                        param.args[0] = View.GONE
                    }
                }
            }))

            val attachMethod = viewClass.getDeclaredMethod("onAttachedToWindow")
            registerUnhook(attachMethod.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val v = param.thisObject as? View ?: return
                    v.alpha = 0f
                    v.visibility = View.GONE
                    WeLogger.i(TAG, "Forced MultiTaskNewFloatBallView GONE on attach")
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_NEW_FLOAT_BALL_VIEW -> force GONE")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_NEW_FLOAT_BALL_VIEW", e)
        }

        // 2. 彻底拦死 kw3.t#l()
        runCatching {
            val tClass = cl.loadClass(CLASS_NEW_UI_MANAGER)
            val lMethod = tClass.getDeclaredMethod("l")

            registerUnhook(lMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = null
                    WeLogger.i(TAG, "Blocked new vertical capsule attach (kw3.t#l)")
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_NEW_UI_MANAGER#l")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_NEW_UI_MANAGER#l", e)
        }

        // 3. 兜底拦死 kw3.t#n(MultiTaskInfo, x16.a)
        runCatching {
            val tClass = cl.loadClass(CLASS_NEW_UI_MANAGER)
            val infoClass = cl.loadClass(CLASS_MULTITASK_INFO)
            val aClass = cl.loadClass("x16.a")
            val nMethod = tClass.getDeclaredMethod("n", infoClass, aClass)

            registerUnhook(nMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = null
                    WeLogger.i(TAG, "Blocked new vertical capsule update (kw3.t#n)")
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_NEW_UI_MANAGER#n")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_NEW_UI_MANAGER#n", e)
        }

        // 4. Hook u2#hk() -> false
        runCatching {
            val u2Class = cl.loadClass(CLASS_MULTITASK_SERVICE)
            val hkMethod = u2Class.getDeclaredMethod("hk")
            registerUnhook(hkMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = false
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_MULTITASK_SERVICE#hk -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_MULTITASK_SERVICE#hk", e)
        }

        // 5. 强制放开 MultiTaskUIC#X7 的侧滑
        runCatching {
            val uicClass = cl.loadClass(CLASS_MULTITASK_UIC)
            val dField = uicClass.getDeclaredField("d").apply { isAccessible = true }
            val x7Method = uicClass.getDeclaredMethod("X7", Boolean::class.javaPrimitiveType)

            registerUnhook(x7Method.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val eVar = dField.get(param.thisObject) ?: return
                    eVar.javaClass.getMethod("setCanSlide", Boolean::class.javaPrimitiveType)
                        .invoke(eVar, true)
                }
            }))
            WeLogger.i(TAG, "Hooked MultiTaskUIC#X7 -> force setCanSlide(true)")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC#X7", e)
        }

        // 6. Hook vp1.b#a() -> false
        runCatching {
            val vp1bClass = cl.loadClass(CLASS_VP1_B)
            val aMethod = vp1bClass.getDeclaredMethod("a")
            registerUnhook(aMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = false
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_VP1_B#a -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_VP1_B#a", e)
        }

        // 7. Hook y0#run() -> 跳过星标/kk() 判断，直接调用 s3.e(true)
        runCatching {
            val y0Class = cl.loadClass(CLASS_APPBRAND_MENU_Y0)
            val dField = y0Class.getDeclaredField("d").apply { isAccessible = true }
            val runMethod = y0Class.getDeclaredMethod("run")

            registerUnhook(runMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    val h7Var = dField.get(param.thisObject) ?: return
                    val s3 = h7Var.javaClass.getMethod("s3").invoke(h7Var) ?: run {
                        WeLogger.w(TAG, "performItemClick, no float ball helper (s3 is null)")
                        param.result = null
                        return
                    }
                    s3.javaClass.getMethod("e", Boolean::class.javaPrimitiveType).invoke(s3, true)
                    WeLogger.i(TAG, "Forced legacy float ball via s3.e(true)")
                    param.result = null
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_APPBRAND_MENU_Y0#run")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_APPBRAND_MENU_Y0#run", e)
        }
    }

    override fun onDisable() {
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
