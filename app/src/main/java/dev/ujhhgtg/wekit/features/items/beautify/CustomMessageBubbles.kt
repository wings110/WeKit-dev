package dev.ujhhgtg.wekit.features.items.beautify

import androidx.annotation.StringRes
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.i18n.LocalWeKitLocalizedContext
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.NinePatchDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.get
import androidx.core.graphics.toColorInt
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Delete
import com.composables.icons.materialsymbols.outlined.Upload_file
import com.tencent.mm.ui.base.AnimImageView
import com.tencent.mm.ui.widget.MMNeat7extView
import dev.ujhhgtg.wekit.activity.TransparentActivity
import dev.ujhhgtg.wekit.features.api.core.models.MessageType
import dev.ujhhgtg.wekit.features.api.ui.WeChatMessageViewApi
import dev.ujhhgtg.wekit.features.core.ClickableFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.preferences.WePrefs.Companion.prefOption
import dev.ujhhgtg.wekit.ui.content.AlertDialogContent
import dev.ujhhgtg.wekit.ui.content.Button
import dev.ujhhgtg.wekit.ui.content.DefaultColumn
import dev.ujhhgtg.wekit.ui.content.IconButton
import dev.ujhhgtg.wekit.ui.content.TextButton
import dev.ujhhgtg.wekit.ui.content.WeColorField
import dev.ujhhgtg.wekit.ui.utils.findViewWhich
import dev.ujhhgtg.wekit.ui.utils.findViewsWhich
import dev.ujhhgtg.wekit.ui.utils.showComposeDialog
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.android.isDarkMode
import dev.ujhhgtg.wekit.utils.android.showToast
import dev.ujhhgtg.wekit.utils.fs.KnownPaths
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime

object CustomMessageBubbles : ClickableFeature(), WeChatMessageViewApi.ICreateViewListener {

    override val technicalId = "自定义消息气泡"
    override val nameRes = R.string.feature_custom_message_bubbles_name
    override val categoryIds = listOf(FeatureCategoryIds.BEAUTIFY, FeatureCategoryIds.CHAT)
    override val descriptionRes = R.string.feature_custom_message_bubbles_description

    private const val TAG = "CustomMessageBubbles"

    private var colorParseErrorToasted = false

    private const val LEFT_BUBBLE_FILE = "left_bubble.9.png"
    private const val RIGHT_BUBBLE_FILE = "right_bubble.9.png"

    private const val TAG_NEAT_TEXT_VIEW = 0x7E000020
    private const val TAG_BUBBLE_VIEW = 0x7E000021
    private const val TAG_BUBBLE_TEXT_VIEW = 0x7E000022
    private const val TAG_BUBBLE_ICON_VIEW = 0x7E000023
    private const val TAG_VOICE_BUBBLES = 0x7E000024
    private const val TAG_VOICE_TEXTS = 0x7E000025

    private enum class BubbleSide(@StringRes val titleRes: Int, val fileName: String) {
        OTHER(R.string.beautify_bubble_other_message, LEFT_BUBBLE_FILE),
        SELF(R.string.beautify_bubble_own_message, RIGHT_BUBBLE_FILE),
    }

    private data class BubbleForm(
        val foregroundLight: String,
        val foregroundDark: String,
        val backgroundLight: String,
        val backgroundDark: String,
        val imageExists: Boolean,
    ) {
        val hasValidColors: Boolean
            get() = listOf(foregroundLight, foregroundDark, backgroundLight, backgroundDark)
                .all { it.isBlank() || runCatching { it.toColorInt() }.isSuccess }
    }

    override fun onEnable() {
        colorParseErrorToasted = false
        WeChatMessageViewApi.addListener(this)
    }

    override fun onDisable() {
        WeChatMessageViewApi.removeListener(this)
    }

    private var thatLight by prefOption("custom_bubbles_color_that_light", "black")
    private var thatDark by prefOption("custom_bubbles_color_that_dark", "white")
    private var thisLight by prefOption("custom_bubbles_color_this_light", "black")
    private var thisDark by prefOption("custom_bubbles_color_this_dark", "black")

