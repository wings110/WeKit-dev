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

    override val targetProcesses: Set<TargetProcess> = setOf(
        TargetProcess.MAIN,
        TargetProcess.APPBRAND,
    )

    private const val TAG = "RestoreOldFloatBall"

    private const val CLASS_VP1_B = "vp1.b"
    private const val CLASS_APPBRAND_MENU_Y0 = "com.tencent.mm.plugin.appbrand.menu.y0"
    private const val CLASS_MULTITASK_SERVICE = "com.tencent.mm.plugin.multitask.u2"
    private const val CLASS_MULTITASK_L2 = "com.tencent.mm.plugin.multitask.l2"
    private const val CLASS_MULTITASK_INFO = "com.tencent.mm.plugin.multitask.model.MultiTaskInfo"
    private const val CLASS_NEW_UI_MANAGER = "kw3.t"

    override fun onEnable() {
        val cl = HostInfo.application.classLoader

        // 1. 拦截新版右侧竖向 ⋮ 胶囊 (kw3.t#n)
        runCatching {
            val tClass = cl.loadClass(CLASS_NEW_UI_MANAGER)
            val infoClass = cl.loadClass(CLASS_MULTITASK_INFO)
            val aClass = cl.loadClass("x16.a")
            val nMethod = tClass.getDeclaredMethod("n", infoClass, aClass)

            registerUnhook(nMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    val info = param.args.getOrNull(0)
                    // 阻止创建/弹出新版右侧竖向胶囊
                    param.result = null
                    WeLogger.i(TAG, "Blocked new vertical capsule (kw3.t#n), info=$info")
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_NEW_UI_MANAGER#n")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_NEW_UI_MANAGER#n", e)
        }

        // 2. Hook u2#hk() -> false（阻止飞星动画、新版迁移提示，并解除 MultiTaskUIC.X7 的侧滑限制）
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

        // 3. 解除 MultiTaskUIC.X7(boolean) 的侧滑隐藏限制，保证首页可滑出旧版毛玻璃卡片页
        runCatching {
            val uicClass = cl.loadClass("com.tencent.mm.plugin.multitask.ui.uic.MultiTaskUIC")
            val x7Method = uicClass.getDeclaredMethod("X7", Boolean::class.javaPrimitiveType)
            registerUnhook(x7Method.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    // 保证传入 true 时尽量不被迁移逻辑拦成 false
                    if (param.args.getOrNull(0) == false) return
                    val l2Class = cl.loadClass(CLASS_MULTITASK_L2)
                    val yField = l2Class.getDeclaredField("y").apply { isAccessible = true }
                    val uic = yField.get(null)
                    if (uic == param.thisObject) {
                        WeLogger.d(TAG, "MultiTaskUIC#X7 allowed")
                    }
                }
            }))
            WeLogger.i(TAG, "Hooked MultiTaskUIC#X7")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC#X7", e)
        }

        // 4. Hook vp1.b#a() -> false（阻止 vp1.d 构造时挂载新版迁移器 vp1.c）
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
