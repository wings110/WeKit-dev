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
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexMethod
import dev.ujhhgtg.wekit.features.api.core.WeApi
import dev.ujhhgtg.wekit.features.api.core.WeDatabaseApi
import dev.ujhhgtg.wekit.features.api.core.WeMessageApi
import dev.ujhhgtg.wekit.features.api.core.models.ChatroomSyncStateReadResult
import dev.ujhhgtg.wekit.features.api.core.models.MessageInfo
import dev.ujhhgtg.wekit.features.api.core.models.WeChatroomSyncState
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
import org.luckypray.dexkit.DexKitBridge
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.Locale

object AutoReplyAfterJoinGroup : ClickableFeature(), IResolveDex {

    override val technicalId = "加入群聊自动回复"
    override val nameRes = R.string.feature_auto_reply_after_join_group_name
    override val categoryIds = listOf(FeatureCategoryIds.CONTACTS_GROUPS)
    override val descriptionRes = R.string.feature_auto_reply_after_join_group_description

    override val defaultEnabled: Boolean = true

    private const val TAG = "AutoReplyAfterJoinGroup"
    private const val MAX_SNAPSHOTS = 128
    private const val MAX_DEDUP_KEYS = 256

    private const val KEY_REPLY_COUNT = "auto_reply_after_join_group_count"
    private const val KEY_REPLY_ITEM_PREFIX = "auto_reply_after_join_group_item_"
    private const val KEY_SEND_INTERVAL_MS = "auto_reply_after_join_group_interval_ms"

    private const val DEFAULT_REPLY_COUNT = 1
    private const val MAX_REPLY_COUNT = 20
    private const val DEFAULT_INTERVAL_MS = 100L
    private const val MAX_INTERVAL_MS = 60_000L
    private const val MAX_MESSAGE_LENGTH = 4_000

    private val methodSyncChatroomMembers by dexMethod()
    private val stateLock = Any()
    private val snapshots = IdentityHashMap<HookParam, SyncSnapshot>()
    private val dedupKeys = LinkedHashMap<String, Unit>(MAX_DEDUP_KEYS, 0.75f, true)
    private var observedSelfWxId: String? = null
    private var scope = newScope()

    private val PRIMITIVE_TYPE_NAMES = setOf(
        "boolean", "byte", "char", "double", "float",
        "int", "long", "short", "void", "java.lang.String"
    )

    private data class SyncSnapshot(
        val roomId: String,
        val oldState: ChatroomSyncStateReadResult,
        val selfWxId: String,
    )

    override fun resolveDex(dexKit: DexKitBridge) {
        val matches = dexKit.findMethod {
            matcher {
                returnType = "boolean"
                paramCount(10, 11)
                usingStrings("MicroMsg.ChatroomMembersLogic", "SyncAddChatroomMember")
            }
        }.filter { method ->
            val params = method.paramTypeNames
            params[0] == "java.lang.String" && params[1] == "java.lang.String" &&
            params[3] == "int" && params[8] == "boolean" &&
            (params.size == 10 || params[10] == "int") &&
            params[2] !in PRIMITIVE_TYPE_NAMES
        }
        check(matches.size == 1) { "expected one ChatroomMembersLogic sync method" }
        methodSyncChatroomMembers.setDescriptor(matches.single())
    }

