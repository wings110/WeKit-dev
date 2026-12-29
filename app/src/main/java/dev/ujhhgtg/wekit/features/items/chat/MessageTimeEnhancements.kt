package dev.ujhhgtg.wekit.features.items.chat

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.api.core.models.MessageInfo
import dev.ujhhgtg.wekit.features.api.ui.WeChatMessageViewApi
import dev.ujhhgtg.wekit.features.core.ClickableFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.i18n.LocalWeKitLocalizedContext
import dev.ujhhgtg.wekit.preferences.WePrefs.Companion.prefOption
import dev.ujhhgtg.wekit.ui.content.AlertDialogContent
import dev.ujhhgtg.wekit.ui.content.Button
import dev.ujhhgtg.wekit.ui.content.TextButton
import dev.ujhhgtg.wekit.ui.content.m3.BaseSupportingWidget
import dev.ujhhgtg.wekit.ui.content.m3.ColorPickerWidget
import dev.ujhhgtg.wekit.ui.content.m3.PlaceholderChips
import dev.ujhhgtg.wekit.ui.content.m3.SegmentedColumn
import dev.ujhhgtg.wekit.ui.content.m3.SwitchWidget
import dev.ujhhgtg.wekit.ui.utils.findViewWhich
import dev.ujhhgtg.wekit.ui.utils.showComposeDialog
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.android.isDarkMode
import dev.ujhhgtg.wekit.utils.android.showToast
import dev.ujhhgtg.wekit.utils.formatEpoch
import java.lang.reflect.Field
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

const val READ_RECEIPTS_MESSAGE_ID_TAG = 0x7E000010
const val READ_RECEIPTS_BINDING_GENERATION_TAG = 0x7E000011
const val READ_RECEIPTS_COUNT_TAG = 0x7E000012
const val READ_RECEIPTS_NATIVE_TEXT_TAG = 0x7E000013
private const val MSG_TIME_LAYOUT_STATE_TAG = 0x7E000014
private const val MSG_TIME_ORIGINAL_BG_TAG = 0x7E000015
private const val MSG_TIME_BG_STATE_TAG = 0x7E000016

private const val LAYOUT_MODE_CENTER = 1
private const val LAYOUT_MODE_END = 2
private const val LAYOUT_MODE_START = 3

private const val BG_STATE_NONE = 0
private const val BG_STATE_LIGHT = 1
private const val BG_STATE_DARK = 2

// 90% 不透明 (0xE6) 的方正微圆角背景色
private val BG_COLOR_LIGHT = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
private val BG_COLOR_DARK = Color.argb(0xE6, 0x1A, 0x1A, 0x1A)

data class ReadReceiptCountState(val count: Int?)

