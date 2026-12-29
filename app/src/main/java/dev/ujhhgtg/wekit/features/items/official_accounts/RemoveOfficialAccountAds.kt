package dev.ujhhgtg.wekit.features.items.official_accounts

import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.features.api.net.WePacketManager
import dev.ujhhgtg.wekit.features.api.net.WeProtoData
import dev.ujhhgtg.wekit.features.api.net.abc.IWePacketInterceptor
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.features.core.SwitchFeature
import dev.ujhhgtg.wekit.utils.WeLogger
import org.json.JSONArray
import org.json.JSONObject

/**
 * 公众号去广告调试日志开关（可在 WeKit 设置里实时开关，无需重新编译）。
 * 控制 CAPTURE_MODE（完整抓包 dump）与 DIAG_ALL_URIS（全部请求 URI 日志）。
 */
object RemoveOfficialAccountAdsDebugLog : SwitchFeature() {
    override val technicalId = "公众号去广告调试日志"
    override val nameRes = R.string.feature_remove_official_account_ads_debug_log_name
    override val categoryIds = listOf(FeatureCategoryIds.OFFICIAL_ACCOUNTS)
    override val descriptionRes = R.string.feature_remove_official_account_ads_debug_log_description
    override val defaultEnabled: Boolean = false

    @Volatile
    var enabled: Boolean = false
        private set

    override fun onEnable() {
        enabled = true
    }

    override fun onDisable() {
        enabled = false
    }
}

/**
 * 公众号去广告（单次递归合并优化版）。
 */
object RemoveOfficialAccountAds : SwitchFeature(), IWePacketInterceptor {

    override val technicalId = "公众号去广告"
    override val nameRes = R.string.feature_remove_official_account_ads_name
    override val categoryIds = listOf(FeatureCategoryIds.OFFICIAL_ACCOUNTS)
    override val descriptionRes = R.string.feature_remove_official_account_ads_description

    private const val TAG = "RemoveOfficialAccountAds"

    /** item 内承载广告子消息的字段号（静态分析确认，仅适用于 SingleAppMsgItem 类 schema）。 */
    private const val AD_INFO_FIELD = 6
    private const val AD_INFO_FIELD_KEY = "6"

    /** 订阅号信息流的消息列表重排（cgiId 4687）。广告投放位的 JSON 内嵌在其响应里。 */
    private const val URI_BIZ_MSG_RESORT = "/cgi-bin/mmbiz-bin/timeline/bizmsgresortv2"

    /** 推荐信息流（cgiId 4326）——主要广告投放位之一。 */
    private const val URI_RECOMMEND_FEEDS = "/cgi-bin/mmbiz-bin/timeline/getrecommendfeedsv2"

    /** Box / 聚合页的消息批量拉取。其 schema 含 SingleAppMsgItem，广告靠 item 字段 6 标记。 */
    private const val URI_BATCH_GET_MSG_LIST = "/cgi-bin/mmbiz-bin/batchgetmsglist"

    /** 视频号 / 视频前贴片相关的异步加载信息。 */
    private const val URI_FINDER_ASYNC_LOAD =
        "/cgi-bin/micromsg-bin/finderbatchgetobjectasyncloadinfo"

    private val targetUris = setOf(
        URI_BIZ_MSG_RESORT,
        URI_RECOMMEND_FEEDS,
        URI_BATCH_GET_MSG_LIST,
        URI_FINDER_ASYNC_LOAD,
    )

    /** 走 SingleAppMsgItem 类 schema（用字段 6 检测广告）的 URI，暂时留空等待样本确认。 */
    private val itemSchemaUris = setOf<String>()

    private val AD_ARRAY_KEYS = setOf("ad_slot_data", "advertisement_info", "no_ad_indicator_info")
    private const val AD_NUM_KEY = "advertisement_num"
    private const val AD_CHECK_KEY = "check_ad_resp"
    private val AD_STRONG_ARRAY_KEYS = setOf("ad_slot_data", "advertisement_info")
    private const val AD_CARD_PREFIX = "ad_card"

    override fun onEnable() {
        WePacketManager.addInterceptor(this)
    }

    override fun onDisable() {
        WePacketManager.removeInterceptor(this)
    }

