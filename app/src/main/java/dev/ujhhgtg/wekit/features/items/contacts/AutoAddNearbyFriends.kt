package dev.ujhhgtg.wekit.features.items.contacts

import android.view.MenuItem
import androidx.activity.ComponentActivity
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.api.net.models.protobuf.NearbyFriendProto
import dev.ujhhgtg.wekit.features.api.net.models.protobuf.WeProto
import dev.ujhhgtg.wekit.features.core.ClickableFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.utils.reflection.int
import java.util.LinkedList

object AutoAddNearbyFriends : ClickableFeature(), IResolveDex {

    override val technicalId = "自动添加附近的人"
    override val nameRes = R.string.feature_auto_add_nearby_friends_name
    override val categoryIds = listOf(FeatureCategoryIds.CONTACTS_GROUPS)
    override val descriptionRes = R.string.feature_auto_add_nearby_friends_description

    // 1. 扩充包名搜索范围：兼容旧版 nearby.ui[span_2](start_span)[span_2](end_span) 和新版 gw2[span_3](start_span)[span_3](end_span)
    private val methodCreateMenu by dexMethod {
        searchPackages("com.tencent.mm.plugin.nearby.ui", "gw2")
        matcher {
            name = "onCreateMMMenu"
            paramCount = 1
        }
    }

    // 已经彻底删除会引起冲突的 methodMenuOnClick 的 DexKit 静态扫描逻辑

    // 增加一个标记，防止每次打开菜单重复 Hook
    private var isClickHooked = false

    override fun onEnable() {
        methodCreateMenu.hookBefore {
            val menuObj = args[0] ?: return@hookBefore
            
            // --- 步骤 A：注入自定义菜单项 ---
            try {
                val menu = menuObj as? android.view.Menu
                if (menu != null) {
                    menu.add(0, 6, 0, localizedContactsString(R.string.contacts_auto_add_nearby_menu))
                } else {
                    val addMethod = menuObj.javaClass.declaredMethods.firstOrNull {
                        it.name == "a" && 
                        it.parameterTypes.size == 2 && 
                        it.parameterTypes[0] == Int::class.javaPrimitiveType && 
                        it.parameterTypes[1] == Int::class.javaPrimitiveType
                    }
                    if (addMethod != null) {
                        addMethod.isAccessible = true
                        addMethod.invoke(menuObj, 6, 0x7f104382) // 兼容旧版 resource id[span_4](start_span)[span_4](end_span)
                    }
                }
            } catch (e: Throwable) {
                // 忽略异常
            }

            // --- 步骤 B：动态精准 Hook 点击事件 ---
            // 完美避开匹配到 8 个内部类的尴尬，直接从当前的 thisObject 顺藤摸瓜拿到真正的 Controller
            if (!isClickHooked) {
                try {
                    val controller = thisObject!!.reflekt().firstField().get()!!
                    val controllerClass = controller.javaClass
                    
                    // 在 Controller (如旧版的 w 或新版的 NearbyPersonUIC) 中寻找 onMenuItemClick
                    val clickMethod = controllerClass.declaredMethods.firstOrNull {
                        it.name == "onMenuItemClick" && 
                        it.parameterTypes.size == 1 && 
                        it.parameterTypes[0].name == "android.view.MenuItem"
                    }

                    if (clickMethod != null) {
                        clickMethod.isAccessible = true
                        // 动态挂载 Hook
                        clickMethod.hookBefore { 
                            val menuItem = args[0] as? MenuItem ?: return@hookBefore
                            val itemId = menuItem.itemId
                            
                            if (itemId == 6) {
                                try {
                                    val friends = controller.reflekt().firstField {
                                        type = List::class
                                    }.get()!! as LinkedList<*>

                                    val friendProtos = friends.map {
                                        WeProto.decode<NearbyFriendProto>(
                                            it.reflekt().invokeMethod("toByteArray", superclass = true) as ByteArray
                                        )
                                    }

                                    // 批量添加逻辑
                                    // ...

                                } catch (e: Throwable) {
                                    // 忽略异常防止崩溃
                                }
                                result = true 
                            }
                        }
                        isClickHooked = true
                    }
                } catch (e: Throwable) {
                    // 忽略反射或强转异常
                }
            }
        }
    }

    override fun onClick(context: ComponentActivity) {

    }
}
