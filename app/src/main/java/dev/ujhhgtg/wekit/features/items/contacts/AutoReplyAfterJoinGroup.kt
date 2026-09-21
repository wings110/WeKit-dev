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

    // 内存去重池：防止单次加群事件因为微信自身重试导致发送多遍
    private val dedupKeys = LinkedHashMap<String, Unit>(MAX_DEDUP_KEYS, 0.75f, true)
    private var scope = newScope()

    override fun onEnable() {
        if (!scope.coroutineContext[Job]!!.isActive) scope = newScope()

        // 拦截微信底层消息入库（极速触发）
        registerUnhook(WeMessageApi.methodMsgInfoStorageInsertMessage.method.hookDirectly(object : HookCallback() {
            override fun afterHookedMethod(param: HookParam) {
                val msgInfoObj = param.args[0] ?: return
                
                // 使用 WeKit 内置包装类安全提取字段
                val msgInfo = runCatching { MessageInfo(msgInfoObj) }.getOrNull() ?: return
                val talker = msgInfo.talker
                
                if (!talker.isSupportedChatroomId()) return

                val type = msgInfo.typeCode
                val content = msgInfo.content ?: return

                // 仅拦截系统消息 (10000 为明文，10002 为 XML)
                if (type == 10000 || type == 10002) {
                    val selfWxId = WeApi.selfWxId
                    
                    // 【双重身份锁】判断是否为你本人加入群聊
                    val isJoinEvent = if (type == 10002 && content.contains("<sysmsg type=\"addchatroommember\">")) {
                        // 锁1：XML 协议兜底，确保被拉入群的微信号中包含你自己
                        content.contains(selfWxId)
                    } else {
                        // 锁2：明文精准匹配，明确包含“你”作为动作承受方，排除“A邀请B”的旁观事件
                        (content.contains("邀请你") && content.contains("群聊")) || 
                        content.contains("你通过扫描") || 
                        content.contains("你加入了群聊")
                    }

                    if (isJoinEvent) {
                        WeLogger.i(TAG, "Fast join event detected for self in $talker, firing reply.")
                        submitReplies(talker)
                    }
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
            val savedCount = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT)
                .coerceIn(1, MAX_REPLY_COUNT)

            var countDraft by remember { mutableStateOf(savedCount.toString()) }

            var intervalInput by remember {
                mutableStateOf(
                    WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).toString()
                )
            }

            val items = remember {
                List(savedCount) { index ->
                    WePrefs.getStringOrDef(
                        "$KEY_REPLY_ITEM_PREFIX$index",
                        if (index == 0) "大家好，我是新来的，请多关照～" else ""
                    )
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                        ) {
                            TextField(
                                value = countDraft,
                                onValueChange = { input -> countDraft = input.filter { it.isDigit() } },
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
                dismissButton = {
                    TextButton(onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
                },
                confirmButton = {
                    Button(onClick = {
                        applyCount()
                        val intervalMs = intervalInput.toLongOrNull()?.coerceIn(0L, MAX_INTERVAL_MS) ?: return@Button
                        val finalCount = items.size.coerceIn(1, MAX_REPLY_COUNT)

                        WePrefs.putInt(KEY_REPLY_COUNT, finalCount)
                        WePrefs.putLong(KEY_SEND_INTERVAL_MS, intervalMs)

                        items.forEachIndexed { index, text ->
                            WePrefs.putString("$KEY_REPLY_ITEM_PREFIX$index", text.trim().take(MAX_MESSAGE_LENGTH))
                        }
                        for (i in finalCount until MAX_REPLY_COUNT) {
                            WePrefs.remove("$KEY_REPLY_ITEM_PREFIX$i")
                        }
                        onDismiss()
                    }) { Text(stringResource(R.string.dialog_confirm)) }
                })
        }
    }

    private fun submitReplies(roomId: String) {
        if (!markDedupKey(roomId)) return

        val count = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT).coerceIn(1, MAX_REPLY_COUNT)
        val intervalMs = WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).coerceIn(0L, MAX_INTERVAL_MS)

        val messages = (0 until count).mapNotNull { index ->
            WePrefs.getStringOrDef("$KEY_REPLY_ITEM_PREFIX$index", "").trim().takeIf { it.isNotEmpty() }
        }

        if (messages.isEmpty()) return

        scope.launch {
            try {
                // 核心安全带：延时 800 毫秒，让出 CPU 锁确保 SQLite 事务提交，完成会话生成
                delay(800)
                
                messages.forEachIndexed { index, msg ->
                    val sent = WeMessageApi.sendText(roomId, msg)
                    WeLogger.i(TAG, "sent reply[$index] to room=$roomId ok=$sent")
                    
                    if (!sent && index == 0) {
                        WeLogger.w(TAG, "first reply failed, aborting remaining for room=$roomId")
                        return@launch
                    }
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
