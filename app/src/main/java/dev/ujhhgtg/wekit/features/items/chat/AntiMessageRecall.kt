package dev.ujhhgtg.wekit.features.items.chat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexConstructor
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.api.core.WeDatabaseApi
import dev.ujhhgtg.wekit.features.api.core.WeMessageApi
import dev.ujhhgtg.wekit.features.api.core.WeXmlParserApi
import dev.ujhhgtg.wekit.features.api.core.models.MessageInfo
import dev.ujhhgtg.wekit.features.api.core.models.MessageType
import dev.ujhhgtg.wekit.features.api.ui.WeChatMessageViewApi
import dev.ujhhgtg.wekit.features.core.ClickableFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.preferences.WePrefs
import dev.ujhhgtg.wekit.preferences.WePrefs.Companion.prefOption
import dev.ujhhgtg.wekit.ui.content.TextButton
import dev.ujhhgtg.wekit.ui.content.m3.BaseWidget
import dev.ujhhgtg.wekit.ui.content.m3.DropDownMenuWidget
import dev.ujhhgtg.wekit.ui.content.m3.DropdownOption
import dev.ujhhgtg.wekit.ui.content.m3.SegmentedColumn
import dev.ujhhgtg.wekit.ui.content.m3.SwitchWidget
import dev.ujhhgtg.wekit.ui.utils.DeleteIcon
import dev.ujhhgtg.wekit.ui.utils.dpToPx
import dev.ujhhgtg.wekit.ui.utils.findViewWhich
import dev.ujhhgtg.wekit.ui.utils.showComposeDialog
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.android.isDarkMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

