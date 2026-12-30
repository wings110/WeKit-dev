package dev.ujhhgtg.wekit.features.items.chat

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import kotlin.math.roundToInt

const val READ_RECEIPTS_MESSAGE_ID_TAG = 0x7E000010
const val READ_RECEIPTS_BINDING_GENERATION_TAG = 0x7E000011
const val READ_RECEIPTS_COUNT_TAG = 0x7E000012
const val READ_RECEIPTS_NATIVE_TEXT_TAG = 0x7E000013
private const val MSG_TIME_LAYOUT_STATE_TAG = 0x7E000014
private const val MSG_TIME_ORIGINAL_BG_TAG = 0x7E000015
private const val MSG_TIME_BG_STYLE_TAG = 0x7E000016

private const val LAYOUT_MODE_CENTER = 1
private const val LAYOUT_MODE_END = 2
private const val LAYOUT_MODE_START = 3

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
    private var isBoldText by prefOption("msg_time_bold_text", false)
    private var isShowBackground by prefOption("msg_time_show_background", false)
    private var bgColorLight by prefOption("msg_time_bg_color_light", "#FFFFFF")
    private var bgColorDark by prefOption("msg_time_bg_color_dark", "#1A1A1A")
    private var bgAlphaPercent by prefOption("msg_time_bg_alpha_percent", 90)
    private var bgStrokeAlphaPercent by prefOption("msg_time_bg_stroke_alpha_percent", 5)
    private var bgShadowAlphaPercent by prefOption("msg_time_bg_shadow_alpha_percent", 4)
    private var textColorLight by prefOption("msg_time_color_light", "gray")
    private var textColorDark by prefOption("msg_time_color_dark", "gray")

    // 内存配置镜像：避免列表滑动时每条消息重复读取 MMKV
    @Volatile private var cachedTimeFormat: String = "yyyy/MM/dd HH:mm:ss"
    @Volatile private var cachedTextSizeSp: Int = 11
    @Volatile private var cachedDisplayFormat: String = $$"$time | $type"
    @Volatile private var cachedAlwaysCentered: Boolean = false
    @Volatile private var cachedAlwaysVisible: Boolean = false
    @Volatile private var cachedBoldText: Boolean = false
    @Volatile private var cachedShowBackground: Boolean = false
    @Volatile private var cachedBgColorLightInt: Int = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
    @Volatile private var cachedBgColorDarkInt: Int = Color.argb(0xE6, 0x1A, 0x1A, 0x1A)
    @Volatile private var cachedBgAlphaPercent: Int = 90
    @Volatile private var cachedBgStrokeAlphaPercent: Int = 5
    @Volatile private var cachedBgShadowAlphaPercent: Int = 4
    @Volatile private var cachedBgStrokeAlphaInt: Int = 13
    @Volatile private var cachedBgShadowAlphaInt: Int = 10
    @Volatile private var cachedColorLightInt: Int = Color.GRAY
    @Volatile private var cachedColorDarkInt: Int = Color.GRAY
    @Volatile private var compiledTokens: List<FormatToken> = emptyList()
    @Volatile private var configInitialized: Boolean = false

    // 主线程渲染复用的 StringBuilder，消除高频滑动下的临时对象分配
    private val reusableSb = object : ThreadLocal<StringBuilder>() {
        override fun initialValue(): StringBuilder = StringBuilder(48)
    }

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
    @Volatile private var cachedBgShadowOffsetPx = 1
    @Volatile private var cachedTimeOffsetYPx = 0f
    @Volatile private var cachedTextSizePx = 0f

    // 按天缓存本地时区的零点时间戳，消除 $relativeTime 每条消息的 java.time 对象分配
    @Volatile private var cachedDayZoneId: ZoneId? = null
    @Volatile private var cachedTodayStartMillis = 0L
    @Volatile private var cachedYesterdayStartMillis = 0L
    @Volatile private var cachedTomorrowStartMillis = 0L
    @Volatile private var cachedTodayEpochDay = 0L

    private class TimeBgDrawable(
        fillColor: Int,
        cornerRadius: Float,
        strokeWidth: Int,
        strokeColor: Int,
        shadowColor: Int,
        shadowOffsetPx: Int,
    ) : LayerDrawable(
        arrayOf(
            // 底层：底部轻投影
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                this.cornerRadius = cornerRadius
                setColor(shadowColor)
            },
            // 上层：自定义背景色 + 极细描边
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                this.cornerRadius = cornerRadius
                setColor(fillColor)
                if (strokeWidth > 0 && Color.alpha(strokeColor) > 0) {
                    setStroke(strokeWidth, strokeColor)
                }
            }
        )
    ) {
        init {
            val inset = if (Color.alpha(shadowColor) > 0) shadowOffsetPx else 0
            setLayerInset(0, 0, inset, 0, 0)
            setLayerInset(1, 0, 0, 0, inset)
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
        cachedBoldText = isBoldText
        cachedShowBackground = isShowBackground
        val clampedAlpha = bgAlphaPercent.coerceIn(0, 100)
        cachedBgAlphaPercent = clampedAlpha
        val alphaInt = (clampedAlpha * 255 / 100).coerceIn(0, 255)
        cachedBgColorLightInt = applyAlpha(parseColorSafe(bgColorLight, Color.WHITE), alphaInt)
        cachedBgColorDarkInt = applyAlpha(parseColorSafe(bgColorDark, Color.rgb(0x1A, 0x1A, 0x1A)), alphaInt)
        val clampedStroke = bgStrokeAlphaPercent.coerceIn(0, 100)
        cachedBgStrokeAlphaPercent = clampedStroke
        cachedBgStrokeAlphaInt = (clampedStroke * 255 / 100).coerceIn(0, 255)
        val clampedShadow = bgShadowAlphaPercent.coerceIn(0, 100)
        cachedBgShadowAlphaPercent = clampedShadow
        cachedBgShadowAlphaInt = (clampedShadow * 255 / 100).coerceIn(0, 255)
        cachedColorLightInt = parseColorSafe(textColorLight, Color.GRAY)
        cachedColorDarkInt = parseColorSafe(textColorDark, Color.GRAY)
        configInitialized = true
    }

    private fun applyAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun ensureConfigInitialized() {
        if (!configInitialized) {
            refreshConfigCache()
        }
    }

    private fun parseColorSafe(raw: String, fallback: Int): Int =
        runCatching { raw.toColorInt() }.getOrElse { fallback }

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
            cachedHorizontalBgPaddingPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6f, metrics).toInt()
            cachedBgCornerRadiusPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, metrics)
            cachedBgShadowOffsetPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 0.5f, metrics).toInt().coerceAtLeast(1)
            cachedTimeOffsetYPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, metrics)
            cachedDensity = d
        }
        val sd = metrics.scaledDensity
        if (sd != cachedScaledDensity || textSizeSp != cachedTextSizeSpForPx) {
            cachedTextSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp.toFloat(), metrics)
            cachedScaledDensity = sd
            cachedTextSizeSpForPx = textSizeSp
        }
    }

    private fun createBgDrawable(darkMode: Boolean): TimeBgDrawable {
        val fillColor = if (darkMode) cachedBgColorDarkInt else cachedBgColorLightInt
        val strokeAlpha = cachedBgStrokeAlphaInt
        val shadowAlpha = cachedBgShadowAlphaInt
        val strokeColor = if (strokeAlpha <= 0) {
            Color.TRANSPARENT
        } else if (darkMode) {
            Color.argb(strokeAlpha, 0xFF, 0xFF, 0xFF)
        } else {
            Color.argb(strokeAlpha, 0x00, 0x00, 0x00)
        }
        val shadowColor = if (shadowAlpha <= 0) {
            Color.TRANSPARENT
        } else {
            Color.argb(shadowAlpha, 0x00, 0x00, 0x00)
        }
        return TimeBgDrawable(
            fillColor = fillColor,
            cornerRadius = cachedBgCornerRadiusPx,
            strokeWidth = if (strokeAlpha > 0) 1 else 0,
            strokeColor = strokeColor,
            shadowColor = shadowColor,
            shadowOffsetPx = cachedBgShadowOffsetPx,
        )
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

        val sb = reusableSb.get()!!.apply { setLength(0) }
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

    private fun applyTimeBackground(time: TextView, darkMode: Boolean, showBg: Boolean, textChanged: Boolean) {
        val currentBg = time.background
        val fillColor = if (darkMode) cachedBgColorDarkInt else cachedBgColorLightInt
        // 将填充色、描边透明度、阴影透明度打包为单一 Long，任一参数变动即重绘背景
        val desiredStyleKey = (fillColor.toLong() and 0xFFFFFFFFL) or
            ((cachedBgStrokeAlphaInt.toLong() and 0xFFL) shl 32) or
            ((cachedBgShadowAlphaInt.toLong() and 0xFFL) shl 40)
        val currentStyleKey = time.getTag(MSG_TIME_BG_STYLE_TAG) as? Long

        if (showBg) {
            val hp = cachedHorizontalBgPaddingPx
            val vp = cachedBgVerticalPaddingPx
            if (currentStyleKey != desiredStyleKey || currentBg !is TimeBgDrawable) {
                if (time.getTag(MSG_TIME_ORIGINAL_BG_TAG) == null && currentBg !is TimeBgDrawable) {
                    time.setTag(MSG_TIME_ORIGINAL_BG_TAG, currentBg ?: Unit)
                }
                time.background = createBgDrawable(darkMode)
                time.setTag(MSG_TIME_BG_STYLE_TAG, desiredStyleKey)
            }
            if (time.paddingLeft != hp || time.paddingRight != hp || time.paddingTop != vp || time.paddingBottom != vp) {
                time.setPadding(hp, vp, hp, vp)
            } else if (textChanged) {
                time.requestLayout()
            }
        } else {
            val vp = cachedVerticalPaddingPx
            if (currentStyleKey != null || currentBg is TimeBgDrawable) {
                val orig = time.getTag(MSG_TIME_ORIGINAL_BG_TAG)
                time.background = if (orig is Drawable) orig else null
                time.setTag(MSG_TIME_BG_STYLE_TAG, null)
                time.setPadding(0, vp, 0, vp)
            } else if (time.paddingTop != vp || time.paddingBottom != vp) {
                time.setPadding(time.paddingLeft, vp, time.paddingRight, vp)
            }
        }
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
        val textChanged = !TextUtils.equals(time.text, finalText)
        if (textChanged) {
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

        if (time.paint.isFakeBoldText != cachedBoldText) {
            time.paint.isFakeBoldText = cachedBoldText
            time.invalidate()
        }

        val metrics = context.resources.displayMetrics
        val targetSizeSp = cachedTextSizeSp
        ensureDimens(metrics, targetSizeSp)

        if (abs(time.textSize - cachedTextSizePx) > 0.5f) {
            time.setTextSize(TypedValue.COMPLEX_UNIT_PX, cachedTextSizePx)
        }

        if (time.translationY != cachedTimeOffsetYPx) {
            time.translationY = cachedTimeOffsetYPx
        }

        applyTimeBackground(time, darkMode, cachedShowBackground, textChanged)

        val edgeMarginPx = cachedEdgeMarginPx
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
            var isBoldTextInput by remember { mutableStateOf(cachedBoldText) }
            var isShowBackgroundInput by remember { mutableStateOf(cachedShowBackground) }
            var bgColorLightInput by remember { mutableStateOf(bgColorLight) }
            var bgColorDarkInput by remember { mutableStateOf(bgColorDark) }
            var bgAlphaInputRaw by remember { mutableStateOf(cachedBgAlphaPercent.toString()) }
            var bgStrokeAlphaInput by remember { mutableFloatStateOf(cachedBgStrokeAlphaPercent.toFloat()) }
            var bgShadowAlphaInput by remember { mutableFloatStateOf(cachedBgShadowAlphaPercent.toFloat()) }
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
                                    title = stringResource(R.string.chat_message_time_bold),
                                    description = stringResource(R.string.chat_message_time_bold_summary),
                                    checked = isBoldTextInput,
                                    onCheckedChange = { isBoldTextInput = it },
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
                            item {
                                ColorPickerWidget(
                                    title = stringResource(R.string.chat_message_time_bg_color_light),
                                    value = bgColorLightInput,
                                    onValueChange = { bgColorLightInput = it },
                                )
                            }
                            item {
                                ColorPickerWidget(
                                    title = stringResource(R.string.chat_message_time_bg_color_dark),
                                    value = bgColorDarkInput,
                                    onValueChange = { bgColorDarkInput = it },
                                )
                            }
                            item {
                                BaseSupportingWidget(
                                    title = stringResource(R.string.chat_message_time_bg_alpha),
                                ) {
                                    OutlinedTextField(
                                        value = bgAlphaInputRaw,
                                        onValueChange = { bgAlphaInputRaw = it.filter { c -> c.isDigit() } },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    )
                                }
                            }
                            item {
                                BaseSupportingWidget(
                                    title = "${stringResource(R.string.chat_message_time_bg_stroke_alpha)}: ${bgStrokeAlphaInput.roundToInt()}%",
                                ) {
                                    Slider(
                                        value = bgStrokeAlphaInput,
                                        onValueChange = { bgStrokeAlphaInput = it },
                                        valueRange = 0f..100f,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    )
                                }
                            }
                            item {
                                BaseSupportingWidget(
                                    title = "${stringResource(R.string.chat_message_time_bg_shadow_alpha)}: ${bgShadowAlphaInput.roundToInt()}%",
                                ) {
                                    Slider(
                                        value = bgShadowAlphaInput,
                                        onValueChange = { bgShadowAlphaInput = it },
                                        valueRange = 0f..100f,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                    )
                                }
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

                        val alphaInput = bgAlphaInputRaw.toIntOrNull()
                        if (alphaInput == null || alphaInput !in 0..100) {
                            showToast(localizedContext.getString(R.string.chat_message_time_invalid_number))
                            return@Button
                        }

                        displayFormat = displayFormatInput.text
                        timeFormat = timeFormatInput
                        textSize = textSizeInput
                        isAlwaysCentered = isAlwaysCenteredInput
                        isAlwaysVisible = isAlwaysVisibleInput
                        isBoldText = isBoldTextInput
                        isShowBackground = isShowBackgroundInput
                        bgColorLight = bgColorLightInput
                        bgColorDark = bgColorDarkInput
                        bgAlphaPercent = alphaInput
                        bgStrokeAlphaPercent = bgStrokeAlphaInput.roundToInt()
                        bgShadowAlphaPercent = bgShadowAlphaInput.roundToInt()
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