    private var bgThatLight by prefOption("custom_bubbles_bg_that_light", "#00000000")
    private var bgThatDark by prefOption("custom_bubbles_bg_that_dark", "#00000000")
    private var bgThisLight by prefOption("custom_bubbles_bg_this_light", "#00000000")
    private var bgThisDark by prefOption("custom_bubbles_bg_this_dark", "#00000000")

    private const val MIN_BUBBLE_SIZE_PX = 3
    private const val MAX_BUBBLE_SIZE_PX = 1024
    private const val ABSENT_STAMP = "absent"

    private class CachedBubble(val stamp: String, val state: Drawable.ConstantState?)

    private val bubbleCache = ConcurrentHashMap<String, CachedBubble>()

    private data class Range(val start: Int, val end: Int)

    private fun getRanges(bitmap: Bitmap, z: Boolean, z2: Boolean): ArrayList<Range> {
        val width = if (z) bitmap.width else bitmap.height
        val i = width - 1
        var i2 = -1
        return ArrayList<Range>().apply {
            for (i3 in 1 until i) {
                val pixel = if (z && z2) {
                    bitmap[i3, bitmap.height - 1]
                } else if (z) {
                    bitmap[i3, 0]
                } else {
                    if (z2) bitmap[bitmap.width - 1, i3] else bitmap[0, i3]
                }
                val iAlpha = Color.alpha(pixel)
                val iRed = Color.red(pixel)
                val iGreen = Color.green(pixel)
                val iBlue = Color.blue(pixel)
                if (iAlpha == 255 && iRed == 0 && iGreen == 0 && iBlue == 0) {
                    if (i2 == -1) {
                        i2 = i3 - 1
                    }
                } else if (i2 != -1) {
                    add(Range(i2, i3 - 1))
                    i2 = -1
                }
            }
            if (i2 != -1) {
                add(Range(i2, width - 2))
            }
        }
    }

    private fun hasBubbleTag(view: View): Boolean =
        view.javaClass == TextView::class.java
                && view.tag?.javaClass?.name?.startsWith("com.tencent.mm.ui.chatting.viewitems") == true