    override fun onRequest(uri: String, cgiId: Int, reqBytes: ByteArray): ByteArray? {
        if (RemoveOfficialAccountAdsDebugLog.enabled) {
            WeLogger.i("$TAG.Diag", "REQ  uri=$uri cgiId=$cgiId len=${reqBytes.size}")
        }
        return null
    }

    override fun onResponse(uri: String, cgiId: Int, respBytes: ByteArray): ByteArray? {
        val debugLog = RemoveOfficialAccountAdsDebugLog.enabled
        if (debugLog) {
            WeLogger.i("$TAG.Diag", "RESP uri=$uri cgiId=$cgiId len=${respBytes.size}")
        }

        if (uri !in targetUris) return null

        return try {
            val data = WeProtoData.fromBytes(respBytes)
            val root = data.toJsonObject()
            val usesItemSchema = uri in itemSchemaUris

            if (debugLog) {
                captureDump(uri, cgiId, respBytes.size, root, usesItemSchema)
            }

            // 合并为单次遍历，减少大响应体下的重复递归与临时集合分配
            val cleared = cleanNodeInSinglePass(root, usesItemSchema)
            if (cleared == 0) return null

            data.applyViewJson(root, true)
            WeLogger.i(TAG, "neutralized/removed $cleared ad block(s) in $uri")
            data.toPacketBytes()
        } catch (e: Exception) {
            WeLogger.e(TAG, "onResponse failed for $uri", e)
            null
        }
    }

    // ---------------------------------------------------------------------------
    // 单次递归清理：合并内嵌广告 JSON、ad_card 创意及 SingleAppMsgItem 广告项
    // ---------------------------------------------------------------------------

    private fun cleanNodeInSinglePass(node: Any?, usesItemSchema: Boolean): Int {
        var count = 0
        when (node) {
            is JSONObject -> {
                val it = node.keys()
                while (it.hasNext()) {
                    val key = it.next()
                    when (val v: Any? = node.opt(key)) {
                        is String -> {
                            val inner = v.asAdControlJsonOrNull()
                            if (inner != null && neutralizeAdKeys(inner)) {
                                node.put(key, inner.toString())
                                count++
                            }
                        }

                        is JSONObject -> {
                            if (isAdEntry(v)) {
                                it.remove()
                                count++
                            } else {
                                count += cleanNodeInSinglePass(v, usesItemSchema)
                            }
                        }

                        is JSONArray -> {
                            count += cleanNodeInSinglePass(v, usesItemSchema)
                        }
                    }
                }
            }

            is JSONArray -> {
                var i = 0
                while (i < node.length()) {
                    val item = node.opt(i)
                    if (isAdEntry(item) || (usesItemSchema && isAdItem(item))) {
                        node.remove(i)
                        count++
                    } else {
                        count += cleanNodeInSinglePass(item, usesItemSchema)
                        i++
                    }
                }
            }
        }
        return count
    }

    // ---------------------------------------------------------------------------
    // 抓包 (CAPTURE_MODE)
    // ---------------------------------------------------------------------------

    private fun captureDump(
        uri: String,
        cgiId: Int,
        len: Int,
        root: JSONObject,
        usesItemSchema: Boolean,
    ) {
        val adJsonHits = describeAdJson(root)
        val creativeHits = describeAdCreatives(root)
        val itemAdHits = if (usesItemSchema) describeAdItems(root) else ""
        val caughtAd = adJsonHits.isNotBlank() || creativeHits.isNotBlank() || itemAdHits.isNotBlank()

        WeLogger.logChunkedI(
            "$TAG.Capture",
            buildString {
                append("SUMMARY caughtAd=$caughtAd uri=$uri cgiId=$cgiId len=$len\n")
                if (adJsonHits.isNotBlank()) append("adJsonHits:\n$adJsonHits")
                if (creativeHits.isNotBlank()) append("adCreatives:\n$creativeHits")
                if (itemAdHits.isNotBlank()) append("itemAdHits(field$AD_INFO_FIELD):\n$itemAdHits")
                append("full:\n${root.toString(2)}")
            }
        )
    }

    // ---------------------------------------------------------------------------
    // 内嵌广告 JSON
    // ---------------------------------------------------------------------------

    private fun String.asAdControlJsonOrNull(): JSONObject? {
        if (length < 15) return null
        val s = trim()
        if (s.length < 15 || !s.startsWith("{") || !s.endsWith("}")) return null
        if (AD_ARRAY_KEYS.none { it in s } && AD_NUM_KEY !in s && AD_CHECK_KEY !in s) return null
        return try {
            JSONObject(s)
        } catch (_: Exception) {
            null
        }
    }