object MessageTimeEnhancements : ClickableFeature(),
    WeChatMessageViewApi.ICreateViewListener {

    override val technicalId = "消息时间增强"
    override val nameRes = R.string.feature_message_time_enhancements_name
    override val categoryIds = listOf(FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_message_time_enhancements_description

    override fun onEnable() {
        refreshConfigCache()
        WeChatMessageViewApi.addListener(this)
    }

    override fun onDisable() {
        WeChatMessageViewApi.removeListener(this)
    }

    private var timeFormat by prefOption("msg_time_pattern", "yyyy/MM/dd HH:mm:ss")
    private var textSize by prefOption("msg_time_text_size", 11)
    private var displayFormat by prefOption("msg_time_display_format", $$"$time | $type")
    private var isAlwaysCentered by prefOption("msg_time_always_centered", false)
    private var isAlwaysVisible by prefOption("msg_time_always_visible", false)
    private var isShowBackground by prefOption("msg_time_show_background", false)
    private var textColorLight by prefOption("msg_time_color_light", "gray")
    private var textColorDark by prefOption("msg_time_color_dark", "gray")

    // 内存配置镜像：避免列表滑动时每条消息重复读取 MMKV
    @Volatile private var cachedTimeFormat: String = "yyyy/MM/dd HH:mm:ss"
    @Volatile private var cachedTextSizeSp: Int = 11
    @Volatile private var cachedDisplayFormat: String = $$"$time | $type"
    @Volatile private var cachedAlwaysCentered: Boolean = false
    @Volatile private var cachedAlwaysVisible: Boolean = false
    @Volatile private var cachedShowBackground: Boolean = false
    @Volatile private var cachedColorLightInt: Int = Color.GRAY
    @Volatile private var cachedColorDarkInt: Int = Color.GRAY
    @Volatile private var compiledTokens: List<FormatToken> = emptyList()
    @Volatile private var configInitialized: Boolean = false

    private val timeTvFieldCache = ConcurrentHashMap<Class<*>, Field>()
    private val noTimeTvFieldClasses = ConcurrentHashMap.newKeySet<Class<*>>()

    // 缓存与屏幕密度、字体缩放相关的像素尺寸
    @Volatile private var cachedDensity = -1f
    @Volatile private var cachedScaledDensity = -1f
    @Volatile private var cachedTextSizeSpForPx = -1
    @Volatile private var cachedEdgeMarginPx = 0
    @Volatile private var cachedVerticalPaddingPx = 0
    @Volatile private var cachedBgVerticalPaddingPx = 0
    @Volatile private var cachedHorizontalBgPaddingPx = 0
    @Volatile private var cachedBgCornerRadiusPx = 0f
    @Volatile private var cachedTextSizePx = 0f

    // 按天缓存本地时区的零点时间戳，消除 $relativeTime 每条消息的 java.time 对象分配
    @Volatile private var cachedDayZoneId: ZoneId? = null
    @Volatile private var cachedTodayStartMillis = 0L
    @Volatile private var cachedYesterdayStartMillis = 0L
    @Volatile private var cachedTomorrowStartMillis = 0L
    @Volatile private var cachedTodayEpochDay = 0L

    private class TimeBgDrawable(color: Int, cornerRadius: Float) : GradientDrawable() {
        init {
            shape = RECTANGLE
            this.cornerRadius = cornerRadius
            setColor(color)
        }
    }

    private sealed interface FormatToken {
        class Literal(val text: String) : FormatToken
        data object Time : FormatToken
        data object RelativeTime : FormatToken
        data object Type : FormatToken
        data object MsgId : FormatToken
        data object MsgSvrId : FormatToken
        data object MentionedUsers : FormatToken
    }

    private val placeholderTokenMap = listOf(
        $$"$mentionedUsers" to FormatToken.MentionedUsers,
        $$"$relativeTime" to FormatToken.RelativeTime,
        $$"$msgSvrId" to FormatToken.MsgSvrId,
        $$"$msgId" to FormatToken.MsgId,
        $$"$time" to FormatToken.Time,
        $$"$type" to FormatToken.Type,
    )

    private fun refreshConfigCache() {
        cachedTimeFormat = timeFormat
        cachedTextSizeSp = textSize
        val fmt = displayFormat
        cachedDisplayFormat = fmt
        compiledTokens = compileTemplate(fmt)
        cachedAlwaysCentered = isAlwaysCentered
        cachedAlwaysVisible = isAlwaysVisible
        cachedShowBackground = isShowBackground
        cachedColorLightInt = parseColorSafe(textColorLight)
        cachedColorDarkInt = parseColorSafe(textColorDark)
        configInitialized = true
    }

    private fun ensureConfigInitialized() {
        if (!configInitialized) {
            refreshConfigCache()
        }
    }

    private fun parseColorSafe(raw: String): Int =
        runCatching { raw.toColorInt() }.getOrElse { Color.GRAY }

    private fun compileTemplate(template: String): List<FormatToken> {
        if ('$' !in template) return listOf(FormatToken.Literal(template))
        val tokens = ArrayList<FormatToken>(8)
        var cursor = 0
        val len = template.length
        while (cursor < len) {
            val dollarIdx = template.indexOf('$', cursor)
            if (dollarIdx < 0) {
                tokens.add(FormatToken.Literal(template.substring(cursor)))
                break
            }
            if (dollarIdx > cursor) {
                tokens.add(FormatToken.Literal(template.substring(cursor, dollarIdx)))
            }
            var matched: Pair<String, FormatToken>? = null
            for (entry in placeholderTokenMap) {
                if (template.startsWith(entry.first, dollarIdx)) {
                    matched = entry
                    break
                }
            }
            if (matched != null) {
                tokens.add(matched.second)
                cursor = dollarIdx + matched.first.length
            } else {
                tokens.add(FormatToken.Literal("$"))
                cursor = dollarIdx + 1
            }
        }
        return tokens
    }

    @Suppress("DEPRECATION")
    private fun ensureDimens(metrics: DisplayMetrics, textSizeSp: Int) {
        val d = metrics.density
        if (d != cachedDensity) {
            cachedEdgeMarginPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12f, metrics).toInt()
            cachedVerticalPaddingPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, metrics).toInt()
            cachedBgVerticalPaddingPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1.5f, metrics).toInt()
            cachedHorizontalBgPaddingPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 5f, metrics).toInt()
            cachedBgCornerRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, metrics)
            cachedDensity = d
        }
        val sd = metrics.scaledDensity
        if (sd != cachedScaledDensity || textSizeSp != cachedTextSizeSpForPx) {
            cachedTextSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp.toFloat(), metrics)
            cachedScaledDensity = sd
            cachedTextSizeSpForPx = textSizeSp
        }
    }

    private fun ensureDayBoundaries(now: Long) {
        val zoneId = ZoneId.systemDefault()
        if (now >= cachedTodayStartMillis && now < cachedTomorrowStartMillis && zoneId == cachedDayZoneId) {
            return
        }
        val today = LocalDate.now(zoneId)
        cachedTodayEpochDay = today.toEpochDay()
        cachedTodayStartMillis = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
        cachedYesterdayStartMillis = today.minusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        cachedTomorrowStartMillis = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        cachedDayZoneId = zoneId
    }

    private fun formatRelativeTime(createTime: Long): String {
        val now = System.currentTimeMillis()
        ensureDayBoundaries(now)

        return when {
            createTime >= cachedTodayStartMillis -> {
                val diff = now - createTime
                if (diff <= 0L) {
                    localizedChatString(R.string.chat_message_time_just_now)
                } else {
                    val mins = diff / 60_000L
                    if (mins < 1L) {
                        localizedChatString(R.string.chat_message_time_just_now)
                    } else {
                        val hours = diff / 3_600_000L
                        if (hours < 1L) {
                            localizedChatQuantity(
                                R.plurals.chat_message_time_minutes_ago,
                                mins.toInt(),
                                mins,
                            )
                        } else {
                            val displayedHours = maxOf(hours, 1L)
                            localizedChatQuantity(
                                R.plurals.chat_message_time_hours_ago,
                                displayedHours.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                                displayedHours,
                            )
                        }
                    }
                }
            }
            createTime >= cachedYesterdayStartMillis -> {
                localizedChatString(R.string.chat_message_time_yesterday)
            }
            else -> {
                val zoneId = cachedDayZoneId ?: ZoneId.systemDefault()
                val msgEpochDay = Instant.ofEpochMilli(createTime).atZone(zoneId).toLocalDate().toEpochDay()
                val epochDay = cachedTodayEpochDay - msgEpochDay
                localizedChatQuantity(
                    R.plurals.chat_message_time_days_ago,
                    epochDay.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    epochDay,
                )
            }
        }
    }

    private fun getFormattedText(msgInfo: MessageInfo): String {
        val tokens = compiledTokens
        if (tokens.isEmpty()) return ""
        if (tokens.size == 1) {
            val only = tokens[0]
            if (only is FormatToken.Literal) return only.text
        }

        val sb = StringBuilder(48)
        for (i in tokens.indices) {
            when (val token = tokens[i]) {
                is FormatToken.Literal -> sb.append(token.text)
                FormatToken.Time -> sb.append(formatEpoch(msgInfo.createTime, cachedTimeFormat))
                FormatToken.RelativeTime -> sb.append(formatRelativeTime(msgInfo.createTime))
                FormatToken.Type -> sb.append(msgInfo.typeCode)
                FormatToken.MsgId -> sb.append(msgInfo.id)
                FormatToken.MsgSvrId -> sb.append(msgInfo.serverId)
                FormatToken.MentionedUsers -> {
                    val users = msgInfo.mentionedUsers
                    if (users.isNotEmpty()) {
                        val atStr = when {
                            msgInfo.isAnnounceAll -> localizedChatString(R.string.chat_message_time_group_announcement)
                            msgInfo.isNotifyAll -> localizedChatString(R.string.chat_message_time_everyone)
                            msgInfo.isAtMe -> localizedChatString(R.string.chat_message_time_me)
                            else -> localizedChatQuantity(
                                R.plurals.chat_message_time_mentioned_people,
                                users.size,
                                users.size,
                            )
                        }
                        sb.append(atStr)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun applyTimeBackground(time: TextView, darkMode: Boolean, showBg: Boolean) {
        val desiredState = when {
            !showBg -> BG_STATE_NONE
            darkMode -> BG_STATE_DARK
            else -> BG_STATE_LIGHT
        }
        val currentBg = time.background
        val currentState = (time.getTag(MSG_TIME_BG_STATE_TAG) as? Int) ?: BG_STATE_NONE

        // 既校验 tag 状态，也校验当前实际的 background 是否被微信原生覆盖/清空
        if (showBg) {
            if (currentState == desiredState && currentBg is TimeBgDrawable) {
                val hp = cachedHorizontalBgPaddingPx
                val vp = cachedBgVerticalPaddingPx
                if (time.paddingLeft != hp || time.paddingRight != hp || time.paddingTop != vp || time.paddingBottom != vp) {
                    time.setPadding(hp, vp, hp, vp)
                }
                return
            }
        } else if (currentState == BG_STATE_NONE && currentBg !is TimeBgDrawable) {
            return
        }

        if (time.getTag(MSG_TIME_ORIGINAL_BG_TAG) == null && currentBg !is TimeBgDrawable) {
            time.setTag(MSG_TIME_ORIGINAL_BG_TAG, currentBg ?: Unit)
        }

        if (showBg) {
            time.background = TimeBgDrawable(
                if (darkMode) BG_COLOR_DARK else BG_COLOR_LIGHT,
                cachedBgCornerRadiusPx
            )
            val hp = cachedHorizontalBgPaddingPx
            val vp = cachedBgVerticalPaddingPx
            time.setPadding(hp, vp, hp, vp)
        } else {
            val orig = time.getTag(MSG_TIME_ORIGINAL_BG_TAG)
            time.background = if (orig is Drawable) orig else null
            time.setPadding(0, cachedVerticalPaddingPx, 0, cachedVerticalPaddingPx)
        }
        time.setTag(MSG_TIME_BG_STATE_TAG, desiredState)
    }

    @SuppressLint("SetTextI18n")
    fun renderMessageTime(
        msgInfo: MessageInfo,
        time: TextView,
        forceVisible: Boolean = false,
        readReceiptCount: Int? = null,
    ) {
        val enhancementActive = isActive
        if (!enhancementActive && !forceVisible) return
        ensureConfigInitialized()
        if (!forceVisible && !cachedAlwaysVisible && !time.isVisible) return

        val context = time.context
        val baseText = if (enhancementActive) {
            getFormattedText(msgInfo)
        } else {
            readReceiptNativeText(
                time.text?.toString().orEmpty(),
                time.getTag(READ_RECEIPTS_NATIVE_TEXT_TAG) as? String,
            )
        }
        val localizedReadText = readReceiptCount?.let {
            localizedChatString(R.string.chat_read_receipts_count, it)
        }
        val finalText = renderReadReceiptText(baseText, localizedReadText, enhancementActive)
        if (!TextUtils.equals(time.text, finalText)) {
            time.text = finalText
        }
        if ((forceVisible || cachedAlwaysVisible) && time.visibility != View.VISIBLE) {
            time.visibility = View.VISIBLE
        }

        if (!enhancementActive) return

        val darkMode = context.isDarkMode
        val parsedColor = if (darkMode) cachedColorDarkInt else cachedColorLightInt
        if (time.currentTextColor != parsedColor) {
            time.setTextColor(parsedColor)
        }

        val metrics = context.resources.displayMetrics
        val targetSizeSp = cachedTextSizeSp
        ensureDimens(metrics, targetSizeSp)

        if (abs(time.textSize - cachedTextSizePx) > 0.5f) {
            time.setTextSize(TypedValue.COMPLEX_UNIT_PX, cachedTextSizePx)
        }

        val edgeMarginPx = cachedEdgeMarginPx
        val verticalPaddingPx = cachedVerticalPaddingPx

        if (!cachedShowBackground && (time.paddingTop != verticalPaddingPx || time.paddingBottom != verticalPaddingPx)) {
            time.setPadding(time.paddingLeft, verticalPaddingPx, time.paddingRight, verticalPaddingPx)
        }

        applyTimeBackground(time, darkMode, cachedShowBackground)

        val lp = time.layoutParams as? RelativeLayout.LayoutParams
        if (lp != null) {
            val targetMode = when {
                cachedAlwaysCentered || msgInfo.type?.isSystem == true -> LAYOUT_MODE_CENTER
                msgInfo.isSelfSender -> LAYOUT_MODE_END
                else -> LAYOUT_MODE_START
            }
            // 将对齐模式与边距打包为单一 Int 状态，状态未变化时跳过 LayoutParams 重写与 requestLayout
            val desiredLayoutState = (targetMode shl 24) or (edgeMarginPx and 0x00FFFFFF)
            val currentLayoutState = time.getTag(MSG_TIME_LAYOUT_STATE_TAG) as? Int

            if (currentLayoutState != desiredLayoutState) {
                when (targetMode) {
                    LAYOUT_MODE_CENTER -> {
                        lp.addRule(RelativeLayout.CENTER_HORIZONTAL)
                        lp.removeRule(RelativeLayout.ALIGN_PARENT_START)
                        lp.removeRule(RelativeLayout.ALIGN_PARENT_END)
                        lp.marginStart = 0
                        lp.marginEnd = 0
                        time.gravity = Gravity.CENTER_HORIZONTAL
                    }
                    LAYOUT_MODE_END -> {
                        lp.removeRule(RelativeLayout.CENTER_HORIZONTAL)
                        lp.removeRule(RelativeLayout.ALIGN_PARENT_START)
                        lp.addRule(RelativeLayout.ALIGN_PARENT_END)
                        lp.marginEnd = edgeMarginPx
                        lp.marginStart = 0
                        time.gravity = Gravity.END
                    }
                    else -> {
                        lp.removeRule(RelativeLayout.CENTER_HORIZONTAL)
                        lp.removeRule(RelativeLayout.ALIGN_PARENT_END)
                        lp.addRule(RelativeLayout.ALIGN_PARENT_START)
                        lp.marginStart = edgeMarginPx
                        lp.marginEnd = 0
                        time.gravity = Gravity.START
                    }
                }
                time.layoutParams = lp
                time.setTag(MSG_TIME_LAYOUT_STATE_TAG, desiredLayoutState)
            }
        }
    }

    override fun onCreateView(
        param: HookParam,
        view: View
    ) {
        val msgInfo = WeChatMessageViewApi.getMsgInfoFromParam(param)

        val time = findTimeTextView(view) ?: return

        val nextGeneration = ((time.getTag(READ_RECEIPTS_BINDING_GENERATION_TAG) as? Long) ?: 0L) + 1L
        time.setTag(READ_RECEIPTS_BINDING_GENERATION_TAG, nextGeneration)

        val trackedMessageId = time.getTag(READ_RECEIPTS_MESSAGE_ID_TAG) as? Long
        val tracked = trackedMessageId == msgInfo.id
        if (!tracked) {
            time.setTag(READ_RECEIPTS_MESSAGE_ID_TAG, null)
            time.setTag(READ_RECEIPTS_COUNT_TAG, null)
            time.setTag(READ_RECEIPTS_NATIVE_TEXT_TAG, null)
        }
        val count = if (tracked) {
            (time.getTag(READ_RECEIPTS_COUNT_TAG) as? ReadReceiptCountState)?.count
        } else {
            null
        }
        renderMessageTime(msgInfo, time, forceVisible = tracked, readReceiptCount = count)
    }

    private fun findTimeTextView(root: View): TextView? {
        val tag = root.tag
        if (tag != null) {
            val clazz = tag.javaClass
            if (clazz !in noTimeTvFieldClasses) {
                val field = timeTvFieldCache[clazz] ?: run {
                    val found = clazz.reflekt().firstFieldOrNull {
                        name = "timeTV"
                        superclass()
                    }?.self?.apply { isAccessible = true }
                    if (found == null) {
                        noTimeTvFieldClasses.add(clazz)
                        null
                    } else {
                        timeTvFieldCache.putIfAbsent(clazz, found) ?: found
                    }
                }
                val tv = runCatching { field?.get(tag) as? TextView }.getOrNull()
                if (tv != null) {
                    if (tv.getTag(READ_RECEIPTS_BINDING_GENERATION_TAG) == null) {
                        tv.setTag(READ_RECEIPTS_BINDING_GENERATION_TAG, 0L)
                    }
                    return tv
                }
            }
        }

        var timeTv: TextView? = null
        root.findViewWhich { child ->
            if (child is TextView && child.getTag(READ_RECEIPTS_BINDING_GENERATION_TAG) != null) {
                timeTv = child
                return@findViewWhich true
            }
            false
        }
        return timeTv
    }

    override fun onClick(context: ComponentActivity) {
        ensureConfigInitialized()
        showComposeDialog(context) {
            val localizedContext = LocalWeKitLocalizedContext.current
            var displayFormatInput by remember { mutableStateOf(TextFieldValue(cachedDisplayFormat)) }
            var timeFormatInput by remember { mutableStateOf(cachedTimeFormat) }
            var textSizeInputRaw by remember { mutableStateOf(cachedTextSizeSp.toString()) }
            var isAlwaysCenteredInput by remember { mutableStateOf(cachedAlwaysCentered) }
            var isAlwaysVisibleInput by remember { mutableStateOf(cachedAlwaysVisible) }
            var isShowBackgroundInput by remember { mutableStateOf(cachedShowBackground) }
            var textColorLightInput by remember { mutableStateOf(textColorLight) }
            var textColorDarkInput by remember { mutableStateOf(textColorDark) }
            var isFocused by remember { mutableStateOf(false) }

            AlertDialogContent(
                title = { Text(stringResource(R.string.chat_message_time_title)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SegmentedColumn(contentPadding = PaddingValues(0.dp)) {
                            item {
                                BaseSupportingWidget(
                                    title = stringResource(R.string.chat_message_time_display_template),
                                ) {
                                    Column {
                                        OutlinedTextField(
                                            value = displayFormatInput,
                                            onValueChange = { displayFormatInput = it },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp)
                                                .onFocusChanged { isFocused = it.isFocused }
                                        )

                                        Text(
                                            stringResource(R.string.chat_message_time_insert_placeholder),
                                            modifier = Modifier
                                                .padding(start = 16.dp, top = 8.dp)
                                        )

                                        val placeholders = listOf(
                                            $$"$time",
                                            $$"$relativeTime",
                                            $$"$type",
                                            $$"$msgId",
                                            $$"$msgSvrId",
                                            $$"$mentionedUsers",
                                            READ_RECEIPTS_PLACEHOLDER,
                                        )
                                        PlaceholderChips(
                                            placeholders = placeholders,
                                            value = displayFormatInput,
                                            isFieldFocused = isFocused,
                                            onValueChange = { displayFormatInput = it },
                                            modifier = Modifier
                                                .padding(horizontal = 16.dp),
                                        )
                                    }
                                }
                            }
                            item {
                                BaseSupportingWidget(
                                    title = stringResource(R.string.chat_message_time_format),
                                ) {
                                    OutlinedTextField(
                                        value = timeFormatInput,
                                        onValueChange = { timeFormatInput = it },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    )
                                }
                            }
                            item {
                                BaseSupportingWidget(
                                    title = stringResource(R.string.chat_message_time_font_size),
                                ) {
                                    OutlinedTextField(
                                        value = textSizeInputRaw,
                                        onValueChange = { textSizeInputRaw = it.filter { c -> c.isDigit() } },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    )
                                }
                            }
                            item {
                                ColorPickerWidget(
                                    title = stringResource(R.string.chat_message_time_color_light),
                                    value = textColorLightInput,
                                    onValueChange = { textColorLightInput = it },
                                )
                            }
                            item {
                                ColorPickerWidget(
                                    title = stringResource(R.string.chat_message_time_color_dark),
                                    value = textColorDarkInput,
                                    onValueChange = { textColorDarkInput = it },
                                )
                            }
                            item {
                                SwitchWidget(
                                    iconPlaceholder = false,
                                    title = stringResource(R.string.chat_message_time_center),
                                    description = stringResource(R.string.chat_message_time_center_summary),
                                    checked = isAlwaysCenteredInput,
                                    onCheckedChange = { isAlwaysCenteredInput = it },
                                )
                            }
                            item {
                                SwitchWidget(
                                    iconPlaceholder = false,
                                    title = stringResource(R.string.chat_message_time_always_show),
                                    description = stringResource(R.string.chat_message_time_always_show_summary),
                                    checked = isAlwaysVisibleInput,
                                    onCheckedChange = { isAlwaysVisibleInput = it },
                                )
                            }
                            item {
                                SwitchWidget(
                                    iconPlaceholder = false,
                                    title = stringResource(R.string.chat_message_time_show_background),
                                    description = stringResource(R.string.chat_message_time_show_background_summary),
                                    checked = isShowBackgroundInput,
                                    onCheckedChange = { isShowBackgroundInput = it },
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val textSizeInput = textSizeInputRaw.toIntOrNull()
                        if (textSizeInput == null || textSizeInput <= 0) {
                            showToast(localizedContext.getString(R.string.chat_message_time_invalid_number))
                            return@Button
                        }

                        displayFormat = displayFormatInput.text
                        timeFormat = timeFormatInput
                        textSize = textSizeInput
                        isAlwaysCentered = isAlwaysCenteredInput
                        isAlwaysVisible = isAlwaysVisibleInput
                        isShowBackground = isShowBackgroundInput
                        textColorLight = textColorLightInput
                        textColorDark = textColorDarkInput
                        refreshConfigCache()
                        onDismiss()
                    }) { Text(stringResource(R.string.dialog_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
                }
            )
        }
    }
}
