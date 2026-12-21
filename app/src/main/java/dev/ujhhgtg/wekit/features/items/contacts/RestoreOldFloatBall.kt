package dev.ujhhgtg.wekit.features.items.contacts

import android.view.View
import android.widget.ImageView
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

    private const val CLASS_FLOAT_BALL_SWITCH_UTIL = "gy1.s"
    private const val CLASS_MULTITASK_L2 = "com.tencent.mm.plugin.multitask.l2"
    private const val CLASS_MULTITASK_SERVICE = "com.tencent.mm.plugin.multitask.u2"
    private const val CLASS_MULTITASK_UIC = "com.tencent.mm.plugin.multitask.ui.uic.MultiTaskUIC"
    private const val CLASS_VP1_B = "vp1.b"

    override fun onEnable() {
        val cl = HostInfo.application.classLoader

        // 1. 核心：Hook gy1.s（MicroMsg.FloatBallSwitchUtil）的 a()/b()/c() -> false
        //    彻底关闭新版浮窗样式与 multiFloatBallMode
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

        // 2. 关键：Hook l2#kk() -> false（真正的星标/浮窗模式总开关）
        //    让小程序 ··· 菜单恢复「浮窗」并原生走 y0#run() 的旧版 s3.e(true) 分支
        runCatching {
            val l2Class = cl.loadClass(CLASS_MULTITASK_L2)
            val kkMethod = l2Class.getDeclaredMethod("kk")
            registerUnhook(kkMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = false
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_MULTITASK_L2#kk -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_MULTITASK_L2#kk", e)
        }

        // 3. Hook u2#ak() -> false（转发到 l2.kk()，双保险）
        runCatching {
            val u2Class = cl.loadClass(CLASS_MULTITASK_SERVICE)
            val akMethod = u2Class.getDeclaredMethod("ak")
            registerUnhook(akMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = false
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_MULTITASK_SERVICE#ak -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_MULTITASK_SERVICE#ak", e)
        }

        // 4. Hook u2#hk() -> false（阻止飞星动画与新版迁移提示）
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

        // 5. Hook vp1.b#a() -> false（阻止挂载新版迁移器 vp1.c）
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

        // 6. 放开 MultiTaskUIC#X7 侧滑，并根据是否有浮窗卡片同步首页左上角「··」入口显示
        runCatching {
            val uicClass = cl.loadClass(CLASS_MULTITASK_UIC)
            val dField = uicClass.getDeclaredField("d").apply { isAccessible = true }
            val gField = uicClass.getDeclaredField("g").apply { isAccessible = true }
            val hField = uicClass.getDeclaredField("h").apply { isAccessible = true }
            val a8Method = uicClass.getDeclaredMethod("a8")
            val c8Method = uicClass.getDeclaredMethod("c8")
            val x7Method = uicClass.getDeclaredMethod("X7", Boolean::class.javaPrimitiveType)
            val onResumeMethod = uicClass.getDeclaredMethod("onResume")

            val hasCardsFallback: (Any) -> Boolean = { uic ->
                val byA8 = runCatching { a8Method.invoke(uic) as? Boolean }.getOrNull() == true
                if (byA8) {
                    true
                } else {
                    val fallback = runCatching {
                        val iVar = gField.get(uic) ?: return@runCatching false
                        val aMethod = iVar.javaClass.getMethod(
                            "a",
                            Int::class.javaPrimitiveType,
                            String::class.java,
                        )
                        val v1Var = aMethod.invoke(iVar, 0, "MultiTaskForMinusScreen")
                            ?: return@runCatching false
                        val listField = v1Var.javaClass.getDeclaredField("g").apply {
                            isAccessible = true
                        }
                        val list = listField.get(v1Var) as? Collection<*>
                        list != null && list.isNotEmpty()
                    }
                    fallback.getOrDefault(false)
                }
            }

            val syncEntryDots: (Any, String) -> Unit = { uic, source ->
                runCatching {
                    val dotsView = hField.get(uic) as? ImageView
                    val hasMultiTask = hasCardsFallback(uic)
                    val inPanel = runCatching { c8Method.invoke(uic) as? Boolean }.getOrNull() == true
                    WeLogger.d(
                        TAG,
                        "syncEntryDots($source): dotsView=${dotsView != null}, hasMultiTask=$hasMultiTask, inPanel=$inPanel",
                    )
                    if (dotsView != null) {
                        dotsView.post {
                            if (hasMultiTask && !inPanel) {
                                dotsView.visibility = View.VISIBLE
                                dotsView.alpha = 1.0f
                            } else {
                                dotsView.alpha = 0.0f
                            }
                        }
                    }
                }
            }

            registerUnhook(x7Method.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    val eVar = dField.get(uic) ?: return
                    eVar.javaClass.getMethod("setCanSlide", Boolean::class.javaPrimitiveType)
                        .invoke(eVar, true)
                    syncEntryDots(uic, "X7")
                }
            }))

            registerUnhook(onResumeMethod.hookDirectly(object : HookCallback() {
                override fun afterHookedMethod(param: HookParam) {
                    val uic = param.thisObject ?: return
                    syncEntryDots(uic, "onResume")
                }
            }))

            WeLogger.i(TAG, "Hooked MultiTaskUIC#X7 & onResume -> force slide + sync entry dots")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook MultiTaskUIC", e)
        }
    }

    override fun onDisable() {
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