    private fun neutralizeAdKeys(json: JSONObject): Boolean {
        var modified = false
        for (k in AD_ARRAY_KEYS) {
            if (json.has(k)) {
                json.put(k, JSONArray())
                modified = true
            }
        }
        if (json.has(AD_NUM_KEY)) {
            json.put(AD_NUM_KEY, 0)
            modified = true
        }
        if (json.has(AD_CHECK_KEY)) {
            json.put(AD_CHECK_KEY, JSONObject().apply {
                put("aid", "0")
                put("del_aid", JSONArray())
                put("offline_aid", JSONArray())
                put("online_aid", JSONArray())
            })
            modified = true
        }
        return modified
    }

    private fun describeAdJson(node: Any?, prefix: String = "root"): String {
        val sb = StringBuilder()
        when (node) {
            is JSONObject -> for (key in node.keys()) {
                val v = node.opt(key)
                if (v is String) {
                    val inner = v.asAdControlJsonOrNull()
                    if (inner != null) {
                        val strongHits = AD_STRONG_ARRAY_KEYS.filter { inner.opt(it).isNonEmptyAdValue() } +
                                if (inner.opt(AD_NUM_KEY).isNonEmptyAdValue()) listOf(AD_NUM_KEY) else emptyList()
                        if (strongHits.isNotEmpty()) {
                            val allKeys = (AD_ARRAY_KEYS + AD_NUM_KEY + AD_CHECK_KEY).filter { inner.has(it) }
                            sb.append("$prefix.$key  strong=$strongHits all=$allKeys\n")
                        }
                    }
                } else {
                    sb.append(describeAdJson(v, "$prefix.$key"))
                }
            }

            is JSONArray -> for (i in 0 until node.length()) sb.append(describeAdJson(node.opt(i), "$prefix[$i]"))
        }
        return sb.toString()
    }

    private fun Any?.isNonEmptyAdValue(): Boolean = when (this) {
        is JSONArray -> length() > 0
        is JSONObject -> length() > 0
        is Number -> toInt() != 0
        is String -> isNotEmpty() && this != "0"
        else -> false
    }

    // ---------------------------------------------------------------------------
    // SingleAppMsgItem & ad_card 判定
    // ---------------------------------------------------------------------------

    private fun isAdItem(item: Any?): Boolean {
        val obj = item as? JSONObject ?: return false
        return obj.opt(AD_INFO_FIELD_KEY) is JSONObject
    }

    private fun describeAdItems(node: Any?, prefix: String = "root"): String {
        val sb = StringBuilder()
        when (node) {
            is JSONObject -> for (key in node.keys()) {
                val v = node.opt(key)
                if (v is JSONObject && v.opt(AD_INFO_FIELD_KEY) is JSONObject) {
                    sb.append("$prefix.$key\n")
                }
                sb.append(describeAdItems(v, "$prefix.$key"))
            }

            is JSONArray -> for (i in 0 until node.length()) {
                val item = node.opt(i)
                if (isAdItem(item)) sb.append("$prefix[$i]\n")
                sb.append(describeAdItems(item, "$prefix[$i]"))
            }
        }
        return sb.toString()
    }

    private fun isAdCreative(node: Any?): Boolean {
        val obj = node as? JSONObject ?: return false
        return (obj.opt("1") as? String)?.startsWith(AD_CARD_PREFIX) == true
    }

    private fun isAdEntry(node: Any?): Boolean {
        val obj = node as? JSONObject ?: return false
        for (key in obj.keys()) {
            if (isAdCreative(obj.opt(key))) return true
        }
        return false
    }

    private fun describeAdCreatives(node: Any?, prefix: String = "root"): String {
        val sb = StringBuilder()
        when (node) {
            is JSONObject -> for (key in node.keys()) {
                val v = node.opt(key)
                if (isAdCreative(v)) {
                    val name = (v as JSONObject).opt("1")
                    sb.append("$prefix.$key  $name\n")
                } else {
                    sb.append(describeAdCreatives(v, "$prefix.$key"))
                }
            }

            is JSONArray -> for (i in 0 until node.length()) sb.append(describeAdCreatives(node.opt(i), "$prefix[$i]"))
        }
        return sb.toString()
    }
}
