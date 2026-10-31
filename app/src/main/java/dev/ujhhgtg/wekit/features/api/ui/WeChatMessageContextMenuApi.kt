package dev.ujhhgtg.wekit.features.api.ui

import android.app.Activity
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.reflekt.utils.isSubclassOf
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.api.core.WeMessageApi
import dev.ujhhgtg.wekit.features.api.core.models.MessageInfo
import dev.ujhhgtg.wekit.features.core.ApiFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.items.chat.MergeChatMessageContextMenuItems
import dev.ujhhgtg.wekit.features.items.chat.localizedChatString
import dev.ujhhgtg.wekit.ui.content.AlertDialogContent
import dev.ujhhgtg.wekit.ui.content.Button
import dev.ujhhgtg.wekit.ui.content.m3.BaseWidget
import dev.ujhhgtg.wekit.ui.content.m3.SegmentedColumn
import dev.ujhhgtg.wekit.ui.utils.ExtensionDrawable
import dev.ujhhgtg.wekit.ui.utils.ExtensionIcon
import dev.ujhhgtg.wekit.ui.utils.ListItem
import dev.ujhhgtg.wekit.ui.utils.showComposeDialog
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.android.showToast
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier as JavaModifier

object WeChatMessageContextMenuApi : ApiFeature(), IResolveDex {

    override val technicalId = "聊天界面消息菜单扩展"
    override val nameRes = R.string.feature_we_chat_message_context_menu_api_name
    override val categoryIds = listOf(FeatureCategoryIds.API)
    override val descriptionRes = R.string.feature_we_chat_message_context_menu_api_description

    fun interface IMenuItemsProvider {
        fun getMenuItems(): List<MenuItem>
    }

    sealed interface MultiSelectSupport {
        data object Auto : MultiSelectSupport
        data object Unsupported : MultiSelectSupport
        class Adapted(
            val isSupported: (List<MessageInfo>) -> Boolean,
            val onClick: (View, ChattingContext, List<MessageInfo>) -> Unit
        ) : MultiSelectSupport
    }

    data class MenuItem(
        val id: Int,
        val text: String, val drawable: Drawable,
        val imageVector: ImageVector,
        val isSupported: (MessageInfo) -> Boolean,
        val multiSelect: MultiSelectSupport = MultiSelectSupport.Auto,
        val onClick: (View, ChattingContext, MessageInfo) -> Unit
    )

    @JvmInline
    value class ChattingContext(val instance: Any) {
        val activity: Activity
            get() = instance.reflekt()
                .firstMethod {
                    returnType = Activity::class
                }.invoke()!! as Activity
    }

    private const val TAG = "WeChatMessageContextMenuApi"

    private const val MERGED_MENU_ITEM_ID = 777000

    private val providers = mutableSetOf<IMenuItemsProvider>()

    // ==========================================
    // 效能優化：對長按菜單的回調進行全局反射緩存
    // ==========================================
    private var longClickListenerFieldCache: java.lang.reflect.Field? = null
    private var chattingContextFieldCache: java.lang.reflect.Field? = null
    private var cleanupFieldsCache: List<java.lang.reflect.Field>? = null
    private val cleanupMethodCache = java.util.concurrent.ConcurrentHashMap<Class<*>, java.lang.reflect.Method>()
    private var componentFieldCache: java.lang.reflect.Field? = null
    private var componentChattingContextFieldCache: java.lang.reflect.Field? = null

    fun addProvider(provider: IMenuItemsProvider) {
        providers += provider
    }

    fun removeProvider(provider: IMenuItemsProvider) {
        providers -= provider
    }

    private fun currentMenuItems(): List<MenuItem> =
        providers.flatMap(IMenuItemsProvider::getMenuItems)

    val methodCreateMenu by dexMethod {
        searchPackages("com.tencent.mm.ui.chatting.viewitems")
        matcher {
            usingEqStrings("MicroMsg.ChattingItem", "msg is null!")
        }
    }
    private val methodSelectMenuItem by dexMethod {
        searchPackages("com.tencent.mm.ui.chatting.viewitems")
        matcher {
            usingEqStrings("MicroMsg.ChattingItem", "context item select failed, null dataTag")
        }
    }

    private const val MULTI_SELECT_BAR = "com.tencent.mm.ui.chatting.ChattingFooterMoreBtnBar"