object AntiMessageRecall : ClickableFeature(), IResolveDex, WeXmlParserApi.IAfterParseListener,
    WeChatMessageViewApi.ICreateViewListener {

    override val technicalId = "防撤回"
    override val nameRes = R.string.feature_anti_message_recall_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_anti_message_recall_description

    private const val TAG = "AntiMessageRecall"

    private var recallOutgoing by prefOption("recall_outgoing", false)
    private var badgeType by prefOption("recall_badge_type", BADGE_TYPE_ICON)
    // WeChat only marks a message as revoked AFTER overwriting its row in place (destroying the
    // content). Our blocked recalls leave the row intact and unmarked, so the recalled list must be
    // tracked here, persisted as "<talker>\u001F<msgSvrId>" entries.
    private var recalledRecords by prefOption("recall_records", emptySet())

    // In-memory mirror of [recalledRecords] for the per-bind hot path.
    @Volatile
    private var recalledKeyCache: Set<String> = emptySet()

    // Content views currently dimmed by us, keyed by their bound row, so a rebind restores the
    // exact view we changed instead of clobbering other features' animations (e.g.
    // MessageEntranceAnimation).
    private val dimmedContentViews =
        Collections.synchronizedMap(WeakHashMap<View, View>())
    private val dimmedAvatarViews =
        Collections.synchronizedMap(WeakHashMap<View, View>())
    private val badges = Collections.synchronizedMap(WeakHashMap<View, RecallBadge>())

    // Scenes currently recalling a self-sent message, keyed by the NetSceneRevokeMsg instance, so
    // the scene-end hook can tell which message row the host is about to destroy.
    private val pendingRecallMsgs = Collections.synchronizedMap(WeakHashMap<Any, MessageInfo>())

    // 缓存反射方法、View 类型与资源 ID 判定，避免滑动列表时高频反射、查资源表与字符串分配
    private val NO_METHOD = Any()
    private val mainContainerMethodCache = ConcurrentHashMap<Class<*>, Any>()
    private val contentClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    private val avatarClassCache = ConcurrentHashMap<Class<*>, Boolean>()
    private val avatarIdCache = ConcurrentHashMap<Int, Boolean>()

    // Unique to NetSceneRevokeMsg's notice converter across the supported host range; anchors the
    // scene class without hard-coding its obfuscated name.
    private const val REVOKE_INVOKE_MESSAGE_XML =
        "<sysmsg type=\"invokeMessage\"><invokeMessage><text><![CDATA[%s]]></text><timestamp><![CDATA[%s]]></timestamp><link><text><![CDATA[%s]]></text></link><preContent><![CDATA[%s]]></preContent><type><![CDATA[%s]]></type><msgSource><![CDATA[%s]]></msgSource></invokeMessage></sysmsg>"

    private const val TYPE_KEY = $$".sysmsg.$type"
    private const val RECORD_SEPARATOR = "\u001F"
    private const val RECALL_ALPHA = 0.4f
    private const val BADGE_SIZE_DP = 28
    private const val BADGE_PADDING_DP = 6
    private const val BADGE_GAP_DP = 4

    private const val BADGE_TYPE_ICON = "icon"
    private const val BADGE_TYPE_TEXT = "text"

    private val badgeIconLight = "#C62828".toColorInt()
    private val badgeCircleLight = "#FFCDD2".toColorInt()
    private val badgeIconDark = "#EF9A9A".toColorInt()
    private val badgeCircleDark = "#3E1C1C".toColorInt()

    private class RecallBadge(
        val view: View,
        val isSelfSender: Boolean,
        var anchor: View,
        var visualAnchor: View,
        val gapPx: Float,
        val preDrawListener: ViewTreeObserver.OnPreDrawListener,
        val rowLocation: IntArray = IntArray(2),
        val anchorLocation: IntArray = IntArray(2),
        val tempLocation: IntArray = IntArray(2),
    )

    private fun encodeKey(talker: String, serverId: Long) = "$talker$RECORD_SEPARATOR$serverId"

    // NetSceneRevokeMsg (scene 594, /cgi-bin/micromsg-bin/revokemsg): recalling a message sent from
    // this device never parses a revoke sysmsg — the scene rewrites the message row in place at
    // scene end (notice converter, isSend reset, row update), so the XML parser hook never sees it.
    // The constructor receives the target message; capture it for the scene-end hook.
    private val methodRevokeMsgSceneInit by dexConstructor {
        matcher {
            declaredClass {
                usingEqStrings(REVOKE_INVOKE_MESSAGE_XML)
            }
            paramCount = 3
        }
    }

    private val methodRevokeMsgSceneEnd by dexMethod {
        matcher {
            declaredClass {
                usingEqStrings(REVOKE_INVOKE_MESSAGE_XML)
            }
            name = "onGYNetEnd"
            paramCount = 6
        }
    }

    override fun onEnable() {
        recalledKeyCache = recalledRecords
        WeXmlParserApi.addListener(this)
        WeChatMessageViewApi.addListener(this)

        methodRevokeMsgSceneInit.hookBefore {
            val captured = MessageInfo(args[0]!!)
            pendingRecallMsgs[thisObject!!] = captured
        }

        methodRevokeMsgSceneEnd.hookBefore {
            if (!recallOutgoing) {
                WeLogger.i(TAG, "revoke scene end skipped: recall outgoing disabled")
                return@hookBefore
            }
            val msgInfo = pendingRecallMsgs.remove(thisObject!!)
            if (msgInfo == null) {
                WeLogger.i(TAG, "revoke scene end skipped: no captured message")
                return@hookBefore
            }
            // Recall rejected (e.g. the 2-minute window expired): keep WeChat's own failure path,
            // the message row was never rewritten anyway.
            val errType = args[1] as Int
            val errCode = args[2] as Int
            if (errType != 0 || errCode != 0) {
                WeLogger.i(TAG, "revoke scene end skipped: scene failed")
                return@hookBefore
            }
            if (!msgInfo.isSelfSender) {
                WeLogger.i(TAG, "revoke scene end skipped: not self sender")
                return@hookBefore
            }

            // Resolve the scene queue wrapper first: if that fails we bail out without recording,
            // so the original body keeps running and the recall just behaves unblocked.
            val sceneEndField = thisObject!!.reflekt().firstField {
                type { it.isInterface && it.declaredMethods.any { m -> m.name == "onSceneEnd" } }
            }
            val sceneWrapper = sceneEndField.get(thisObject!!)!!
            @Suppress("UNCHECKED_CAST")
            val sceneWrapperType = sceneEndField.self.type as Class<Any>
            val sceneEnd = sceneWrapperType.reflekt()
                .firstMethod { name = "onSceneEnd"; parameterCount = 4 }

            // Replicate the trailing queue completion of the skipped body so the NetScene queue and
            // the chat UI (progress dialog dismissal, refresh) finish the scene normally.
            sceneEnd.invoke(sceneWrapper, errType, errCode, args[3], thisObject)

            val key = encodeKey(msgInfo.talker, msgInfo.serverId)
            recalledKeyCache = recalledKeyCache + key
            recalledRecords = recalledKeyCache
            WeLogger.i(TAG, "kept recalled self message: $key")
            refreshBoundViews(msgInfo)
            result = null
        }
    }

    override fun onDisable() {
        WeXmlParserApi.removeListener(this)
        WeChatMessageViewApi.removeListener(this)
    }

    override fun onParse(param: HookParam, result: MutableMap<String, Any?>) {
        val args = param.args
        val xmlContent = args[0] as? String ?: ""
        val rootTag = args[1] as? String ?: ""

        if (rootTag != "sysmsg" || !xmlContent.contains("revokemsg")) {
            return
        }

        if (result[TYPE_KEY] == "revokemsg") {
            val cursor = WeDatabaseApi.rawQuery(
                "SELECT type,content,talker,createTime,lvbuffer,msgId,msgSvrId,isSend FROM message WHERE msgSvrId = ?",
                arrayOf(result[".sysmsg.revokemsg.newmsgid"] as? String? ?: return)
            )

            cursor.use { cursor ->
                if (cursor.moveToFirst()) {
                    val msgInfo = MessageInfo(WeMessageApi.convertMsgInfoInstanceFromCursor(cursor))

                    if (msgInfo.isSelfSender && !recallOutgoing) {
                        WeLogger.i(TAG, "sender is self and not recall outgoing, skipping")
                        return
                    }

                    result[TYPE_KEY] = null

                    val key = encodeKey(msgInfo.talker, msgInfo.serverId)
                    recalledKeyCache = recalledKeyCache + key
                    recalledRecords = recalledKeyCache

                    WeLogger.i(TAG, "recorded message revoke: $key")
                    refreshBoundViews(msgInfo)
                }
            }
        }
    }

    // The recall usually arrives while the message row is on screen; restyle it immediately
    // instead of waiting for the next rebind.
    private fun refreshBoundViews(msgInfo: MessageInfo) {
        WeChatMessageViewApi.findBoundViews {
            it.talker == msgInfo.talker && it.serverId == msgInfo.serverId
        }.forEach { (view, boundMsgInfo) ->
            // onParse may run off the main thread; re-check the binding inside the posted block so
            // a view recycled in between is never styled for the wrong message.
            view.post {
                val current = WeChatMessageViewApi.getBoundMessage(view) ?: return@post
                if (current.instance === boundMsgInfo.instance) {
                    applyRecallStyle(view, current)
                }
            }
        }
    }

    override fun onCreateView(param: HookParam, view: View) {
        val msgInfo = WeChatMessageViewApi.getMsgInfoFromParam(param)
        clearRecallStyle(view)
        if (isRecalled(msgInfo)) {
            applyRecallStyle(view, msgInfo)
        }
    }

    private fun isRecalled(msgInfo: MessageInfo): Boolean =
        encodeKey(msgInfo.talker, msgInfo.serverId) in recalledKeyCache

    // ── recalled-message styling ──────────────────────────────────────────────

    private fun applyRecallStyle(view: View, msgInfo: MessageInfo) {
        val contentView = findMessageContent(view) ?: return
        val previous = dimmedContentViews.put(view, contentView)
        if (previous != null && previous !== contentView) previous.alpha = 1f
        contentView.alpha = RECALL_ALPHA

        // 仅联系人撤回时让头像变暗，自己撤回保持原样
        if (!msgInfo.isSelfSender) {
            val avatarView = findAvatarView(view)
            if (avatarView != null) {
                val prevAvatar = dimmedAvatarViews.put(view, avatarView)
                if (prevAvatar != null && prevAvatar !== avatarView) prevAvatar.alpha = 1f
                avatarView.alpha = RECALL_ALPHA
            }
        } else {
            dimmedAvatarViews.remove(view)?.alpha = 1f
        }

        attachRecallBadge(view, msgInfo.isSelfSender, contentView)
    }

    private fun clearRecallStyle(view: View) {
        dimmedContentViews.remove(view)?.alpha = 1f
        dimmedAvatarViews.remove(view)?.alpha = 1f
        removeRecallBadge(view)
    }

    private fun findMessageContent(view: View): View? {
        val holder = view.tag
        val mainContainer = holder?.let {
            val clazz = it.javaClass
            val cached = mainContainerMethodCache.getOrPut(clazz) {
                runCatching {
                    clazz.reflekt()
                        .firstMethodOrNull {
                            name = "getMainContainerView"
                            parameterCount = 0
                            superclass()
                        }
                        ?.self?.apply { isAccessible = true }
                }.getOrNull() ?: NO_METHOD
            }
            if (cached is Method) {
                runCatching { cached.invoke(it) as? View }.getOrNull()
            } else {
                null
            }
        }
        if (mainContainer != null && !isAvatarView(mainContainer)) return mainContainer

        // 兜底查找：跳过头像（From 布局里头像排在气泡前面，且同样带有 viewitems 的 tag）
        return view.findViewWhich {
            it.isVisible && isTaggedBubbleView(it) && !isAvatarView(it)
        }
    }

    private fun findAvatarView(view: View): View? =
        view.findViewWhich { it.isVisible && isAvatarView(it) }

    private fun isAvatarView(view: View): Boolean {
        val isAvatarClass = avatarClassCache.getOrPut(view.javaClass) {
            view.javaClass.simpleName.contains("Avatar", ignoreCase = true)
        }
        if (isAvatarClass) return true

        val parent = view.parent as? View
        if (parent != null) {
            val isParentAvatar = avatarClassCache.getOrPut(parent.javaClass) {
                parent.javaClass.simpleName.contains("Avatar", ignoreCase = true)
            }
            if (isParentAvatar) return true
        }

        val desc = view.contentDescription
        if (desc != null && (desc.contains("头像") || desc.contains("avatar", ignoreCase = true))) {
            return true
        }

        val id = view.id
        if (id != View.NO_ID) {
            return avatarIdCache.getOrPut(id) {
                runCatching { view.resources.getResourceEntryName(id) }
                    .getOrNull()
                    ?.contains("avatar", ignoreCase = true) == true
            }
        }
        return false
    }

    private fun isTaggedBubbleView(view: View): Boolean =
        view.tag?.javaClass?.name?.startsWith("com.tencent.mm.ui.chatting.viewitems") == true

    private fun isContentViewClass(clazz: Class<*>): Boolean =
        contentClassCache.getOrPut(clazz) {
            val name = clazz.simpleName
            name.contains("Text", ignoreCase = true) ||
                name.contains("Image", ignoreCase = true) ||
                name.contains("Button", ignoreCase = true)
        }

    // 向上查找真正带有气泡/卡片背景的视觉容器：
    // 解决接收的聊天记录/小程序卡片 anchor 仅指向顶部标题导致 Y 轴偏上的问题；
    // 引用消息的外层容器无背景，不会误包含底部的引用框。
    private fun resolveVisualAnchor(row: View, anchor: View): View {
        val rowWidth = row.width
        if (rowWidth == 0) return anchor
        var visualAnchor = anchor
        var parent = anchor.parent
        val maxBubbleWidth = (rowWidth * 0.95f).toInt()
        while (parent is View && parent !== row) {
            if (parent.width in 1 until maxBubbleWidth && parent.background != null) {
                visualAnchor = parent
            }
            parent = parent.parent
        }
        return visualAnchor
    }

    private fun attachRecallBadge(row: View, isSelfSender: Boolean, anchor: View) {
        if (badges.containsKey(row)) return

        val rowGroup = row as? ViewGroup ?: return
        val context = row.context
        val dark = context.isDarkMode
        val iconColor = if (dark) badgeIconDark else badgeIconLight
        val circleColor = if (dark) badgeCircleDark else badgeCircleLight
        val badgeView: View = if (badgeType == BADGE_TYPE_TEXT) {
            TextView(context).apply {
                text = context.localizedChatString(R.string.chat_anti_recall_badge_text_content)
                textSize = 12f
                setTextColor(iconColor)
                includeFontPadding = false
                val hPad = BADGE_PADDING_DP.dpToPx(context)
                val vPad = (BADGE_PADDING_DP / 2).dpToPx(context)
                setPadding(hPad, vPad, hPad, vPad)
                background = GradientDrawable().apply {
                    cornerRadius = (BADGE_SIZE_DP / 2).dpToPx(context).toFloat()
                    setColor(circleColor)
                }
            }
        } else {
            RecallBadgeIconView(context, iconColor, circleColor)
        }
        // Not a child of the dimmed content row, so it must dim itself.
        badgeView.alpha = RECALL_ALPHA
        val size = BADGE_SIZE_DP.dpToPx(context)
        val params = if (badgeType == BADGE_TYPE_TEXT) {
            RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        } else {
            RelativeLayout.LayoutParams(size, size)
        }

        // 在挂载时一次性解除裁剪限制，避免每帧重复设置
        rowGroup.clipChildren = false
        rowGroup.clipToPadding = false
        (rowGroup.parent as? ViewGroup)?.clipChildren = false
        rowGroup.addView(badgeView, params)

        val gapPx = BADGE_GAP_DP.dpToPx(context).toFloat()
        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            badges[row]?.let { positionRecallBadge(row, it) }
            true
        }
        badges[row] = RecallBadge(
            view = badgeView,
            isSelfSender = isSelfSender,
            anchor = anchor,
            visualAnchor = resolveVisualAnchor(row, anchor),
            gapPx = gapPx,
            preDrawListener = preDrawListener,
        )
        row.viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }

    private fun removeRecallBadge(row: View) {
        val badge = badges.remove(row) ?: return
        row.viewTreeObserver.removeOnPreDrawListener(badge.preDrawListener)
        (row as? ViewGroup)?.removeView(badge.view)
    }

    private fun positionRecallBadge(row: View, badge: RecallBadge) {
        val rowWidth = row.width
        if (!row.isAttachedToWindow || rowWidth == 0) return

        var anchor = badge.anchor
        var visualAnchor = badge.visualAnchor
        if (!anchor.isAttachedToWindow || anchor.width == 0) {
            anchor = findMessageContent(row) ?: return
            badge.anchor = anchor
            visualAnchor = resolveVisualAnchor(row, anchor)
            badge.visualAnchor = visualAnchor
        } else if (visualAnchor === anchor) {
            // attach 时若 row 尚未完成布局（width == 0），在首次绘制前补算一次 visualAnchor
            val resolved = resolveVisualAnchor(row, anchor)
            if (resolved !== visualAnchor) {
                visualAnchor = resolved
                badge.visualAnchor = resolved
            }
        }

        val badgeView = badge.view
        val badgeWidth = badgeView.measuredWidth
        val badgeHeight = badgeView.measuredHeight
        if (badgeWidth == 0 || badgeHeight == 0) return

        val rowLoc = badge.rowLocation
        val anchorLoc = badge.anchorLocation
        val tempLoc = badge.tempLocation
        row.getLocationOnScreen(rowLoc)
        visualAnchor.getLocationOnScreen(anchorLoc)

        val anchorLeft = anchorLoc[0] - rowLoc[0]
        val anchorRight = anchorLeft + visualAnchor.width
        val anchorTop = anchorLoc[1] - rowLoc[1]

        // 1. 基于完整视觉气泡计算垂直居中目标 Y 坐标
        val targetY = (anchorTop + visualAnchor.height * 0.5f - badgeHeight * 0.5f)
            .coerceIn(0f, (row.height - badgeHeight).toFloat())
        val badgeBottom = targetY + badgeHeight

        var effectiveLeft = anchorLeft
        var effectiveRight = anchorRight
        val maxContainerWidth = (rowWidth * 0.95f).toInt()
        val maxSideOffset = badgeWidth * 2

        // 2. 递归寻找实际有视觉意义的组件，动态扩展边界（全程零对象分配）
        fun traverse(v: View) {
            if (v === badgeView || !v.isVisible || v.width == 0 || v.alpha == 0f) return

            if (v.width >= maxContainerWidth) {
                if (v is ViewGroup) {
                    for (i in 0 until v.childCount) traverse(v.getChildAt(i))
                }
                return
            }

            val isVisualNode = v.background != null ||
                v is ImageView ||
                v is TextView ||
                v is ProgressBar ||
                isContentViewClass(v.javaClass)

            if (isVisualNode && v !== visualAnchor) {
                v.getLocationOnScreen(tempLoc)
                val vTop = tempLoc[1] - rowLoc[1]
                val vBottom = vTop + v.height

                if (vTop < badgeBottom && vBottom > targetY) {
                    val vLeft = tempLoc[0] - rowLoc[0]
                    val vRight = vLeft + v.width
                    if (badge.isSelfSender) {
                        if (vRight >= anchorLeft - maxSideOffset && vLeft < effectiveLeft) {
                            effectiveLeft = vLeft
                        }
                    } else {
                        if (vLeft <= anchorRight + maxSideOffset && vRight > effectiveRight) {
                            effectiveRight = vRight
                        }
                    }
                }
            }

            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    traverse(v.getChildAt(i))
                }
            }
        }

        traverse(row)

        val targetX = if (badge.isSelfSender) {
            effectiveLeft - badge.gapPx - badgeWidth
        } else {
            effectiveRight + badge.gapPx
        }

        if (badgeView.translationX != targetX || badgeView.translationY != targetY) {
            badgeView.translationX = targetX
            badgeView.translationY = targetY
        }
    }

    // Same icon style as SwipeMessageOperations' swipe action icons: a tinted vector glyph on a
    // circular backdrop, in red to mark the message as deleted.
    @SuppressLint("AppCompatCustomView")
    private class RecallBadgeIconView(
        context: Context,
        iconColor: Int,
        circleColor: Int,
    ) : ImageView(context) {
        init {
            scaleType = ScaleType.CENTER_INSIDE
            // Tint a fresh copy so the shared icon singleton keeps its default color.
            val drawable = DeleteIcon.constantState?.newDrawable()?.mutate() ?: DeleteIcon.mutate()
            drawable.colorFilter = PorterDuffColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
            setImageDrawable(drawable)
            imageTintList = null
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(circleColor)
            }
            val pad = BADGE_PADDING_DP.dpToPx(context)
            setPadding(pad, pad, pad, pad)
        }
    }

    // ── legacy notice migration ────────────────────────────────────────────────

    private sealed interface MigrationState {
        data object Idle : MigrationState
        data object Running : MigrationState
        data class Done(val migrated: Int, val unmatched: Int) : MigrationState
        data object Failed : MigrationState
    }

    private data class LegacyNotice(val msgId: Long, val talker: String, val createTime: Long)

    /**
     * Finds the system-message rows rendered from the old notice template, records their original
     * messages into the new persisted list, and deletes the notice rows.
     */
    private fun migrateLegacyNotices(): Pair<Int, Int> {
        // The 提示格式 option was removed; the last stored template survives in MMKV and is what
        // old notices were rendered with. The MMKV key only exists if the user ever saved a custom
        // value (defaults are applied at read time), so fall back to the historical default.
        val template = WePrefs.default.getString("recall_pattern")
            ?: $$"「$sender」尝试撤回上一条消息 (已阻止)"
        val regex = buildLegacyNoticeRegex(template)
            ?: throw IllegalStateException("invalid stored recall pattern")

        val notices = mutableListOf<LegacyNotice>()
        WeDatabaseApi.rawQuery(
            "SELECT msgId, talker, content, createTime FROM message WHERE type = ${MessageType.SYSTEM.code}",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val content = cursor.getString(2) ?: continue
                if (!regex.matches(content)) continue
                notices += LegacyNotice(
                    msgId = cursor.getLong(0),
                    talker = cursor.getString(1) ?: continue,
                    createTime = cursor.getLong(3),
                )
            }
        }

        var migrated = 0
        var unmatched = 0
        val newKeys = mutableSetOf<String>()
        for (notice in notices) {
            val originalServerId = findOriginalMessage(notice)
            if (originalServerId == null) {
                unmatched++
                continue
            }
            newKeys += encodeKey(notice.talker, originalServerId)
            WeDatabaseApi.delete("message", "msgId = ?", arrayOf(notice.msgId.toString()))
            migrated++
        }

        if (newKeys.isNotEmpty()) {
            recalledKeyCache = recalledKeyCache + newKeys
            recalledRecords = recalledKeyCache
        }
        return migrated to unmatched
    }

    // Legacy notices were injected at original.createTime + 1 (createTime is in seconds), so the
    // original lives one second before the notice in the same chat; fall back to the nearest
    // earlier regular message when that exact second has no surviving row.
    @Suppress("DEPRECATION")
    private fun findOriginalMessage(notice: LegacyNotice): Long? {
        val systemTypes = listOf(
            MessageType.SYSTEM.code,
            MessageType.SYSTEM_NOTICE.code,
            MessageType.RECALL.code,
            MessageType.SYSTEM_LOCATION.code,
        ).joinToString(",")
        val beforeNotice = (notice.createTime - 1).toString()

        WeDatabaseApi.rawQuery(
            "SELECT msgSvrId FROM message WHERE talker = ? AND createTime = ? AND type NOT IN ($systemTypes) ORDER BY msgId DESC LIMIT 1",
            arrayOf(notice.talker, beforeNotice)
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0).takeIf { it != 0L }
        }
        WeDatabaseApi.rawQuery(
            "SELECT msgSvrId FROM message WHERE talker = ? AND createTime < ? AND type NOT IN ($systemTypes) ORDER BY createTime DESC, msgId DESC LIMIT 1",
            arrayOf(notice.talker, beforeNotice)
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0).takeIf { it != 0L }
        }
        return null
    }

    private fun buildLegacyNoticeRegex(template: String): Regex? {
        if (template.isBlank()) return null

        val placeholders = listOf($$"$sender", $$"$sendTime", $$"$recallTime", $$"$content")
        val builder = StringBuilder("^")
        var rest = template
        while (rest.isNotEmpty()) {
            val match = placeholders
                .mapNotNull { placeholder ->
                    rest.indexOf(placeholder).takeIf { it >= 0 }?.let { placeholder to it }
                }
                .minByOrNull { it.second }
            if (match == null) {
                builder.append(Regex.escape(rest))
                break
            }
            val (placeholder, index) = match
            if (index > 0) builder.append(Regex.escape(rest.substring(0, index)))
            builder.append(if (placeholder == $$"$content") """[\s\S]*""" else """[\s\S]+?""")
            rest = rest.substring(index + placeholder.length)
        }
        builder.append('$')

        return runCatching { Regex(builder.toString()) }.getOrNull()
    }

    // ── config dialog ──────────────────────────────────────────────────────────

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var recallOutgoingInput by remember { mutableStateOf(recallOutgoing) }
            var badgeTypeInput by remember { mutableStateOf(badgeType) }
            var migrationState by remember { mutableStateOf<MigrationState>(MigrationState.Idle) }

            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        stringResource(R.string.feature_anti_message_recall_name),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    HorizontalDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        SegmentedColumn(contentPadding = PaddingValues(0.dp)) {
                            item {
                                SwitchWidget(
                                    iconPlaceholder = false,
                                    title = stringResource(R.string.chat_anti_recall_outgoing),
                                    description = stringResource(R.string.chat_anti_recall_outgoing_description),
                                    checked = recallOutgoingInput,
                                    onCheckedChange = {
                                        recallOutgoingInput = it
                                        recallOutgoing = it
                                    },
                                )
                            }
                            item {
                                DropDownMenuWidget(
                                    iconPlaceholder = false,
                                    title = stringResource(R.string.chat_anti_recall_badge_type),
                                    description = null,
                                    value = badgeTypeInput,
                                    options = listOf(
                                        DropdownOption(BADGE_TYPE_ICON, stringResource(R.string.chat_anti_recall_badge_type_icon)),
                                        DropdownOption(BADGE_TYPE_TEXT, stringResource(R.string.chat_anti_recall_badge_type_text)),
                                    ),
                                    onValueChange = {
                                        badgeTypeInput = it
                                        badgeType = it
                                    },
                                )
                            }
                            item {
                                val migrating = migrationState == MigrationState.Running
                                BaseWidget(
                                    iconPlaceholder = false,
                                    title = stringResource(R.string.chat_anti_recall_migrate),
                                    description = when (val state = migrationState) {
                                        MigrationState.Idle -> stringResource(R.string.chat_anti_recall_migrate_description)
                                        MigrationState.Running -> stringResource(R.string.chat_anti_recall_migrating)
                                        is MigrationState.Done -> stringResource(
                                            R.string.chat_anti_recall_migrated,
                                            state.migrated,
                                            state.unmatched,
                                        )
                                        MigrationState.Failed -> stringResource(R.string.chat_anti_recall_migration_failed)
                                    },
                                    isError = migrationState is MigrationState.Failed,
                                    enabled = !migrating,
                                    onClick = {
                                        migrationState = MigrationState.Running
                                        CoroutineScope(Dispatchers.IO).launch {
                                            migrationState = runCatching { migrateLegacyNotices() }
                                                .fold(
                                                    onSuccess = { (migrated, unmatched) ->
                                                        MigrationState.Done(migrated, unmatched)
                                                    },
                                                    onFailure = {
                                                        WeLogger.e(TAG, "legacy notice migration failed", it)
                                                        MigrationState.Failed
                                                    },
                                                )
                                        }
                                    },
                                    trailingContent = {
                                        if (migrating) {
                                            CircularProgressIndicator(modifier = Modifier.size(18.dp))
                                        }
                                    },
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onDismiss) { Text(stringResource(R.string.dialog_close)) }
                    }
                }
            }
        }
    }
}
