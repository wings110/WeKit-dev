package dev.ujhhgtg.wekit.features.api.ui

import android.app.Activity
import androidx.appcompat.app.AppCompatActivity
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.createInstance
import dev.ujhhgtg.wekit.loader.abc.IHookBridge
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
    @Suppress("unused") private val classBaseSettingPrefUI: Class<*>,
    @Suppress("unused") private val classBaseSettingUI: Class<*>,
    @Suppress("unused") private val methodResourceHelperGetStringById: Method,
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

    // 严格隔离：只记录我们自己 new 出来并塞进 SettingDataFactory.b() 的实例
    private val boundInstances: MutableMap<Any, ItemRegistration> =
        Collections.synchronizedMap(WeakHashMap())

    private val hookedHostClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    @Volatile
    private var baseGroupNameHooked = false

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
        @Volatile var childLocationHooked: Boolean = false
    ) {
        fun resolveTitle(): String = spec.titleProvider?.invoke() ?: spec.title
    }

    fun createItem(init: SettingItemSpec.() -> Unit) {
        val spec = SettingItemSpec().apply(init)
        requireNotNull(spec.pageClass) { "${spec.title} does not have a page class" }
        registeredItems.add(
            ItemRegistration(
                spec = spec,
                resolvedHostClass = spec.hostItemClass
            )
        )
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

    /**
     * 在 gg4.i 继承链上定位 e8()：返回值为 String、无参、非 abstract，且不是 c8() (mGetKey)。
     * 直接拦截它返回标题字符串，完全替代全局 Context.getString(int) Hook。
     */
    private fun hookTitleStringMethod(targetClass: Class<*>) {
        val baseOwner = findMethodOwnerInHierarchy(classBaseSettingItem, mGetKey)
            ?: classBaseSettingItem
        val candidate = baseOwner.declaredMethods.firstOrNull { m ->
            m.parameterCount == 0 &&
                m.returnType == String::class.java &&
                m.name != mGetKey &&
                java.lang.reflect.Modifier.isPublic(m.modifiers) &&
                !java.lang.reflect.Modifier.isAbstract(m.modifiers) &&
                !java.lang.reflect.Modifier.isFinal(m.modifiers) &&
                m.name == "e8"
        } ?: targetClass.declaredMethods.firstOrNull { m ->
            m.parameterCount == 0 &&
                m.returnType == String::class.java &&
                m.name != mGetKey
        } ?: return

        candidate.hookBeforeDirectly {
            val reg = boundInstances[thisObject] ?: return@hookBeforeDirectly
            result = reg.resolveTitle()
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun install() {
        // 1. Hook 基类链上的 mGetGroupNameResId（无分组标题需求时直接返回 null，不再劫持 getString）
        if (!baseGroupNameHooked) {
            baseGroupNameHooked = true
            val owner = findMethodOwnerInHierarchy(classBaseSettingItem, mGetGroupNameResId)
            owner?.reflekt()
                ?.firstMethod { name = mGetGroupNameResId }
                ?.hookBeforeDirectly {
                    boundInstances[thisObject] ?: return@hookBeforeDirectly
                    result = null
                }
        }

        // 2. 若外部已显式指定 hostItemClass，提前挂载 Hook
        for (reg in registeredItems) {
            reg.resolvedHostClass?.let { hostClass ->
                ensureHostClassHooked(hostClass, reg.spec.isSwitch)
                ensureChildLocationHooked(reg, hostClass)
            }
        }

        // 3. 唯一入口 Hook：ah4.g.b(AppCompatActivity) -> HashMap<String, gg4.i>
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

        // 直接拦截 e8() 返回标题 String，无需再 Hook 全局 Context.getString
        hookTitleStringMethod(targetClass)

        // 保留 mGetNameResId 兜底返回 0，避免未走 e8() 的分支去查不存在的 resId
        hookMethodSafely(targetClass, classBaseSettingItem, mGetNameResId) {
            boundInstances[thisObject] ?: return@hookMethodSafely
            result = 0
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
}
