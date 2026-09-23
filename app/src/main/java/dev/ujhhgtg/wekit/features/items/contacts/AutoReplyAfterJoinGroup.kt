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
    private const val MAX_MESSAGE_LENGTH = 4000

    private val dedupKeys = LinkedHashMap<String, Unit>(MAX_DEDUP_KEYS, 0.75f, true)

    @Volatile private var cachedMessages: List<String> = emptyList()
    @Volatile private var cachedIntervalMs: Long = DEFAULT_INTERVAL_MS
    private var scope = newScope()

    override fun onEnable() {
        if (!scope.coroutineContext[Job]!!.isActive) scope = newScope()
        refreshCache()

        registerUnhook(WeMessageApi.methodMsgInfoStorageInsertMessage.method.hookDirectly(object : HookCallback() {
            override fun afterHookedMethod(param: HookParam) {
                val msgInfoObj = param.args[0] ?: return
                val msgInfo = runCatching { MessageInfo(msgInfoObj) }.getOrNull() ?: return

                // 【極速攔截 1】最低成本 Int 判斷：普通文字訊息直接丟棄
                if (msgInfo.typeCode == 1) return

                val talker = msgInfo.talker
                // 【極速攔截 2】排除非群聊
                if (!talker.isSupportedChatroomId()) return

                val content = msgInfo.content ?: return
                // 【極速攔截 3】O(n) 字串搜尋，排除非 XML 系統訊息
                if (!content.contains("<sysmsg")) return

                // 【極速攔截 4】快速排除：整段 XML 完全不含入群關鍵字
                val hasAddMember = content.contains("addchatroommember")
                val hasSysTemplate = content.contains("sysmsgtemplate")
                if (!hasAddMember && !hasSysTemplate) return

                val selfWxId = WeApi.selfWxId

                // 【關鍵修復】不再因為 selfWxId 未就緒而誤判為非入群事件
                //  - selfWxId 為空時：放寬匹配（僅靠關鍵字/中文兜底）
                //  - selfWxId 非空時：做精確匹配，避免誤觸發
                val isJoinEvent = when {
                    hasAddMember -> {
                        if (selfWxId.isEmpty()) {
                            true // 無法精確校驗，暫且放行（去重機制會防止重複）
                        } else {
                            content.contains("<username><![CDATA[$selfWxId]]></username>") ||
                                content.contains("<username>$selfWxId</username>") ||
                                content.contains(selfWxId)
                        }
                    }

                    hasSysTemplate -> {
                        if (selfWxId.isEmpty()) {
                            // selfWxId 未就緒：靠中文關鍵字兜底
                            content.contains("邀请你") ||
                                content.contains("加入了群聊") ||
                                content.contains("加入群聊")
                        } else {
                            val inviteeIndex = content.indexOf("name=\"invitee\"")
                            val isInvitee = inviteeIndex != -1 &&
                                content.indexOf(selfWxId, startIndex = inviteeIndex) != -1
                            val isQrCodeJoin = content.contains("qrcode") &&
                                (content.contains("<username><![CDATA[$selfWxId]]></username>") ||
                                    content.contains("<username>$selfWxId</username>"))
                            isInvitee || isQrCodeJoin ||
                                content.contains("邀请你") ||
                                content.contains("加入了群聊")
                        }
                    }

                    else -> false
                }

                if (isJoinEvent) {
                    WeLogger.i(TAG, "Join event detected room=$talker selfWxId=$selfWxId")
                    submitReplies(talker, selfWxId)
                }
            }
        }))
    }

    override fun onDisable() {
        scope.cancel()
        synchronized(dedupKeys) { dedupKeys.clear() }
        cachedMessages = emptyList()
        cachedIntervalMs = DEFAULT_INTERVAL_MS
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            val savedCount = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT).coerceIn(1, MAX_REPLY_COUNT)
            var countDraft by remember { mutableStateOf(savedCount.toString()) }
            var intervalInput by remember {
                mutableStateOf(WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).toString())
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
                                    label = {
                                        Text(stringResource(R.string.auto_reply_after_join_group_item_label, index + 1))
                                    }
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
                        items.forEachIndexed { index, text ->
                            WePrefs.putString("$KEY_REPLY_ITEM_PREFIX$index", text.trim().take(MAX_MESSAGE_LENGTH))
                        }
                        for (i in finalCount until MAX_REPLY_COUNT) WePrefs.remove("$KEY_REPLY_ITEM_PREFIX$i")

                        refreshCache()
                        onDismiss()
                    }) { Text(stringResource(R.string.dialog_confirm)) }
                }
            )
        }
    }

    private fun refreshCache() {
        val count = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT).coerceIn(1, MAX_REPLY_COUNT)
        cachedMessages = (0 until count).mapNotNull { index ->
            WePrefs.getStringOrDef("$KEY_REPLY_ITEM_PREFIX$index", "").trim().takeIf { it.isNotEmpty() }
        }
        cachedIntervalMs = WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS)
            .coerceIn(0L, MAX_INTERVAL_MS)
    }

    private fun submitReplies(roomId: String, selfWxId: String) {
        if (!markDedupKey(roomId)) return
        val messages = cachedMessages
        if (messages.isEmpty()) return
        val intervalMs = cachedIntervalMs

        scope.launch {
            try {
                messages.forEachIndexed { index, msg ->
                    // selfWxId 若為空字符串，這裡的校驗會被跳過（不影響發送）
                    if (selfWxId.isNotEmpty() && WeApi.selfWxId != selfWxId) return@launch
                    WeMessageApi.sendText(roomId, msg)
                    WeLogger.i(TAG, "sent reply[$index] to room=$roomId")
                    if (index < messages.size - 1 && intervalMs > 0L) delay(intervalMs)
                }
            } catch (e: Exception) {
                WeLogger.w(TAG, "reply submission failed room=$roomId", e)
            }
        }
    }

    private fun markDedupKey(roomId: String): Boolean = synchronized(dedupKeys) {
        if (dedupKeys.containsKey(roomId)) return false
        if (dedupKeys.size >= MAX_DEDUP_KEYS) dedupKeys.entries.iterator().run { next(); remove() }
        dedupKeys[roomId] = Unit
        true
    }

    private fun String.isSupportedChatroomId(): Boolean {
        val lowerCaseId = lowercase(Locale.ROOT)
        return lowerCaseId.endsWith("@chatroom") || lowerCaseId.endsWith("@im.chatroom")
    }

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())
}