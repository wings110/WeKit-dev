package dev.ujhhgtg.wekit.features.items.contacts

import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.HookCallback
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.HostInfo
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookDirectly

object RestoreOldFloatBall : SwitchFeature() {
    override val technicalId = "恢复旧版浮窗样式"
    override val nameRes = R.string.feature_restore_old_float_ball_name
    override val categoryIds = listOf(FeatureCategoryIds.CONTACTS_GROUPS)
    override val descriptionRes = R.string.feature_restore_old_float_ball_description
    override val defaultEnabled: Boolean = false

    private const val TAG = "RestoreOldFloatBall"

    private const val CLASS_PLUGIN_MULTI_TASK = "com.tencent.mm.plugin.multitask.l2"
    private const val CLASS_PLUGIN_MULTI_TASK_SERVICE = "com.tencent.mm.plugin.multitask.u2"

    override fun onEnable() {
        val cl = HostInfo.application.classLoader

        // 1. Hook com.tencent.mm.plugin.multitask.l2 的三个核心开关方法 -> false
        runCatching {
            val l2Class = cl.loadClass(CLASS_PLUGIN_MULTI_TASK)
            listOf("Yj", "Zj", "kk").forEach { methodName ->
                val method = l2Class.getDeclaredMethod(methodName)
                registerUnhook(method.hookDirectly(object : HookCallback() {
                    override fun beforeHookedMethod(param: HookParam) {
                        param.result = false
                    }
                }))
            }
            WeLogger.i(TAG, "Hooked $CLASS_PLUGIN_MULTI_TASK#{Yj, Zj, kk} -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_PLUGIN_MULTI_TASK", e)
        }

        // 2. Hook com.tencent.mm.plugin.multitask.u2#hk() -> false（关闭迁移引导态与子进程镜像读取）
        runCatching {
            val u2Class = cl.loadClass(CLASS_PLUGIN_MULTI_TASK_SERVICE)
            val hkMethod = u2Class.getDeclaredMethod("hk")
            registerUnhook(hkMethod.hookDirectly(object : HookCallback() {
                override fun beforeHookedMethod(param: HookParam) {
                    param.result = false
                }
            }))
            WeLogger.i(TAG, "Hooked $CLASS_PLUGIN_MULTI_TASK_SERVICE#hk -> false")
        }.onFailure { e ->
            WeLogger.w(TAG, "Failed to hook $CLASS_PLUGIN_MULTI_TASK_SERVICE#hk", e)
        }
    }

    override fun onDisable() {
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