    private val methodMultiSetButtonListener by dexMethod {
        matcher {
            declaredClass = MULTI_SELECT_BAR
            paramTypes("int", $$"android.view.View$OnClickListener")
            returnType = "void"
            usingEqStrings("set button listener error button index %d")
        }
    }
    private val methodMultiRebuildButtons by dexMethod {
        matcher {
            declaredClass = MULTI_SELECT_BAR
            paramCount = 0
            returnType = "void"
            addInvoke { name = "removeAllViews"; paramCount = 0 }
        }
    }
    private val methodMultiUpdateSelection by dexMethod {
        matcher {
            declaredClass = MULTI_SELECT_BAR
            paramTypes("int")
            returnType = "void"
            addInvoke { name = "setEnabled"; paramTypes("boolean") }
        }
    }
    private val methodMultiGetSelectedMessages by dexMethod {
        searchPackages("com.tencent.mm.ui.chatting.component")
        matcher {
            declaredClass { addFieldForType(MULTI_SELECT_BAR) }
            paramCount = 0
            returnType = "java.util.List"
            addInvoke {
                declaredClass = "java.util.Collections"
                name = "sort"
                paramTypes("java.util.List", "java.util.Comparator")
            }
        }
    }

    private var currentViewRef: WeakReference<View>? = null
    private var menuDismissHooked = false

    private fun hookMenuDismissOnce(menuBuilder: Any) {
        if (menuDismissHooked) return

        val longClickListener = menuBuilder.reflekt()
            .firstFieldOrNull {
                type {
                    it isSubclassOf View.OnLongClickListener::class
                }
            }
            ?.get() ?: return
        val dismissListener = longClickListener.reflekt()
            .firstFieldOrNull { type = PopupWindow.OnDismissListener::class }
            ?.get() ?: return

        menuDismissHooked = true

        dismissListener.javaClass.reflekt()
            .firstMethod { name = "onDismiss"; parameterCount = 0 }
            .hookAfter {
                currentViewRef = null
            }
    }

    private fun getLongClickListenerFromOnSelectHandler(thisObject: Any): View.OnLongClickListener {
        if (longClickListenerFieldCache == null) {
            longClickListenerFieldCache = thisObject.reflekt()
                .firstField {
                    type {
                        it isSubclassOf View.OnLongClickListener::class
                    }
                }.field.apply { isAccessible = true }
        }
        return longClickListenerFieldCache!!.get(thisObject) as View.OnLongClickListener
    }

    private fun getChattingContextFromLongClickListener(
        viewOnLongClickListener: View.OnLongClickListener
    ): ChattingContext {
        if (chattingContextFieldCache == null) {
            chattingContextFieldCache = viewOnLongClickListener.reflekt()
                .firstField {
                    type = WeMessageApi.classChattingContext.clazz
                    superclass()
                }.field.apply { isAccessible = true }
        }
        val ctx = chattingContextFieldCache!!.get(viewOnLongClickListener)!!
        return ChattingContext(ctx)
    }

    private fun finishMenuSelection(viewOnLongClickListener: View.OnLongClickListener) {
        if (cleanupFieldsCache == null) {
            cleanupFieldsCache = viewOnLongClickListener.reflekt().fields {
                type { type ->
                    !type.isInterface &&
                        JavaModifier.isAbstract(type.modifiers) &&
                        type.declaredMethods.count { JavaModifier.isAbstract(it.modifiers) } == 1 &&
                        type.declaredMethods.single { JavaModifier.isAbstract(it.modifiers) }.let {
                            it.parameterCount == 0 && it.returnType == Void.TYPE
                        }
                }
            }.map { it.field.apply { isAccessible = true } }
        }
        
        val fields = cleanupFieldsCache!!
        check(fields.size == 2) {
            "expected two message menu cleanup callbacks, found ${fields.size}"
        }
        for (field in fields) {
            val callback = field.get(viewOnLongClickListener) ?: continue
            val callbackClass = callback.javaClass
            val method = cleanupMethodCache.getOrPut(callbackClass) {
                callback.reflekt().firstMethod {
                    parameterCount = 0
                    returnType = Void.TYPE
                }.method.apply { isAccessible = true }
            }
            method.invoke(callback)
        }
    }

    private fun bindMultiSelectButton(bar: LinearLayout, forwardListener: View.OnClickListener) {
        if (componentFieldCache == null) {
            componentFieldCache = forwardListener.reflekt().firstField {
                type = methodMultiGetSelectedMessages.method.declaringClass
            }.field.apply { isAccessible = true }
        }
        val component = componentFieldCache!!.get(forwardListener)!!
        
        if (componentChattingContextFieldCache == null) {
            componentChattingContextFieldCache = component.reflekt().firstField {
                type = WeMessageApi.classChattingContext.clazz
                superclass()
            }.field.apply { isAccessible = true }
        }
        val ctxInstance = componentChattingContextFieldCache!!.get(component)!!
        val chattingContext = ChattingContext(ctxInstance)

        val button = bar.getTag(R.id.wekit_multi_select_button) as ImageView?
            ?: (bar.getChildAt(0).javaClass.reflekt().firstConstructor {
                parameters(Context::class)
            }.newInstance(bar.context) as ImageView).apply {
                setImageDrawable(ExtensionDrawable())
                scaleType = ImageView.ScaleType.CENTER
                setBackgroundResource(0)
                contentDescription = "WeKit"
                tooltipText = "WeKit"
                bar.setTag(R.id.wekit_multi_select_button, this)
            }
        button.setOnClickListener { view ->
            if (!view.isEnabled) return@setOnClickListener
            try {
                val selected = methodMultiGetSelectedMessages.method.invoke(component) as List<*>
                if (selected.isEmpty()) return@setOnClickListener
                showMultiSelectMenuDialog(view, chattingContext, selected.map { MessageInfo(it!!) })
            } catch (ex: Throwable) {
                WeLogger.e(TAG, "exception occurred while opening multi-select menu", ex)
            }
        }
        attachMultiSelectButton(bar, button)
    }

