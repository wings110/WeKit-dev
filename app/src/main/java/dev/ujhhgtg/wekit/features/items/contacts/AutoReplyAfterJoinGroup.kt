package dev.ujhhgtg.wekit.features.items.contacts

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.ujhhgtg.wekit.R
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
    private const val KEY_SPECIFY_INVITER = "auto_reply_after_join_group_specify_inviter"
    private const val KEY_INVITER_LIST = "auto_reply_after_join_group_inviter_list"

    private const val DEFAULT_REPLY_COUNT = 1
    private const val MAX_REPLY_COUNT = 20
    private const val DEFAULT_INTERVAL_MS = 100L
    private const val MAX_INTERVAL_MS = 60_000L
    private const val MAX_MESSAGE_LENGTH = 4000

    private val INVITER_LINK_REGEX = Regex(
        """<link\s+[^>]*name="(?:username|adder|inviter)"[^>]*>([\s\S]*?)</link>""",
        RegexOption.IGNORE_CASE
    )
    private val MEMBER_TAG_REGEX = Regex(
        """<(?:username|nickname)>(?:<!\[CDATA\[)?([\s\S]*?)(?:\]\]>)?</(?:username|nickname)>""",
        RegexOption.IGNORE_CASE
    )
    private val PLAIN_INVITER_REGEX = Regex("""["“]([^"”]+)["”]邀请你""")

    private val dedupKeys = LinkedHashMap<String, Unit>(MAX_DEDUP_KEYS, 0.75f, true)

    @Volatile private var cachedMessages: List<String> = emptyList()
    @Volatile private var cachedIntervalMs: Long = DEFAULT_INTERVAL_MS
    @Volatile private var cachedSpecifyInviter: Boolean = false
    @Volatile private var cachedInviters: Set<String> = emptySet()
    private var scope = newScope()

    override fun onEnable() {
        if (!scope.coroutineContext[Job]!!.isActive) scope = newScope()
        refreshCache()

        val targetMethod = runCatching { WeMessageApi.methodMsgInfoStorageInsertMessage.method }
            .getOrElse { e ->
                WeLogger.w(TAG, "Skip hook: methodMsgInfoStorageInsertMessage unavailable", e)
                return
            }

        registerUnhook(targetMethod.hookDirectly(object : HookCallback() {
            override fun afterHookedMethod(param: HookParam) {
                // 1. 未配置有效回复内容或开启白名单却未填拉群人时，直接零开销返回
                val messages = cachedMessages
                if (messages.isEmpty()) return
                val specifyInviter = cachedSpecifyInviter
                val allowedInviters = cachedInviters
                if (specifyInviter && allowedInviters.isEmpty()) return

                val msgInfoObj = param.args[0] ?: return
                val msgInfo = runCatching { MessageInfo(msgInfoObj) }.getOrNull() ?: return

                // 2. 快速过滤高频普通聊天消息类型（文本/图片/语音/名片/视频/表情/转账/引用等）
                when (msgInfo.typeCode) {
                    1, 3, 34, 42, 43, 47, 48, 49, 50, 62 -> return
                }

                // 3. 零字符串分配校验是否为群聊 ID
                val talker = msgInfo.talker
                if (!talker.isSupportedChatroomId()) return

                // 4. 已回复过的群提前短路，避免重复读取和正则解析
                if (isAlreadyHandled(talker)) return

                // 5. 仅匹配包含 <sysmsg 且明确为“你”本人进群的系统提示
                val content = msgInfo.content
                if (!content.contains("<sysmsg")) return

                val isJoinEvent = content.contains("邀请你") ||
                    content.contains("你加入了群聊") ||
                    content.contains("你通过扫描")

                if (!isJoinEvent) return

                if (specifyInviter) {
                    val inviterTokens = extractInviterTokens(content)
                    val matched = inviterTokens.any { it in allowedInviters }
                    if (!matched) {
                        WeLogger.i(TAG, "Skip room=$talker: inviter $inviterTokens not in $allowedInviters")
                        return
                    }
                    WeLogger.i(TAG, "Matched specified inviter $inviterTokens for room=$talker")
                } else {
                    WeLogger.i(TAG, "Instant join event detected room=$talker")
                }

                submitReplies(talker, messages)
            }
        }))
    }

    override fun onDisable() {
        scope.cancel()
        synchronized(dedupKeys) { dedupKeys.clear() }
        cachedMessages = emptyList()
        cachedIntervalMs = DEFAULT_INTERVAL_MS
        cachedSpecifyInviter = false
        cachedInviters = emptySet()
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            val savedCount = WePrefs.getIntOrDef(KEY_REPLY_COUNT, DEFAULT_REPLY_COUNT).coerceIn(1, MAX_REPLY_COUNT)
            var countDraft by remember { mutableStateOf(savedCount.toString()) }
            var intervalInput by remember { mutableStateOf(WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).toString()) }
            var specifyInviter by remember { mutableStateOf(WePrefs.getIntOrDef(KEY_SPECIFY_INVITER, 0) == 1) }
            var inviterInput by remember { mutableStateOf(WePrefs.getStringOrDef(KEY_INVITER_LIST, "")) }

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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "仅指定拉群人触发",
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = specifyInviter,
                                onCheckedChange = { specifyInviter = it }
                            )
                        }
                        if (specifyInviter) {
                            TextField(
                                value = inviterInput,
                                onValueChange = { inviterInput = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp),
                                label = { Text("指定拉群人（昵称或wxid，多个用逗号/换行分隔）") },
                                placeholder = { Text("例如：王运鹏") }
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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

                        WePrefs.putInt(KEY_SPECIFY_INVITER, if (specifyInviter) 1 else 0)
                        WePrefs.putString(KEY_INVITER_LIST, inviterInput.trim())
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
        cachedIntervalMs = WePrefs.getLongOrDef(KEY_SEND_INTERVAL_MS, DEFAULT_INTERVAL_MS).coerceIn(0L, MAX_INTERVAL_MS)
        cachedSpecifyInviter = WePrefs.getIntOrDef(KEY_SPECIFY_INVITER, 0) == 1
        cachedInviters = parseInviterList(WePrefs.getStringOrDef(KEY_INVITER_LIST, ""))
    }

    private fun parseInviterList(raw: String): Set<String> {
        return raw.split(',', '，', ';', '；', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun extractInviterTokens(content: String): Set<String> {
        val result = mutableSetOf<String>()
        if (content.contains("<link")) {
            INVITER_LINK_REGEX.findAll(content).forEach { linkMatch ->
                val linkBody = linkMatch.groupValues[1]
                MEMBER_TAG_REGEX.findAll(linkBody).forEach { memberMatch ->
                    val value = memberMatch.groupValues[1].trim()
                    if (value.isNotEmpty()) result.add(value)
                }
            }
        }
        if (result.isEmpty()) {
            PLAIN_INVITER_REGEX.find(content)?.groupValues?.getOrNull(1)?.trim()?.let {
                if (it.isNotEmpty()) result.add(it)
            }
        }
        return result
    }

    private fun submitReplies(roomId: String, messages: List<String>) {
        if (!markDedupKey(roomId)) return
        if (messages.isEmpty()) return
        val intervalMs = cachedIntervalMs

        // 第 1 条消息直接在当前后台工作线程零延迟投递到发送队列，避免协程调度排队
        runCatching {
            WeMessageApi.sendText(roomId, messages[0])
            WeLogger.i(TAG, "sent reply[0] immediately to room=$roomId")
        }.onFailure { e ->
            WeLogger.w(TAG, "immediate reply[0] failed room=$roomId", e)
        }

        if (messages.size <= 1) return

        // 仅当配置了多条回复时，才启动协程按间隔发送第 2..N 条
        scope.launch {
            try {
                for (index in 1 until messages.size) {
                    if (intervalMs > 0L) delay(intervalMs)
                    WeMessageApi.sendText(roomId, messages[index])
                    WeLogger.i(TAG, "sent reply[$index] to room=$roomId")
                }
            } catch (e: Exception) {
                WeLogger.w(TAG, "follow-up reply submission failed room=$roomId", e)
            }
        }
    }

    private fun isAlreadyHandled(roomId: String): Boolean = synchronized(dedupKeys) {
        dedupKeys.containsKey(roomId)
    }

    private fun markDedupKey(roomId: String): Boolean = synchronized(dedupKeys) {
        if (dedupKeys.containsKey(roomId)) return false
        if (dedupKeys.size >= MAX_DEDUP_KEYS) dedupKeys.entries.iterator().run { next(); remove() }
        dedupKeys[roomId] = Unit
        true
    }

    private fun String.isSupportedChatroomId(): Boolean {
        return endsWith("@chatroom", ignoreCase = true) || endsWith("@im.chatroom", ignoreCase = true)
    }

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())
}