    override fun onEnable() {
        if (!scope.coroutineContext[Job]!!.isActive) scope = newScope()

        // 【触发器 1：早鸟极速拦截】直接捕获 10000 类型的入群通知
        registerUnhook(WeMessageApi.methodMsgInfoStorageInsertMessage.method.hookDirectly(object : HookCallback() {
            override fun afterHookedMethod(param: HookParam) {
                val msgInfoObj = param.args[0] ?: return
                val msgInfo = runCatching { MessageInfo(msgInfoObj) }.getOrNull() ?: return
                val talker = msgInfo.talker
                if (!talker.isSupportedChatroomId()) return

                val type = msgInfo.typeCode
                val content = msgInfo.content ?: return

                if (type == 10000 || type == 10002) {
                    val isJoinEvent = content.contains("加入了群聊") || 
                                      content.contains("邀请你") || 
                                      content.contains("通过扫描") ||
                                      content.contains("addchatroommember")
                    if (isJoinEvent) {
                        WeLogger.i(TAG, "Early join event detected via msg insert in $talker")
                        attemptSubmitReplies(talker, WeApi.selfWxId)
                    }
                }
            }
        }))

        // 【触发器 2：官方同步拦截】作为最稳固的安全兜底，防止极速拦截失效
        registerUnhook(methodSyncChatroomMembers.method.hookDirectly(object : HookCallback() {
            override fun beforeHookedMethod(param: HookParam) {
                val roomId = param.args[0] as String
                if (!roomId.isSupportedChatroomId()) return
                val selfWxId = WeApi.selfWxId
                if (selfWxId.isEmpty()) return

                val snapshot = SyncSnapshot(roomId, WeDatabaseApi.getChatroomSyncState(roomId), selfWxId)
                synchronized(stateLock) {
                    observeAccount(selfWxId)
                    if (snapshots.size >= MAX_SNAPSHOTS) snapshots.entries.iterator().run { next(); remove() }
                    snapshots[param] = snapshot
                }
            }

            override fun afterHookedMethod(param: HookParam) {
                val selfWxId = WeApi.selfWxId
                val snapshot = synchronized(stateLock) {
                    val pendingSnapshot = snapshots.remove(param) ?: return
                    if (selfWxId != pendingSnapshot.selfWxId) { observeAccount(selfWxId); return }
                    observeAccount(selfWxId)
                    pendingSnapshot
                }
                if (param.throwable != null) return

                val oldState = when (snapshot.oldState) {
                    ChatroomSyncStateReadResult.MissingRow -> null
                    is ChatroomSyncStateReadResult.Available -> snapshot.oldState.state
                    ChatroomSyncStateReadResult.Unavailable -> return
                }
                val newState = when (val result = WeDatabaseApi.getChatroomSyncState(snapshot.roomId)) {
                    is ChatroomSyncStateReadResult.Available -> result.state
                    else -> return
                }

                if (shouldMuteJoinedGroup(oldState, newState, snapshot.selfWxId)) {
                    WeLogger.i(TAG, "Robust join event detected via sync completion in ${snapshot.roomId}")
                    attemptSubmitReplies(snapshot.roomId, snapshot.selfWxId)
                }
            }
        }))
    }

    override fun onDisable() {
        scope.cancel()
        synchronized(stateLock) {
            snapshots.clear()
            dedupKeys.clear()
            observedSelfWxId = null
        }
    }

    private fun attemptSubmitReplies(roomId: String, selfWxId: String) {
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
                    var sent = false
                    
                    // 【核心破局点：激进重试引擎】
                    // 不再只尝试一次，而是每 500 毫秒叩击一次微信底层发送接口，持续最多 10 秒
                    // 一旦微信内部会话构建完毕放行，瞬间就能发出去并跳出循环
                    for (attempt in 1..20) {
                        if (WeApi.selfWxId != selfWxId) return@launch
                        sent = WeMessageApi.sendText(roomId, msg)
                        
                        if (sent) {
                            WeLogger.i(TAG, "sent reply[$index] to room=$roomId on attempt $attempt")
                            break
                        }
                        delay(500)
                    }
                    
                    if (!sent && index == 0) {
                        WeLogger.w(TAG, "first reply failed after 20 attempts, aborting remaining for room=$roomId")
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

    private fun shouldMuteJoinedGroup(
        oldState: WeChatroomSyncState?,
        newState: WeChatroomSyncState,
        selfWxId: String,
    ): Boolean =
        newState.roomId.isSupportedChatroomId() &&
            (oldState == null || selfWxId !in oldState.memberIds) &&
            selfWxId in newState.memberIds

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

    private fun observeAccount(selfWxId: String) {
        if (observedSelfWxId != null && observedSelfWxId != selfWxId) {
            snapshots.clear()
            dedupKeys.clear()
        }
        observedSelfWxId = selfWxId
    }

    private fun markDedupKey(key: String): Boolean = synchronized(stateLock) {
        if (dedupKeys.containsKey(key)) return@synchronized false
        if (dedupKeys.size >= MAX_DEDUP_KEYS) dedupKeys.entries.iterator().run { next(); remove() }
        dedupKeys[key] = Unit
        true
    }

    private fun String.isSupportedChatroomId(): Boolean {
        val lowerCaseId = lowercase(Locale.ROOT)
        return lowerCaseId.endsWith("@chatroom") || lowerCaseId.endsWith("@im.chatroom")
    }

    private fun newScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())
}
