package dev.ujhhgtg.wekit.features.items.contacts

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

    // 同时在主进程和小程序子进程生效
    override val targetProcesses: Set<TargetProcess> = setOf(
        TargetProcess.MAIN,
        TargetProcess.APPBRAND,
    )

    private const val TAG = "RestoreOldFloatBall"

    private const val CLASS_FLOAT_BALL_SWITCH_UTIL = "gy1.s"
    private const val CLASS_MULTITASK_SERVICE = "com.tencent.mm.plugin.multitask.u2"
    private const val CLASS_MULTITASK_UIC = "com.tencent.mm.plugin.multitask.ui.uic.MultiTaskUIC"
    private const val CLASS_VP1_B = "vp1.b"
    private const val CLASS_APPBRAND_MENU_Y0 = "com.tencent.mm.plugin.appbrand.menu.y0"

    override fun onEnable() {
        val cl = HostInfo.application.classLoader

        // 1. 核心：Hook gy1.s（MicroMsg.FloatBallSwitchUtil）的 a()/b()/c() 全部返回 false
        //    彻底关闭新版浮窗样式与 multiFloatBallMode，让微信原生走回旧版浮窗与卡片逻辑
        runCatching {
            val sClass = cl.loadClass(CLASS_FLOAT_BALL_SWITCH_UTIL)
            listOf("a", "b", "c").forEach { methodName ->
                val method = sClass.getDeclaredMethod(methodName)
                registerUnhook(method.hookDirectly(object : HookCallback() {
                    override fun beforeHookedMethod(param: HookParam) {
                        param.result = false
                    }
                }))
                WeLogger.i(TAG, "Hooked $CLASS_FLOAT_BALL_SWITCH_UTIL#$methodName -> false")
            }
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_FLOAT_BALL_SWITCH_UTIL", e)
        }

        // 2. Hook u2#hk() -> false（阻止新版飞星动画与星标迁移提示）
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

        // 3. 放开 MultiTaskUIC#X7 的首页侧滑（确保左边缘右滑可拉出毛玻璃面板）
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

        // 4. Hook vp1.b#a() -> false（阻止挂载新版迁移器 vp1.c）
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

        // 5. Hook y0#run() -> 跳过星标/kk() 判断，直接调用 s3.e(true) 触发旧版浮窗入口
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
