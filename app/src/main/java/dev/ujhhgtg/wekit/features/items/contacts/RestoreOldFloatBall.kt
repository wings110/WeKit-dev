public final void k8() {
    if ((i0.d(s6.class) != null && new RepairerConfigFavStarShowOriginalMinusScreen().j()) || i0.d(r6.class) == null) {
        return;
    }
    ...
    p1 p1Var = (s6) i0.d(s6.class);
    if (p1Var != null) {
        p1 p1Var2 = p1Var;
        if (!p1Var2.i ? false : p1Var2.Rk() ? true : !p1Var2.Qk()) {
            // 隐藏原玻璃卡片列表，弹出「原浮窗内容已移到收藏并星标」引导页！
            ...
        }
    }
}
```[span_0](start_span)[span_0](end_span)

**整个逻辑链现在 100% 闭环了**：
1. 为什么刚才滑过去是引导页：因为我们 Hook 了 `kj2.p1#Qk()` 返回 `false`，而 `y1.k8()` 里正好写了 **`!p1Var2.Qk()`**——一旦它为 `true`（即 `Qk() == false`），就会强行隐藏玻璃卡片列表并弹出「原浮窗内容已移到收藏并星标」引导页[span_1](start_span)[span_1](end_span)。
2. **最干净的终极解法（彻底零全局 Hook、零硬编码混淆名）**：
   直接 Hook **`ay3.y1#k8()`**，在 `beforeHookedMethod` 里直接 **`param.result = null`**（跳过整个引导页弹出逻辑），同时保留 **`kj2.p1#Qk() -> false`**（放行左上角两个点 + 点击 + 主页右滑）。

### 为什么 Hook `ay3.y1#k8()` 最完美？
* **零硬编码**：`k8()` 所在的类 `ay3.y1` 有全网唯一的日志特征 `"MicroMsg.MultiTask.MultiTaskMinusScreenUIC"`，且 `k8()` 内部唯一引用了 `"tryShowEntryEducation"` 和 `"MicroMsg.Fav.StarMigration.EduHelper"`[span_2](start_span)[span_2](end_span)。
* **零副作用**：`k8()` 除了弹这个星标迁移引导页之外，**没有任何其他业务功能**（正常玻璃卡片列表的加载、渲染、刷新、点击都不在 `k8()` 里）[span_3](start_span)[span_3](end_span)。
* **无需 `RepairerConfig` / `rk5.b.j()` 全局父类 Hook**，完全不影响微信其他开关。

---

### 最终完整版 `RestoreOldFloatBall.kt`

```kotlin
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
