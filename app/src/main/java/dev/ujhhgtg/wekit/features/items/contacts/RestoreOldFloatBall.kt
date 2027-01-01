package dev.ujhhgtg.wekit.features.items.contacts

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
import org.luckypray.dexkit.DexKitBridge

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

    // 4. MultiTaskMinusScreenUIC (ay3.y1#k8)：屏蔽负一屏的星标迁移教育引导页，直接显示玻璃卡片
    private val methodMinusScreenShowEdu by dexMethod {
        matcher {
            usingStrings("MicroMsg.Fav.StarMigration.EduHelper", "tryShowEntryEducation fail")
            paramCount(0)
            returnType(Void.TYPE)
        }
    }

    // 5. StarMigrationService (kj2.p1#Qk)：通过 resolveDex 动态精准匹配，放行 HomeUI 两个点/点击 与 MultiTaskUIC 右滑
    private val methodStarMigrationHasShownEdu by dexMethod()

    override fun resolveDex(dexKit: DexKitBridge) {
        val candidates = dexKit.findMethod {
            matcher {
                declaredClass {
                    usingStrings("MicroMsg.Fav.StarMigration.Service", "prepareOnAccountInit")
                }
                paramCount(0)
                returnType(Boolean::class.javaPrimitiveType!!)
                addInvoke {
                    paramCount(2)
                    returnType(Boolean::class.javaPrimitiveType!!)
                    declaredClass = "com.tencent.mm.storage.o3"
                }
            }
        }

        val target = candidates.singleOrNull { m ->
            m.usingStrings.isEmpty() && m.invokes.size == 2
        } ?: error(
            "StarMigrationService#hasShownEdu match failed, candidates=${candidates.map { "${it.className}::${it.methodName}(strings=${it.usingStrings.size}, invokes=${it.invokes.size})" }}"
        )

        methodStarMigrationHasShownEdu.setDescriptor(target)
    }

    private val returnFalseCallback = object : HookCallback() {
        override fun beforeHookedMethod(param: HookParam) {
            param.result = java.lang.Boolean.FALSE
        }
    }

    private val skipVoidCallback = object : HookCallback() {
        override fun beforeHookedMethod(param: HookParam) {
            param.result = null
        }
    }

    override fun onEnable() {
        // 1. 主进程与小程序子进程均需要的 5 个开关 Hook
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

        // 2. 主进程：放行两个点/点击/右滑（Qk -> false）+ 屏蔽负一屏迁移引导页（y1#k8 -> skip）
        if (!TargetProcesses.isInMain) return

        try {
            registerUnhook(methodStarMigrationHasShownEdu.method.hookDirectly(returnFalseCallback))
            WeLogger.i(TAG, "Hooked StarMigrationService#hasShownEdu (${methodStarMigrationHasShownEdu.method.name}) -> false")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook StarMigrationService#hasShownEdu", e)
        }

        try {
            registerUnhook(methodMinusScreenShowEdu.method.hookDirectly(skipVoidCallback))
            WeLogger.i(TAG, "Hooked MinusScreenUIC#showEdu (${methodMinusScreenShowEdu.method.declaringClass.name}#${methodMinusScreenShowEdu.method.name}) -> skip")
        } catch (e: Throwable) {
            WeLogger.w(TAG, "Failed to hook MinusScreenUIC#showEdu", e)
        }
    }

    override fun onDisable() {
        WeLogger.i(TAG, "Disabled RestoreOldFloatBall (restart WeChat to take effect)")
    }
}
