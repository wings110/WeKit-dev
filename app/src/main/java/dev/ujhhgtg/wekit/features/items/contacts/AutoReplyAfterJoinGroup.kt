package dev.ujhhgtg.wekit.features.items.contacts

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.api.core.WeApi
import dev.ujhhgtg.wekit.features.api.core.WeMessageApi
import dev.ujhhgtg.wekit.features.api.core.models.MessageInfo
import dev.ujhhgtg.wekit.features.core.ClickableFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.preferences.WePrefs
import dev.ujhhgtg.wekit.ui.content.AlertDialogContent
import dev.ujhhgtg.wekit.ui.content.Button
import dev.ujhhgtg.wekit.ui.content.TextButton
import dev.ujhhgtg.wekit.ui.utils.showComposeDialog
import dev.ujhhgtg.wekit.utils.HookCallback
import dev.ujhhgtg.wekit.utils.HookParam
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.hookDirectly
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.LinkedHashMap
import java.util.Locale

object AutoReplyAfterJoinGroup : ClickableFeature() {

    override val technicalId = "加入群聊自动回复"
    override val nameRes = R.string.feature_auto_reply_after_join_group_name
    override val categoryIds = listOf(FeatureCategoryIds.CONTACTS_GROUPS)
    override val descriptionRes = R.string.feature_auto_reply_after_join_group_description

    override val defaultEnabled: Boolean = true

    private const val TAG = "AutoReplyAfterJoinGroup"
    private const val MAX_DEDUP_KEYS = 256

    private const val KEY_REPLY_COUNT = "auto_reply_after_join_group_count"
    private const val KEY_REPLY_ITEM_PREFIX = "auto_reply_after_join_group_item_"
    private const val KEY_SEND_INTERVAL_MS = "auto_reply_after_join_group_interval_ms"

    private const val DEFAULT_REPLY_COUNT = 1
    private const val MAX_REPLY_COUNT = 20
    private const val DEFAULT_INTERVAL_MS = 100L
    private const val MAX_INTERVAL_MS = 60_000L
    private const val MAX_MESSAGE_LENGTH = 4_000

    private val dedupKeys = LinkedHashMap<String, Unit>(MAX_DEDUP_KEYS, 0.75f, true)
    private var scope = newScope()

    override fun onEnable() {
        if (!scope.coroutineContext[Job]!!.isActive) scope = newScope()

        registerUnhook(WeMessageApi.methodMsgInfoStorageInsertMessage.method.hookDirectly(object : HookCallback() {
            override fun afterHookedMethod(param: HookParam) {
                val msgInfoObj = param.args[0] ?: return
                val msgInfo = runCatching { MessageInfo(msgInfoObj) }.getOrNull() ?: return
                val talker = msgInfo.talker
                
                if (!talker.isSupportedChatroomId()) return

                val content = msgInfo.content ?: return
                val type = msgInfo.typeCode
                
                // 排除普通文本聊天消息 (type == 1)，只拦截系统级数据包
                if (type == 1) return

                val selfWxId = WeApi.selfWxId
                
                // 【核心优化】：彻底抛弃明文匹配，只抓底层 XML 源码协议！
                // 只要是系统消息 (<sysmsg)，且包含入群标识，且被操作的对象包含你的微信号
                val isJoinEvent = content.contains("<sysmsg") && (
                    (content.contains("addchatroommember") && content.contains(selfWxId)) ||
                    (content.contains("sysmsgtemplate") && (content.contains(selfWxId) || content.contains("邀请你")))
                )

                if (isJoinEvent) {
                    WeLogger.i(TAG, "XML Protocol join event detected in $talker, initiating immediate reply.")
                    submitReplies(talker, selfWxId)
                }
            }
        }))
    }