    private fun attachMultiSelectButton(bar: LinearLayout, button: ImageView) {
        if (button.parent == null) {
            val forwardButton = bar.getChildAt(0)
            bar.addView(
                button, 0,
                LinearLayout.LayoutParams(forwardButton.layoutParams as LinearLayout.LayoutParams)
            )
            button.isEnabled = forwardButton.isEnabled
            button.isClickable = forwardButton.isClickable
            button.alpha = forwardButton.alpha
        }
        button.visibility = if (currentMenuItems().any {
            it.multiSelect !is MultiSelectSupport.Unsupported
        }) View.VISIBLE else View.GONE
    }

    override fun onEnable() {
        methodCreateMenu.hookBefore {
            val menu = args[0]!!

            val curView = args[1] as View
            val tag = curView.tag
            currentViewRef = WeakReference(curView)

            val msgInfo = WeMessageApi.getMsgInfoFromTag(tag)
            val msgInfoWrapper = MessageInfo(msgInfo)

            try {
                val addMenuItem = menu.reflekt()
                    .firstMethod {
                        parameters(Int::class, CharSequence::class, Drawable::class)
                        returnType = android.view.MenuItem::class
                    }

                val applicableItems = currentMenuItems()
                    .filter { it.isSupported(msgInfoWrapper) }

                if (MergeChatMessageContextMenuItems.isEnabled) {
                    if (applicableItems.isNotEmpty()) {
                        addMenuItem.invoke(MERGED_MENU_ITEM_ID, "WeKit", ExtensionIcon)
                    }
                } else {
                    for (item in applicableItems) {
                        addMenuItem.invoke(item.id, "${item.text} [K]", item.drawable)
                    }
                }
            } catch (ex: Throwable) {
                WeLogger.e(
                    TAG,
                    "exception occurred threw while providing menu items",
                    ex
                )
            }

            try {
                hookMenuDismissOnce(thisObject!!)
            } catch (ex: Throwable) {
                WeLogger.e(TAG, "failed to hook context menu dismiss", ex)
            }
        }

        methodSelectMenuItem.hookBefore {
            val curView = currentViewRef?.get()
            currentViewRef = null
            if (curView == null) {
                WeLogger.w(TAG, "menu item selected without a recorded chat item view, ignoring")
                return@hookBefore
            }
            val tag = curView.tag
            val msgInfo = WeMessageApi.getMsgInfoFromTag(tag)

            val menuItem = args[0] as android.view.MenuItem
            val msgInfoWrapper = MessageInfo(msgInfo)
            val longClickListener = getLongClickListenerFromOnSelectHandler(thisObject!!)
            val context = getChattingContextFromLongClickListener(longClickListener)
            try {
                if (menuItem.itemId == MERGED_MENU_ITEM_ID) {
                    val applicableItems = currentMenuItems()
                        .filter { it.isSupported(msgInfoWrapper) }
                    showMergedMenuDialog(curView, context, msgInfoWrapper, applicableItems)
                    finishMenuSelection(longClickListener)
                    result = null
                    return@hookBefore
                }

                for (item in currentMenuItems()) {
                    if (item.id == menuItem.itemId) {
                        item.onClick(curView, context, msgInfoWrapper)
                        finishMenuSelection(longClickListener)
                        result = null
                        return@hookBefore
                    }
                }
            } catch (ex: Throwable) {
                WeLogger.e(
                    TAG,
                    "exception occurred while handling click event",
                    ex
                )
            }
        }

        methodMultiSetButtonListener.hookAfter {
            if (args[0] as Int == 0) {
                bindMultiSelectButton(thisObject as LinearLayout, args[1] as View.OnClickListener)
            }
        }
        methodMultiRebuildButtons.hookAfter {
            val bar = thisObject as LinearLayout
            val button = bar.getTag(R.id.wekit_multi_select_button) as? ImageView? ?: return@hookAfter
            attachMultiSelectButton(bar, button)
        }
        methodMultiUpdateSelection.hookAfter {
            val bar = thisObject as LinearLayout
            val button = bar.getTag(R.id.wekit_multi_select_button) as? ImageView? ?: return@hookAfter
            val hasSelection = args[0] as Int > 0
            button.isEnabled = hasSelection
            button.isClickable = hasSelection
            button.alpha = if (hasSelection) 1f else 0.15f
        }
    }