    override fun onCreateView(param: HookParam, view: View) {
        val msgInfo = WeChatMessageViewApi.getMsgInfoFromParam(param)

        @Suppress("DEPRECATION")
        when (msgInfo.type) {
            MessageType.TEXT, MessageType.LINK, MessageType.GROUP_NOTE, MessageType.QUOTE -> {
                var neatTextView = view.getTag(TAG_NEAT_TEXT_VIEW) as? MMNeat7extView
                if (neatTextView == null) {
                    neatTextView = view.findViewWhich { it is MMNeat7extView } as? MMNeat7extView
                    if (neatTextView != null) view.setTag(TAG_NEAT_TEXT_VIEW, neatTextView)
                }
                if (neatTextView != null) {
                    applyForegroundColor(neatTextView, msgInfo.isSelfSender)
                    applyBubble(neatTextView, msgInfo.isSelfSender)
                }
            }

            MessageType.VOIP -> {
                var bubbleView = view.getTag(TAG_BUBBLE_VIEW) as? LinearLayout
                if (bubbleView == null) {
                    bubbleView = view.findViewWhich {
                        it.javaClass == LinearLayout::class.java
                                && it.tag?.javaClass?.name?.startsWith("com.tencent.mm.ui.chatting.viewitems") == true
                    } as? LinearLayout
                    if (bubbleView != null) view.setTag(TAG_BUBBLE_VIEW, bubbleView)
                }

                if (bubbleView != null) {
                    var bubbleTextView = bubbleView.getTag(TAG_BUBBLE_TEXT_VIEW) as? TextView
                    if (bubbleTextView == null) {
                        bubbleTextView = bubbleView.findViewWhich { it is TextView } as? TextView
                        if (bubbleTextView != null) bubbleView.setTag(TAG_BUBBLE_TEXT_VIEW, bubbleTextView)
                    }

                    var bubbleIconView = bubbleView.getTag(TAG_BUBBLE_ICON_VIEW) as? LinearLayout
                    if (bubbleIconView == null) {
                        bubbleIconView = bubbleView.findViewWhich { it !== bubbleView && it is LinearLayout } as? LinearLayout
                        if (bubbleIconView != null) bubbleView.setTag(TAG_BUBBLE_ICON_VIEW, bubbleIconView)
                    }

                    if (bubbleTextView != null) applyForegroundColor(bubbleTextView, msgInfo.isSelfSender)
                    if (bubbleIconView != null) applyForegroundColorByBackgroundColorFilter(bubbleIconView, msgInfo.isSelfSender)
                    applyBubble(bubbleView, msgInfo.isSelfSender)
                }
            }

            MessageType.VOICE -> {
                @Suppress("UNCHECKED_CAST")
                var voiceBubbles = view.getTag(TAG_VOICE_BUBBLES) as? List<View>
                if (voiceBubbles == null) {
                    // 修正 1：加上 .toList() 將 Sequence 轉換為 List
                    voiceBubbles = view.findViewsWhich { hasBubbleTag(it) || it is AnimImageView }.toList()
                    view.setTag(TAG_VOICE_BUBBLES, voiceBubbles)
                }
                voiceBubbles.forEach { applyBubble(it, msgInfo.isSelfSender) }

                @Suppress("UNCHECKED_CAST")
                var voiceTexts = view.getTag(TAG_VOICE_TEXTS) as? List<TextView>
                if (voiceTexts == null) {
                    val container = view.findViewWhich { v ->
                        v is ViewGroup
                                && (0 until v.childCount).any { hasBubbleTag(v.getChildAt(it)) }
                                && (0 until v.childCount).any { v.getChildAt(it) is AnimImageView }
                    } as? ViewGroup
                    
                    // 修正 2：加上 .toList() 避免與 emptyList() 型別推斷衝突
                    voiceTexts = container?.findViewsWhich { it is TextView }?.map { it as TextView }?.toList() ?: emptyList()
                    view.setTag(TAG_VOICE_TEXTS, voiceTexts)
                }
                voiceTexts.forEach { applyForegroundColor(it, msgInfo.isSelfSender) }
            }
            else -> {}
        }
    }