    override fun onDisable() {
        scope.cancel()
        dedupKeys.clear()
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            val savedCount = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT).coerceIn(1, MAX_REPLY_COUNT)
            var countDraft by remember { mutableStateOf(savedCount.toString()) }
            var intervalInput by remember { mutableStateOf(WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).toString()) }

            val items = remember {
                List(savedCount) { index ->
                    WePrefs.getStringOrDef("$KEY_REPLY_ITEM_PREFIX$index", if (index == 0) "大家好，我是新来的，请多关照～" else "")
                }.toMutableStateList()
            }

            fun applyCount() {
                val target = countDraft.toIntOrNull()?.coerceIn(1, MAX_REPLY_COUNT) ?: return
                countDraft = target.toString()
                while (items.size < target) items.add("")
                while (items.size > target) items.removeAt(items.size - 1)
            }

            AlertDialogContent(
                title = { Text(stringResource(R.string.feature_auto_reply_after_join_group_name)) },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            TextField(
                                value = countDraft,
                                onValueChange = { countDraft = it.filter { c -> c.isDigit() } },
                                modifier = Modifier.weight(1f),
                                label = { Text(stringResource(R.string.auto_reply_after_join_group_count_label)) }
                            )
                            Button(onClick = { applyCount() }, modifier = Modifier.padding(start = 8.dp)) {
                                Text(stringResource(R.string.dialog_confirm))
                            }
                        }
                        items.forEachIndexed { index, value ->
                            key(index) {
                                TextField(
                                    value = value,
                                    onValueChange = { items[index] = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text(stringResource(R.string.auto_reply_after_join_group_item_label, index + 1)) }
                                )
                            }
                        }
                        TextField(
                            value = intervalInput,
                            onValueChange = { intervalInput = it.filter { c -> c.isDigit() } },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.auto_reply_after_join_group_interval_label)) }
                        )
                    }
                },
                dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
                confirmButton = {
                    Button(onClick = {
                        applyCount()
                        val intervalMs = intervalInput.toLongOrNull()?.coerceIn(0L, MAX_INTERVAL_MS) ?: return@Button
                        val finalCount = items.size.coerceIn(1, MAX_REPLY_COUNT)
                        WePrefs.putInt(KEY_REPLY_COUNT, finalCount)
                        WePrefs.putLong(KEY_SEND_INTERVAL_MS, intervalMs)
                        items.forEachIndexed { index, text -> WePrefs.putString("$KEY_REPLY_ITEM_PREFIX$index", text.trim().take(MAX_MESSAGE_LENGTH)) }
                        for (i in finalCount until MAX_REPLY_COUNT) WePrefs.remove("$KEY_REPLY_ITEM_PREFIX$i")
                        onDismiss()
                    }) { Text(stringResource(R.string.dialog_confirm)) }
                })
        }
    }

    private fun submitReplies(roomId: String, selfWxId: String) {
        if (!markDedupKey(roomId)) return

        val count = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT).coerceIn(1, MAX_REPLY_COUNT)
        val intervalMs = WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).coerceIn(0L, MAX_INTERVAL_MS)

        val messages = (0 until count).mapNotNull { index ->
            WePrefs.getStringOrDef("$KEY_REPLY_ITEM_PREFIX$index", "").trim().takeIf { it.isNotEmpty() }
        }

        if (messages.isEmpty()) return

        scope.launch {
            try {
                messages.forEachIndexed { index, msg ->
                    if (WeApi.selfWxId != selfWxId) return@launch
                    
                    // 单次发信，绝不重试，根除刷屏
                    WeMessageApi.sendText(roomId, msg)
                    WeLogger.i(TAG, "sent reply[$index] to room=$roomId")
                    
                    if (index < messages.size - 1 && intervalMs > 0L) {
                        delay(intervalMs)
                    }
                }
            } catch (e: Exception) {
                WeLogger.w(TAG, "reply submission failed room=$roomId", e)
            }
        }
    }

    private fun markDedupKey(roomId: String): Boolean = synchronized(dedupKeys) {
        if (dedupKeys.containsKey(roomId)) return false
        if (dedupKeys.size >= MAX_DEDUP_KEYS) dedupKeys.entries.iterator().run {
            next()
            remove()
        }
        dedupKeys[roomId] = Unit
        true
    }

    private fun String.isSupportedChatroomId(): Boolean {
        val lowerCaseId = lowercase(Locale.ROOT)
        return lowerCaseId.endsWith("@chatroom") || lowerCaseId.endsWith("@im.chatroom")
    }

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())
}
