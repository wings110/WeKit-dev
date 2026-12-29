package dev.ujhhgtg.wekit.features.items.contacts

import android.view.Menu
import android.view.MenuItem
import androidx.activity.ComponentActivity
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.api.net.models.protobuf.NearbyFriendProto
import dev.ujhhgtg.wekit.features.api.net.models.protobuf.WeProto
import dev.ujhhgtg.wekit.features.core.ClickableFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.utils.WeLogger
import java.util.LinkedList

object AutoAddNearbyFriends : ClickableFeature(), IResolveDex {

    private const val TAG = "AutoAddNearbyFriends"
    private const val MENU_ITEM_ID = 6

    override val technicalId = "自动添加附近的人"
    override val nameRes = R.string.feature_auto_add_nearby_friends_name
    override val categoryIds = listOf(FeatureCategoryIds.CONTACTS_GROUPS)
    override val descriptionRes = R.string.feature_auto_add_nearby_friends_description

    private val methodCreateMenu by dexMethod {
        searchPackages("com.tencent.mm.plugin.nearby.ui")
        matcher {
            name = "onCreateMMMenu"
            paramCount = 1
        }
    }

    private val methodMenuItemSelected by dexMethod {
        searchPackages("com.tencent.mm.plugin.nearby.ui")
        matcher {
            name = "onMMMenuItemSelected"
            paramCount = 2
            paramTypes("android.view.MenuItem", "int")
            usingStrings("k_say_hi_type")
        }
    }

    // 懒加载缓存菜单文案，避免每次打开菜单重复读取资源
    private val menuText by lazy {
        localizedContactsString(R.string.contacts_auto_add_nearby_menu)
    }

    override fun onEnable() {
        // 步骤 A：零反射直调 Menu.add（l4 实现 ContextMenu -> Menu）
        methodCreateMenu.hookBefore {
            (args[0] as? Menu)?.add(0, MENU_ITEM_ID, 0, menuText)
        }

        // 步骤 B：仅在命中目标 menuItemId 时才做反射解析
        methodMenuItemSelected.hookBefore {
            val menuItem = args[0] as? MenuItem ?: return@hookBefore
            if (menuItem.itemId != MENU_ITEM_ID) return@hookBefore

            runCatching {
                val controller = thisObject?.reflekt()?.firstField()?.get() ?: return@runCatching
                val uiObj = controller.reflekt().firstField()?.get() ?: controller
                val friends = uiObj.reflekt().firstField { type = List::class }.get() as? LinkedList<*>
                    ?: return@runCatching

                val friendProtos = friends.map {
                    WeProto.decode<NearbyFriendProto>(
                        it.reflekt().invokeMethod("toByteArray", superclass = true) as ByteArray
                    )
                }

                // 批量添加逻辑（保留你原本的实现）
                // ...
            }.onFailure {
                WeLogger.w(TAG, "Auto add nearby friends failed", it)
            }
            result = null
        }
    }

    override fun onClick(context: ComponentActivity) = Unit
}