    private fun applyBubble(bubbleView: View, isSelfSender: Boolean) {
        val context = bubbleView.context

        val rawColor = if (isSelfSender) {
            if (context.isDarkMode) bgThisDark else bgThisLight
        } else {
            if (context.isDarkMode) bgThatDark else bgThatLight
        }
        val color = parseColor(context, rawColor, label = context.localizedBeautifyString(R.string.beautify_bubble_background_color), fallback = 0)

        val fileName = if (isSelfSender) RIGHT_BUBBLE_FILE else LEFT_BUBBLE_FILE
        val resources = bubbleView.resources
        val constantState = bubbleConstantState(fileName, resources)

        if (constantState == null) {
            if (color != 0) {
                bubbleView.background?.mutate()?.setTint(color)
            }
            return
        }

        val paddingLeft = bubbleView.paddingLeft
        val paddingTop = bubbleView.paddingTop
        val paddingRight = bubbleView.paddingRight
        val paddingBottom = bubbleView.paddingBottom

        val normalDrawable = constantState.newDrawable(resources).mutate().apply {
            if (color != 0) setTint(color)
        }
        val pressedDrawable = constantState.newDrawable(resources).mutate().apply {
            val fArr = FloatArray(3).apply {
                Color.colorToHSV(if (color != 0) color else -1, this)
                this[2] *= 0.8f
            }
            setTint(Color.HSVToColor(fArr))
        }

        val stateListDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressedDrawable)
            addState(intArrayOf(android.R.attr.state_focused), pressedDrawable)
            addState(intArrayOf(), normalDrawable)
        }

        bubbleView.apply {
            background = stateListDrawable
            setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom)
        }
    }

    private fun bubbleConstantState(fileName: String, resources: Resources): Drawable.ConstantState? {
        val file = KnownPaths.moduleAssets / fileName
        val stamp = runCatching {
            if (file.exists()) "${file.getLastModifiedTime().toMillis()}:${file.fileSize()}" else ABSENT_STAMP
        }.getOrDefault(ABSENT_STAMP)

        bubbleCache[fileName]?.let { if (it.stamp == stamp) return it.state }

        val state = if (stamp == ABSENT_STAMP) null else buildBubbleState(file, resources)
        bubbleCache[fileName] = CachedBubble(stamp, state)
        return state
    }

    private fun buildBubbleState(file: Path, resources: Resources): Drawable.ConstantState? = runCatching {
        val bitmap = BitmapFactory.decodeFile(file.absolutePathString())
            ?: error("failed to decode bubble image")

        try {
            require(bitmap.width >= MIN_BUBBLE_SIZE_PX && bitmap.height >= MIN_BUBBLE_SIZE_PX) {
                "bubble image too small: ${bitmap.width}x${bitmap.height}"
            }

            val bitmapCreateBitmap = Bitmap.createBitmap(bitmap, 1, 1, bitmap.width - 2, bitmap.height - 2)
            val arrayList1 = getRanges(bitmap, z = true, z2 = false)
            val arrayList2 = getRanges(bitmap, z = false, z2 = false)
            val range1 = getRanges(bitmap, z = true, z2 = true).firstOrNull()
            val range2 = getRanges(bitmap, z = false, z2 = true).firstOrNull()
            val rect = Rect(
                range1?.start ?: 0,
                range2?.start ?: 0,
                if (range1 != null) bitmap.width - 2 - range1.end else 0,
                if (range2 != null) bitmap.height - 2 - range2.end else 0
            )

            val byteBuffer = ByteBuffer.allocate((arrayList2.size + arrayList1.size) * 8 + 68).apply {
                order(ByteOrder.nativeOrder())
                put(1.toByte())
                put((arrayList1.size * 2).toByte())
                put((arrayList2.size * 2).toByte())
                put(9.toByte())
                putInt(0)
                putInt(0)
                putInt(rect.left)
                putInt(rect.right)
                putInt(rect.top)
                putInt(rect.bottom)
                putInt(0)
                for (r in arrayList1) {
                    putInt(r.start)
                    putInt(r.end)
                }
                for (r in arrayList2) {
                    putInt(r.start)
                    putInt(r.end)
                }
                repeat(9) {
                    putInt(1)
                }
            }

            NinePatchDrawable(resources, bitmapCreateBitmap, byteBuffer.array(), rect, null).constantState
        } finally {
            bitmap.recycle()
        }
    }.onFailure {
        WeLogger.w(TAG, "failed to build bubble drawable from ${file.fileName}", it)
    }.getOrNull()

    private fun parseColor(context: Context, rawColor: String, label: String, fallback: Int): Int {
        if (rawColor.isBlank()) return fallback

        return runCatching { rawColor.toColorInt() }.getOrElse {
            if (!colorParseErrorToasted) {
                colorParseErrorToasted = true
                showToast(context, context.localizedBeautifyString(R.string.beautify_bubble_color_parse_failed, label))
            }
            fallback
        }
    }

    private fun getForegroundColor(context: Context, isSelfSender: Boolean): Int {
        val rawColor = if (isSelfSender) {
            if (context.isDarkMode) thisDark else thisLight
        } else {
            if (context.isDarkMode) thatDark else thatLight
        }
        return parseColor(context, rawColor, label = context.localizedBeautifyString(R.string.beautify_bubble_foreground_color), fallback = -1)
    }

    private fun applyForegroundColor(view: MMNeat7extView, isSelfSender: Boolean) {
        val color = getForegroundColor(view.context, isSelfSender)
        if (color == -1) return
        view.setTextColor(color)
    }

    private fun applyForegroundColor(view: TextView, isSelfSender: Boolean) {
        val color = getForegroundColor(view.context, isSelfSender)
        if (color == -1) return
        view.setTextColor(color)
    }

    private fun applyForegroundColorByBackgroundColorFilter(view: View, isSelfSender: Boolean) {
        val color = getForegroundColor(view.context, isSelfSender)
        if (color == -1) return

        view.background?.mutate()?.colorFilter = PorterDuffColorFilter(
            color,
            PorterDuff.Mode.SRC_IN
        )
    }

    private fun importBubbleImage(context: Context, fileName: String, label: String, onDone: () -> Unit) {
        TransparentActivity.launch(context) {
            val launcher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                finish()
                if (uri == null) return@registerForActivityResult

                val bytes = runCatching {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("failed to open input stream")
                }.onFailure {
                    WeLogger.e(TAG, "failed to read $label bubble image", it)
                }.getOrNull()

                if (bytes == null) {
                    showToast(context, context.localizedBeautifyString(R.string.beautify_bubble_import_failed, label))
                    return@registerForActivityResult
                }

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val width = bounds.outWidth
                val height = bounds.outHeight

                if (width < MIN_BUBBLE_SIZE_PX || height < MIN_BUBBLE_SIZE_PX) {
                    showToast(context, context.localizedBeautifyString(R.string.beautify_bubble_image_too_small, label, MIN_BUBBLE_SIZE_PX))
                    return@registerForActivityResult
                }
                if (width > MAX_BUBBLE_SIZE_PX || height > MAX_BUBBLE_SIZE_PX) {
                    showToast(
                        context,
                        context.localizedBeautifyString(
                            R.string.beautify_bubble_image_too_large,
                            label,
                            width,
                            height,
                            MAX_BUBBLE_SIZE_PX,
                        )
                    )
                    return@registerForActivityResult
                }

                val ok = runCatching {
                    (KnownPaths.moduleAssets / fileName).toFile().outputStream().use { output ->
                        output.write(bytes)
                    }
                }.onFailure {
                    WeLogger.e(TAG, "failed to import $label bubble image", it)
                }.isSuccess

                bubbleCache.remove(fileName)
                showToast(
                    context,
                    context.localizedBeautifyString(
                        if (ok) R.string.beautify_bubble_import_succeeded else R.string.beautify_bubble_import_failed,
                        label,
                    ),
                )
                if (ok) onDone()
            }
            launcher.launch("image/*")
        }
    }

    private fun deleteBubbleImage(context: Context, side: BubbleSide): Boolean {
        val file = KnownPaths.moduleAssets / side.fileName
        val ok = runCatching {
            !file.exists() || file.deleteIfExists()
        }.onFailure {
            WeLogger.e(TAG, "failed to delete ${side.name} bubble image", it)
        }.getOrDefault(false)

        bubbleCache.remove(side.fileName)
        val sideTitle = context.localizedBeautifyString(side.titleRes)
        showToast(
            context,
            context.localizedBeautifyString(
                if (ok) R.string.beautify_bubble_deleted else R.string.beautify_bubble_delete_failed,
                sideTitle,
            ),
        )
        return ok
    }

    @Composable
    private fun BubbleEditor(
        form: BubbleForm,
        onFormChange: (BubbleForm) -> Unit,
        onImport: () -> Unit,
        onDelete: () -> Unit,
    ) {
        Text(
            text = stringResource(R.string.beautify_bubble_text_color),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WeColorField(
                label = stringResource(R.string.light_mode),
                value = form.foregroundLight,
                onValueChange = { onFormChange(form.copy(foregroundLight = it)) },
                modifier = Modifier.weight(1f),
            )
            WeColorField(
                label = stringResource(R.string.dark_mode),
                value = form.foregroundDark,
                onValueChange = { onFormChange(form.copy(foregroundDark = it)) },
                modifier = Modifier.weight(1f),
            )
        }

        Text(
            text = stringResource(R.string.beautify_bubble_background_color),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WeColorField(
                label = stringResource(R.string.light_mode),
                value = form.backgroundLight,
                onValueChange = { onFormChange(form.copy(backgroundLight = it)) },
                modifier = Modifier.weight(1f),
            )
            WeColorField(
                label = stringResource(R.string.dark_mode),
                value = form.backgroundDark,
                onValueChange = { onFormChange(form.copy(backgroundDark = it)) },
                modifier = Modifier.weight(1f),
            )
        }

        Text(
            text = stringResource(R.string.beautify_bubble_image),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(if (form.imageExists) R.string.imported else R.string.not_imported),
                color = if (form.imageExists) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onImport) {
                Icon(
                    imageVector = MaterialSymbols.Outlined.Upload_file,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (form.imageExists) R.string.action_replace else R.string.action_import))
            }
            IconButton(
                onClick = onDelete,
                enabled = form.imageExists,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Outlined.Delete,
                    contentDescription = stringResource(R.string.beautify_bubble_delete_imported_description),
                    tint = if (form.imageExists) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                )
            }
        }
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            val localizedContext = LocalWeKitLocalizedContext.current
            var selectedSide by remember { mutableStateOf(BubbleSide.OTHER) }
            var pendingDeletion by remember { mutableStateOf<BubbleSide?>(null) }
            var otherForm by remember {
                mutableStateOf(
                    BubbleForm(
                        foregroundLight = thatLight,
                        foregroundDark = thatDark,
                        backgroundLight = bgThatLight,
                        backgroundDark = bgThatDark,
                        imageExists = (KnownPaths.moduleAssets / LEFT_BUBBLE_FILE).exists(),
                    )
                )
            }
            var selfForm by remember {
                mutableStateOf(
                    BubbleForm(
                        foregroundLight = thisLight,
                        foregroundDark = thisDark,
                        backgroundLight = bgThisLight,
                        backgroundDark = bgThisDark,
                        imageExists = (KnownPaths.moduleAssets / RIGHT_BUBBLE_FILE).exists(),
                    )
                )
            }

            fun updateForm(side: BubbleSide, transform: (BubbleForm) -> BubbleForm) {
                when (side) {
                    BubbleSide.OTHER -> otherForm = transform(otherForm)
                    BubbleSide.SELF -> selfForm = transform(selfForm)
                }
            }

            val deleteSide = pendingDeletion
            if (deleteSide != null) {
                AlertDialogContent(
                    title = { Text(stringResource(R.string.beautify_bubble_delete_title)) },
                    text = {
                        Text(
                            stringResource(
                                R.string.beautify_bubble_delete_confirm,
                                stringResource(deleteSide.titleRes),
                            )
                        )
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingDeletion = null }) { Text(stringResource(R.string.dialog_cancel)) }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                if (deleteBubbleImage(context, deleteSide)) {
                                    updateForm(deleteSide) { it.copy(imageExists = false) }
                                    pendingDeletion = null
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        ) {
                            Text(stringResource(R.string.action_delete))
                        }
                    },
                )
            } else {
                val selectedForm = when (selectedSide) {
                    BubbleSide.OTHER -> otherForm
                    BubbleSide.SELF -> selfForm
                }

                AlertDialogContent(
                    title = { Text(stringResource(R.string.beautify_bubble_title)) },
                    text = {
                        DefaultColumn(Modifier.verticalScroll(rememberScrollState())) {
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                BubbleSide.entries.forEachIndexed { index, side ->
                                    SegmentedButton(
                                        selected = selectedSide == side,
                                        onClick = { selectedSide = side },
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index,
                                            BubbleSide.entries.size,
                                        ),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text(stringResource(side.titleRes))
                                    }
                                }
                            }

                            BubbleEditor(
                                form = selectedForm,
                                onFormChange = { next -> updateForm(selectedSide) { next } },
                                onImport = {
                                    val side = selectedSide
                                    importBubbleImage(context, side.fileName, localizedContext.getString(side.titleRes)) {
                                        updateForm(side) { it.copy(imageExists = true) }
                                    }
                                },
                                onDelete = { pendingDeletion = selectedSide },
                            )
                        }
                    },
                    dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
                    confirmButton = {
                        Button(
                            enabled = otherForm.hasValidColors && selfForm.hasValidColors,
                            onClick = {
                                thatLight = otherForm.foregroundLight
                                thatDark = otherForm.foregroundDark
                                thisLight = selfForm.foregroundLight
                                thisDark = selfForm.foregroundDark

                                bgThatLight = otherForm.backgroundLight
                                bgThatDark = otherForm.backgroundDark
                                bgThisLight = selfForm.backgroundLight
                                bgThisDark = selfForm.backgroundDark
                                onDismiss()
                            },
                        ) {
                            Text(stringResource(R.string.dialog_confirm))
                        }
                    },
                )
            }
        }
    }
}