    private fun showMergedMenuDialog(
        view: View,
        chattingContext: ChattingContext,
        msgInfo: MessageInfo,
        items: List<MenuItem>
    ) {
        showComposeDialog(view.context) {
            AlertDialogContent(
                title = { Text(stringResource(R.string.app_name)) },
                text = {
                    LazyColumn(
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.large)
                    ) {
                        items(items) { item ->
                            ListItem(
                                modifier = Modifier.clickable {
                                    onDismiss()
                                    try {
                                        item.onClick(view, chattingContext, msgInfo)
                                    } catch (ex: Throwable) {
                                        WeLogger.e(
                                            TAG,
                                            "exception occurred while handling click event",
                                            ex
                                        )
                                    }
                                },
                                leadingContent = {
                                    Icon(
                                        imageVector = item.imageVector,
                                        contentDescription = item.text
                                    )
                                },
                                content = { Text(item.text) },
                            )
                        }
                    }
                },
                confirmButton = { Button(onDismiss) { Text(stringResource(R.string.dialog_close)) } }
            )
        }
    }

    private class MultiSelectRow(
        val text: String,
        val imageVector: ImageVector,
        val onClick: () -> Unit
    )

    private fun showMultiSelectMenuDialog(
        view: View,
        chattingContext: ChattingContext,
        msgInfos: List<MessageInfo>
    ) {
        val allItems = currentMenuItems()

        val adaptedRows = allItems.mapNotNull { item ->
            val support = item.multiSelect as? MultiSelectSupport.Adapted ?: return@mapNotNull null
            if (!support.isSupported(msgInfos)) return@mapNotNull null
            MultiSelectRow(item.text, item.imageVector) {
                support.onClick(view, chattingContext, msgInfos)
            }
        }

        val autoRows = allItems.mapNotNull { item ->
            if (item.multiSelect !is MultiSelectSupport.Auto) return@mapNotNull null
            if (msgInfos.isEmpty() || !msgInfos.all { item.isSupported(it) }) return@mapNotNull null
            MultiSelectRow(item.text, item.imageVector) {
                for (msgInfo in msgInfos) {
                    try {
                        item.onClick(view, chattingContext, msgInfo)
                    } catch (ex: Throwable) {
                        WeLogger.e(TAG, "exception while applying '${item.text}' to a message", ex)
                    }
                }
            }
        }

        if (adaptedRows.isEmpty() && autoRows.isEmpty()) {
            showToast(
                view.context,
                view.context.localizedChatString(R.string.noncompose_message_menu_no_actions),
            )
            return
        }

        showComposeDialog(view.context) {
            AlertDialogContent(
                title = {
                    Text(
                        pluralStringResource(
                            R.plurals.noncompose_message_menu_selected_title,
                            msgInfos.size,
                            msgInfos.size,
                        ),
                    )
                },
                textTopSpacing = 0.dp,
                text = {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        if (adaptedRows.isNotEmpty()) {
                            item {
                                MultiSelectMenuSection(
                                    title = stringResource(R.string.noncompose_message_menu_adapted_section),
                                    rows = adaptedRows,
                                    onDismiss = { onDismiss() },
                                )
                            }
                        }
                        if (autoRows.isNotEmpty()) {
                            item {
                                MultiSelectMenuSection(
                                    title = stringResource(R.string.noncompose_message_menu_automatic_section),
                                    rows = autoRows,
                                    onDismiss = { onDismiss() },
                                )
                            }
                        }
                    }
                },
                confirmButton = { Button(onDismiss) { Text(stringResource(R.string.dialog_close)) } }
            )
        }
    }

    @Composable
    private fun MultiSelectMenuSection(
        title: String,
        rows: List<MultiSelectRow>,
        onDismiss: () -> Unit,
    ) {
        SegmentedColumn(
            title = title,
            contentPadding = PaddingValues(0.dp),
            titlePadding = PaddingValues(start = 16.dp, top = 8.dp, bottom = 8.dp),
        ) {
            rows.forEach { row ->
                item {
                    BaseWidget(
                        title = row.text,
                        icon = row.imageVector,
                        onClick = {
                            onDismiss()
                            try {
                                row.onClick()
                            } catch (ex: Throwable) {
                                WeLogger.e(TAG, "exception occurred while handling multi-select click", ex)
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onDisable() {
        currentViewRef = null
        menuDismissHooked = false
    }
}
