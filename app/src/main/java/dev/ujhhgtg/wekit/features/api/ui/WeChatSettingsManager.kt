package dev.ujhhgtg.wekit.features.api.ui

import android.app.Activity
import android.content.Context
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.loader.abc.IHookBridge
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookAfterDirectly
import dev.ujhhgtg.wekit.utils.hookBeforeDirectly
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class WeChatSettingsManager(
    private val classSettingDataFactory: Class<*>, // ah4.g
    private val classBaseSettingItem: Class<*>,    // yg4.f or gg4.i
    private val classBaseSettingSwitchItem: Class<*>,
    @Suppress("unused") private val classSettingLocation: Class<*>,
    @Suppress("unused") private val classBaseSettingPrefUI: Class<*>,
    @Suppress("unused") private val classBaseSettingUI: Class<*>,
    @Suppress("unused") private val methodResourceHelperGetStringById: Method,
    private val mGetPageGroupItemClass: String,
    private val mGetLevel: String,
    private val mOnClick: String,
    private val mGetKey: String,
    @Suppress("unused") private val mGetSettingLocation: String,
    private val mGetNameResId: String,
    private val mGetGroupNameResId: String,
    @Suppress("unused") private val mGetSwitchState: String,
    @Suppress("unused") private val mGetSwitchProperty: String
) {
    private val registeredItems = CopyOnWriteArrayList<ItemRegistration>()

    // 严格隔离：只记录我们在 ah4.g.d() 返回列表中动态插入的实例
    private val boundInstances: MutableMap<Any, ItemRegistration> =
        Collections.synchronizedMap(WeakHashMap())

    private val hookedHostClasses = Collections.newSetFromMap(ConcurrentHashMap<Class<*>, Boolean>())

    @Volatile
    private var baseHooksInstalled = false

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
        var hostItemClass: Class<*>? = null
        var isSwitch: Boolean = false
        var switchState: (() -> Boolean)? = null
        var onSwitchChanged: ((Boolean) -> Unit)? = null
    }

    private class ItemRegistration(
        val spec: SettingItemSpec,
        @Volatile var resolvedHostClass: Class<*>?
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

    private fun hookTitleStringMethod(targetClass: Class<*>) {
        val baseOwner = findMethodOwnerInHierarchy(classBaseSettingItem, mGetKey)
            ?: classBaseSettingItem
        val candidate = baseOwner.declaredMethods.firstOrNull { m ->
            m.parameterCount == 0 &&
                m.returnType == String::class.java &&
                m.name != mGetKey &&
                Modifier.isPublic(m.modifiers) &&
                !Modifier.isAbstract(m.modifiers) &&
                !Modifier.isFinal(m.modifiers) &&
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

    private fun resolveDynamicHostClass(
        spec: SettingItemSpec,
        existingList: List<Any>
    ): Class<*>? {
        spec.hostItemClass?.let { return it }
        return existingList
            .map { it.javaClass }
            .distinct()
            .firstOrNull { cls ->
                cls.name != spec.pageClass?.name &&
                    cls.name != spec.parentClass?.name &&
                    cls.name != spec.childClass?.name &&
                    cls.name != "com.tencent.mm.plugin.setting.ui.setting_new.settings.SettingGroupMain" &&
                    classBaseSettingItem.isAssignableFrom(cls) &&
                    !classBaseSettingSwitchItem.isAssignableFrom(cls) &&
                    cls.constructors.any {
                        it.parameterCount == 1 &&
                            it.parameterTypes[0].name == "androidx.appcompat.app.AppCompatActivity"
                    }
            }
    }

    private fun extractActivity(item: Any): Activity? {
        var cur: Class<*>? = item.javaClass
        while (cur != null && cur != Any::class.java) {
            val m = cur.declaredMethods.firstOrNull {
                it.name == "getActivity" && it.parameterCount == 0
            }
            if (m != null) {
                return runCatching { m.invoke(item) as? Activity }.getOrNull()
            }
            cur = cur.superclass
        }
        return null
    }

    private fun ensureHostClassHooked(targetClass: Class<*>) {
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
            val ctx = args.getOrNull(0) as? Context ?: return@hookMethodSafely
            val act = ctx as? Activity ?: return@hookMethodSafely
            reg.spec.onClick?.let { callback ->
                callback(act)
                result = null
            }
        }

        hookMethodSafely(targetClass, classBaseSettingItem, mGetKey) {
            val reg = boundInstances[thisObject] ?: return@hookMethodSafely
            result = reg.spec.key
        }

        hookTitleStringMethod(targetClass)

        hookMethodSafely(targetClass, classBaseSettingItem, mGetNameResId) {
            boundInstances[thisObject] ?: return@hookMethodSafely
            result = 0
        }

        // 屏蔽载体类可能自带的副标题/摘要
        runCatching {
            val summaryMethod = targetClass.declaredMethods.firstOrNull {
                it.parameterCount == 0 && it.returnType == String::class.java && it.name != mGetKey
            }
            summaryMethod?.hookBeforeDirectly {
                boundInstances[thisObject] ?: return@hookBeforeDirectly
                result = null
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun install() {
        if (!baseHooksInstalled) {
            baseHooksInstalled = true
            findMethodOwnerInHierarchy(classBaseSettingItem, mGetGroupNameResId)
                ?.reflekt()
                ?.firstMethod { name = mGetGroupNameResId }
                ?.hookBeforeDirectly {
                    boundInstances[thisObject] ?: return@hookBeforeDirectly
                    result = null
                }
        }

        // 唯一核心 Hook：ah4.g.d(rootItem, list) -> Pair(rootItem, sortedList)
        val sortMethod = classSettingDataFactory.declaredMethods.firstOrNull { m ->
            m.parameterCount == 2 &&
                List::class.java.isAssignableFrom(m.parameterTypes[1])
        } ?: error("No sort method found in ${classSettingDataFactory.name}")

        sortMethod.hookAfterDirectly {
            val rootItem = args.getOrNull(0) ?: return@hookAfterDirectly
            val pair = result ?: return@hookAfterDirectly

            // kotlin.Pair (vh6.l) 因泛型擦除，字段声明类型为 Object，需按运行时值判断
            val listField = pair.javaClass.declaredFields.firstOrNull { f ->
                f.isAccessible = true
                runCatching { f.get(pair) is List<*> }.getOrDefault(false)
            }
            if (listField == null) {
                WeLogger.w(TAG, "listField not found in ${pair.javaClass.name}")
                return@hookAfterDirectly
            }

            val originalList = listField.get(pair) as? List<Any> ?: return@hookAfterDirectly
            if (originalList.isEmpty()) return@hookAfterDirectly

            val activity = extractActivity(rootItem)
            if (activity == null) {
                WeLogger.w(TAG, "activity is null for root=${rootItem.javaClass.name}")
                return@hookAfterDirectly
            }

            val mutList = originalList.toMutableList()
            var changed = false

            for (reg in registeredItems) {
                if (rootItem.javaClass.name != reg.spec.pageClass?.name) continue
                if (mutList.any { boundInstances[it] === reg }) continue

                val hostClass = reg.resolvedHostClass
                    ?: resolveDynamicHostClass(reg.spec, mutList)?.also {
                        reg.resolvedHostClass = it
                        ensureHostClassHooked(it)
                    }
                if (hostClass == null) {
                    WeLogger.w(TAG, "no hostClass resolved for ${reg.spec.key}")
                    continue
                }

                val instance = runCatching {
                    hostClass.constructors.first {
                        it.parameterCount == 1 &&
                            it.parameterTypes[0].name == "androidx.appcompat.app.AppCompatActivity"
                    }.newInstance(activity)
                }.onFailure {
                    WeLogger.w(TAG, "newInstance failed for ${hostClass.name}", it)
                }.getOrNull() ?: continue

                boundInstances[instance] = reg

                val insertIdx = when {
                    reg.spec.childClass != null ->
                        mutList.indexOfFirst { it.javaClass.name == reg.spec.childClass?.name }
                            .takeIf { it >= 0 } ?: 0
                    reg.spec.parentClass != null ->
                        mutList.indexOfFirst { it.javaClass.name == reg.spec.parentClass?.name }
                            .let { if (it >= 0) it + 1 else mutList.size }
                    else -> 0
                }
                mutList.add(insertIdx, instance)
                changed = true
                WeLogger.i(TAG, "inserted ${reg.spec.key} at $insertIdx using ${hostClass.name}")
            }

            if (changed) {
                listField.set(pair, mutList)
            }
        }
    }

    private companion object {
        const val TAG = "WeChatSettingsManager"
    }
}
