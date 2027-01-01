package dev.ujhhgtg.wekit.features.items.contacts

import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.HookCallback
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.TargetProcess
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookDirectly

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

    private val returnFalseCallback = object : HookCallback() {
        override fun beforeHookedMethod(param: HookParam) {
            param.result = java.lang.Boolean.FALSE
        }
    }

    override fun onEnable() {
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
    }

    override fun onDisable() {
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
