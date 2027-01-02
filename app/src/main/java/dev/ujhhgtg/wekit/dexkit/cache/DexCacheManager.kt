package dev.ujhhgtg.wekit.dexkit.cache

import dev.ujhhgtg.wekit.constants.Preferences
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.features.core.BaseFeature
import dev.ujhhgtg.wekit.preferences.WePrefs
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.fs.KnownPaths
import dev.ujhhgtg.wekit.utils.fs.createDirsSafe
import dev.ujhhgtg.wekit.utils.unreachable
import org.json.JSONObject
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.deleteIfExists
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Dex 缓存管理器
 * 负责管理 Dex 查找结果的缓存，支持版本控制和增量更新。
 *
 * 缓存的 key → value 由各 [dev.ujhhgtg.wekit.dexkit.dsl.BaseDexDelegate] 直接提供
 */
object DexCacheManager {

    private const val TAG = "DexCacheManager"

    private const val CACHE_DIR_NAME = "dex_cache"
    private const val CACHE_FILE_SUFFIX = ".json"
    private const val KEY_HOST_VERSION = "host_version"

    private val cacheDir: Path by lazy {
        (KnownPaths.moduleData / CACHE_DIR_NAME).createDirsSafe()
    }

    // 内存缓存：避免 isItemCacheValid 与 loadItemCache 在启动阶段重复读盘和解析同一个 JSON
    private val jsonCache = ConcurrentHashMap<String, JSONObject>()

    fun init(currentVer: String) {
        val cachedVer = WePrefs.getString(KEY_HOST_VERSION)
        if (cachedVer != currentVer) {
            WeLogger.i(TAG, "host version changed: $cachedVer -> $currentVer, resetting all cache")
            clearAllCache()
            Preferences.noDexResolve = false
            WeLogger.i(TAG, "disabling NO_DEX_RESOLVE due to host version change")
        }

        WePrefs.putString(KEY_HOST_VERSION, currentVer)
    }

    private fun readJsonCached(technicalId: String): JSONObject? {
        jsonCache[technicalId]?.let { return it }
        val cacheFile = getCacheFile(technicalId)
        if (!cacheFile.exists()) return null
        val json = JSONObject(cacheFile.readText())
        jsonCache[technicalId] = json
        return json
    }

    /**
     * 检查 Feature 的缓存是否完整有效。
     */
    fun isItemCacheValid(item: IResolveDex): Boolean {
        if (item !is BaseFeature) unreachable()

        return try {
            val json = readJsonCached(item.technicalId) ?: run {
                WeLogger.d(TAG, "cache not found for ${item.technicalId}")
                return false
            }

            val cachedHash = json.optString("methodHash", "")
            val currentHash = methodHash(item)
            if (cachedHash != currentHash) {
                WeLogger.d(TAG, "resolveDex of ${item.technicalPath} changed: cached=$cachedHash, current=$currentHash")
                return false
            }

            // 每个委托对应一个 key，全部必须存在且非空
            val missingOrEmpty = item.dexDelegates.filter { delegate ->
                val v = json.optString(delegate.key, "")
                v.isEmpty() || v == "null"
            }

            if (missingOrEmpty.isNotEmpty()) {
                WeLogger.d(TAG, "cache incomplete for ${item.technicalPath}, missing keys: ${missingOrEmpty.map { it.key }}")
                return false
            }

            true
        } catch (e: Exception) {
            jsonCache.remove(item.technicalId)
            WeLogger.e(TAG, "failed to read cache for: ${item.technicalPath}", e)
            false
        }
    }

    /**
     * 将 [item] 所有委托的当前描述符持久化到缓存文件。
     */
    fun saveItemCache(item: IResolveDex) {
        if (item !is BaseFeature) {
            error("item is not BaseFeature")
        }

        val cacheFile = getCacheFile(item.technicalId)
        try {
            val json = JSONObject()
            json.put("methodHash", methodHash(item))
            json.put("timestamp", System.currentTimeMillis())

            item.collectDescriptors().forEach { (key, value) ->
                json.put(key, value)
            }

            val tmpFile = cacheFile.resolveSibling("${cacheFile.fileName}.tmp")
            try {
                tmpFile.writeText(json.toString(2))
                try {
                    java.nio.file.Files.move(
                        tmpFile,
                        cacheFile,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    java.nio.file.Files.move(
                        tmpFile,
                        cacheFile,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } finally {
                tmpFile.deleteIfExists()
            }
            jsonCache[item.technicalId] = json
            WeLogger.d(TAG, "cache saved for: ${item.technicalPath}")
        } catch (e: Exception) {
            jsonCache.remove(item.technicalId)
            WeLogger.e(TAG, "failed to save cache for: ${item.technicalPath}", e)
            throw e
        }
    }

    /**
     * 从缓存文件加载原始 Map（不包含元数据 key）。
     */
    fun loadItemCache(item: IResolveDex): Map<String, Any>? {
        if (item !is BaseFeature) {
            error("item is not BaseFeature")
        }

        return try {
            val json = readJsonCached(item.technicalId) ?: return null
            buildMap {
                for (key in json.keys()) {
                    if (key !in META_KEYS) put(key, json.get(key))
                }
            }
        } catch (e: Exception) {
            jsonCache.remove(item.technicalId)
            WeLogger.e(TAG, "failed to load cache for: ${item.technicalPath}", e)
            null
        }
    }

    fun deleteCache(path: String) {
        jsonCache.remove(path)
        getCacheFile(path).deleteIfExists()
    }

    fun clearAllCache() {
        jsonCache.clear()
        cacheDir.listDirectoryEntries().forEach { path ->
            path.deleteIfExists()
        }
        WeLogger.i(TAG, "all cache cleared")
    }

    fun getOutdatedItems(items: List<IResolveDex>): List<IResolveDex> =
        items.filter { !isItemCacheValid(it) }

    // ---------------------------------------------------------------------------

    private val META_KEYS = setOf("methodHash", "timestamp")

    fun cacheFileName(technicalId: String): String =
        technicalId.replace("/", "_") + CACHE_FILE_SUFFIX

    private fun getCacheFile(technicalId: String): Path =
        cacheDir / cacheFileName(technicalId)

    /**
     * 获取 resolveDex 方法编译时生成的哈希，用于检测实现变化。
     */
    fun methodHash(item: IResolveDex): String {
        val hash = GeneratedMethodHashes.HASHES[(item as BaseFeature).technicalId]
        if (hash.isNullOrBlank())
            error("failed to retrieve method hash for item ${item.technicalId}; this shouldn't happen")
        return hash
    }
}
