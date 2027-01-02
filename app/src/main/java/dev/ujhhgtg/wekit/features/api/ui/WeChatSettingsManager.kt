package dev.ujhhgtg.wekit.features.api.ui

import android.app.Activity
import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.createInstance
import dev.ujhhgtg.wekit.loader.abc.IHookBridge
import dev.ujhhgtg.wekit.utils.HookHandle
import dev.ujhhgtg.wekit.utils.hookAfterDirectly
import dev.ujhhgtg.wekit.utils.hookBeforeDirectly
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class WeChatSettingsManager(
    private val classSettingDataFactory: Class<*>, // ah4.g
    private val classBaseSettingItem: Class<*>,    // yg4.f or gg4.i
    private val classBaseSettingSwitchItem: Class<*>,
    private val classSettingLocation: Class<*>,    // gg4.u
    private val classBaseSettingPrefUI: Class<*>,
    private val classBaseSettingUI: Class<*>,
    private val methodResourceHelperGetStringById: Method,
    private val mGetPageGroupItemClass: String,
    private val mGetLevel: String,
    private val mOnClick: String,
    private val mGetKey: String,
    private val mGetSettingLocation: String,
    private val mGetNameResId: String,
    private val mGetGroupNameResId: String,
    private val mGetSwitchState: String,
    private val mGetSwitchProperty: String
) {
    private val registeredItems = CopyOnWriteArrayList<ItemRegistration>()
    private val stringPool = ConcurrentHashMap<Int, () -> String>()
    private var dynamicResIdCounter = -2000

    // 严格隔离：只记录我们自己 new 出来并塞进 SettingDataFactory.b() 的实例
    private val boundInstances: MutableMap<Any, ItemRegistration> =
        Collections.synchronizedMap(WeakHashMap())

    private val hookedHostClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    @Volatile
    private var baseGroupNameHooked = false

    private var contextGetStringUnhook: HookHandle? = null
    private var resourcesGetStringUnhook: HookHandle? = null

    private val activeSettingsUis: MutableSet<Any> =
        Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private val settingsUiLock = Any()

    class SettingItemSpec {
        var key: String = ""
        var title: String = ""
        var groupTitle: String? = null
        var titleProvider: (() -> String)? = null
        var groupTitleProvider: (() -> String)? = null
        var pageClass: Class<*>? = null
        var parentClass: Class<*>? = null
        var childClass: Class<*>? = null
        var level: Int = 1
        var onClick: ((Activity) -> Unit)? = null

        // 可选：显式指定载体类；为 null 时在 SettingDataFactory.b() 首次执行时动态挑选
        var hostItemClass: Class<*>? = null

        // 开关项专用配置
        var isSwitch: Boolean = false
        var switchState: (() -> Boolean)? = null
        var onSwitchChanged: ((Boolean) -> Unit)? = null
    }

    private class ItemRegistration(
        val spec: SettingItemSpec,
        @Volatile var resolvedHostClass: Class<*>?,
        val titleResId: Int,
        val groupResId: Int?,
        @Volatile var childLocationHooked: Boolean = false
    )

    private fun allocateString(value: () -> String): Int {
        val id = dynamicResIdCounter--
        stringPool[id] = value
        return id
    }

    fun createItem(init: SettingItemSpec.() -> Unit) {
        val spec = SettingItemSpec().apply(init)
        requireNotNull(spec.pageClass) { "${spec.title} does not have a page class" }

        val titleResId = allocateString(spec.titleProvider ?: { spec.title })
        val groupResId = (spec.groupTitleProvider ?: spec.groupTitle?.let { value -> { value } })
            ?.let(::allocateString)

        val reg = ItemRegistration(
            spec = spec,
            resolvedHostClass = spec.hostItemClass,
            titleResId = titleResId,
            groupResId = groupResId
        )
        registeredItems.add(reg)
    }

    private fun resolveDynamicHostClass(
        spec: SettingItemSpec,
        existingMap: Map<String, Any>
    ): Class<*>? {
        spec.hostItemClass?.let { return it }

        return existingMap.values
            .map { it.javaClass }
            .distinct()
            .firstOrNull { cls ->
                cls != spec.pageClass &&
                    cls != spec.parentClass &&
                    cls != spec.childClass &&
                    cls.name != "com.tencent.mm.plugin.setting.ui.setting_new.settings.SettingGroupMain" &&
                    classBaseSettingItem.isAssignableFrom(cls) &&
                    !classBaseSettingSwitchItem.isAssignableFrom(cls) &&
                    cls.constructors.any {
                        it.parameterCount == 1 &&
                            AppCompatActivity::class.java.isAssignableFrom(it.parameterTypes[0])
                    }
            }
    }

    private fun createSwitchHandlerProxy(switchHandlerClass: Class<*>, spec: SettingItemSpec): Any {
        val switchClassHandler = InvocationHandler { _, _, args ->
            spec.onSwitchChanged?.invoke(args[0] as Boolean)
        }
        return Proxy.newProxyInstance(
            switchHandlerClass.classLoader,
            arrayOf(switchHandlerClass),
            switchClassHandler
        )
    }

    private fun findMethodOwnerInHierarchy(startClass: Class<*>, methodName: String): Class<*>? {
        var current: Class<*>? = startClass
        while (current != null && current != Any::class.java) {
            if (current.declaredMethods.any { it.name == methodName }) {
                return current
            }
            current = current.superclass
        }
        return null
    }

    private fun hookMethodSafely(
        targetClass: Class<*>,
        fallbackClass: Class<*>,
        methodName: String,
        before: IHookBridge.IMemberHookParam.() -> Unit
    ) {
        val owner = findMethodOwnerInHierarchy(targetClass, methodName)
            ?: findMethodOwnerInHierarchy(fallbackClass, methodName)
            ?: return
        owner.reflekt()
            .firstMethod { name = methodName }
            .hookBeforeDirectly(action = before)
    }

    @Suppress("UNCHECKED_CAST")
    fun install() {
        // 1. Hook 基类链上的 mGetGroupNameResId
        if (!baseGroupNameHooked) {
            baseGroupNameHooked = true
            val owner = findMethodOwnerInHierarchy(classBaseSettingItem, mGetGroupNameResId)
            owner?.reflekt()
                ?.firstMethod { name = mGetGroupNameResId }
                ?.hookBeforeDirectly {
                    val reg = boundInstances[thisObject] ?: return@hookBeforeDirectly
                    result = reg.groupResId
                }
        }

        // 2. 若外部已显式指定 hostItemClass，提前挂载 Hook
        for (reg in registeredItems) {
            reg.resolvedHostClass?.let { hostClass ->
                ensureHostClassHooked(hostClass, reg.spec.isSwitch)
                ensureChildLocationHooked(reg, hostClass)
            }
        }

        // 3. Hook ah4.g.b(AppCompatActivity) -> HashMap<String, gg4.i>
        classSettingDataFactory.reflekt()
            .firstMethod {
                parameters(AppCompatActivity::class)
                returnType = HashMap::class
            }
            .hookAfterDirectly {
                val activity = args.getOrNull(0) as? AppCompatActivity ?: return@hookAfterDirectly
                val map = result as? MutableMap<String, Any> ?: return@hookAfterDirectly

                for (reg in registeredItems) {
                    val hostClass = reg.resolvedHostClass
                        ?: resolveDynamicHostClass(reg.spec, map)?.also { resolved ->
                            reg.resolvedHostClass = resolved
                            ensureHostClassHooked(resolved, reg.spec.isSwitch)
                            ensureChildLocationHooked(reg, resolved)
                        }
                        ?: continue

                    val instance = runCatching {
                        hostClass.constructors.first {
                            it.parameterCount == 1 &&
                                AppCompatActivity::class.java.isAssignableFrom(it.parameterTypes[0])
                        }.newInstance(activity)
                    }.getOrNull() ?: continue

                    boundInstances[instance] = reg
                    map[reg.spec.key] = instance
                }
            }

        // 4. 在 superImportUIComponents 中挂载 getString Hook
        classBaseSettingPrefUI.reflekt()
            .firstMethod { name = "superImportUIComponents" }
            .hookAfterDirectly {
                val currentUi = thisObject ?: return@hookAfterDirectly
                if (!isSupportedSettingsUi(currentUi)) return@hookAfterDirectly
                onSettingsUiEntered(currentUi)
            }

        // 5. 在 onDestroy 中卸载 getString Hook
        classBaseSettingUI.reflekt()
            .firstMethod { name = "onDestroy" }
            .hookAfterDirectly {
                val currentUi = thisObject ?: return@hookAfterDirectly
                if (!isSupportedSettingsUi(currentUi)) return@hookAfterDirectly
                onSettingsUiDestroyed(currentUi)
            }
    }

    private fun ensureChildLocationHooked(reg: ItemRegistration, hostClass: Class<*>) {
        if (reg.childLocationHooked) return
        val childClass = reg.spec.childClass ?: return
        reg.childLocationHooked = true

        val resolvedPage = reg.spec.pageClass ?: hostClass
        childClass.reflekt()
            .firstMethod { returnType = classSettingLocation }
            .hookBeforeDirectly {
                result = classSettingLocation.createInstance(resolvedPage, hostClass)
            }
    }

    private fun ensureHostClassHooked(targetClass: Class<*>, isSwitch: Boolean) {
        if (!hookedHostClasses.add(targetClass)) return

        hookMethodSafely(targetClass, classBaseSettingItem, mGetPageGroupItemClass) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            result = reg.spec.pageClass
        }

        hookMethodSafely(targetClass, classBaseSettingItem, mGetLevel) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            result = reg.spec.level
        }

        hookMethodSafely(targetClass, classBaseSettingItem, mOnClick) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            if (!reg.spec.isSwitch) {
                val activity = args.getOrNull(0) as? Activity ?: return@hookMethodSafely
                reg.spec.onClick?.let { callback ->
                    callback(activity)
                    result = null
                }
            }
        }

        hookMethodSafely(targetClass, classBaseSettingItem, mGetKey) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            result = reg.spec.key
        }

        hookMethodSafely(targetClass, classBaseSettingItem, mGetSettingLocation) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            result = classSettingLocation.createInstance(reg.spec.pageClass, reg.spec.parentClass)
        }

        hookMethodSafely(targetClass, classBaseSettingItem, mGetNameResId) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            result = reg.titleResId
        }

        // 屏蔽载体类可能自带的副标题/摘要方法（如绑定邮箱）
        runCatching {
            val summaryMethod = targetClass.declaredMethods.firstOrNull {
                it.parameterCount == 0 && it.returnType == String::class.java && it.name != mGetKey
            }
            summaryMethod?.hookBeforeDirectly {
                boundInstances[thisObject] ?: return@hookBeforeDirectly
                result = null
            }
        }

        if (isSwitch) {
            hookMethodSafely(targetClass, classBaseSettingSwitchItem, mGetSwitchState) {
                val reg = boundInstances[thisObject] ?: return@hookMethodSafely
                if (reg.spec.isSwitch) {
                    result = reg.spec.switchState?.invoke() ?: false
                }
            }

            val switchOwner = findMethodOwnerInHierarchy(targetClass, mGetSwitchProperty)
                ?: findMethodOwnerInHierarchy(classBaseSettingSwitchItem, mGetSwitchProperty)
            if (switchOwner != null) {
                val switchPropertyMethod = switchOwner.reflekt().firstMethod { name = mGetSwitchProperty }
                val switchHandlerClass = switchPropertyMethod.returnType
                switchPropertyMethod.hookBeforeDirectly {
                    val reg = boundInstances[thisObject] ?: return@hookBeforeDirectly
                    if (reg.spec.isSwitch) {
                        result = createSwitchHandlerProxy(switchHandlerClass, reg.spec)
                    }
                }
            }
        }
    }

    private fun isSupportedSettingsUi(ui: Any): Boolean {
        val name = ui.javaClass.name
        return name.endsWith("MainSettingsUI") || name.endsWith("CommonSettingsUI")
    }

    private fun onSettingsUiEntered(ui: Any) {
        synchronized(settingsUiLock) {
            if (!activeSettingsUis.add(ui)) return
            if (activeSettingsUis.size != 1) return
            if (contextGetStringUnhook != null || resourcesGetStringUnhook != null) return

            contextGetStringUnhook = Context::class.reflekt()
                .firstMethod { name = "getString"; parameters(Int::class) }
                .hookBeforeDirectly {
                    stringPool[args[0] as Int]?.let { result = it() }
                }

            resourcesGetStringUnhook = methodResourceHelperGetStringById.hookBeforeDirectly {
                stringPool[args[1] as Int]?.let { result = it() }
            }
        }
    }

    private fun onSettingsUiDestroyed(ui: Any) {
        synchronized(settingsUiLock) {
            activeSettingsUis.remove(ui)
            if (activeSettingsUis.isNotEmpty()) return

            contextGetStringUnhook?.unhook(); contextGetStringUnhook = null
            resourcesGetStringUnhook?.unhook(); resourcesGetStringUnhook = null
        }
    }
}
