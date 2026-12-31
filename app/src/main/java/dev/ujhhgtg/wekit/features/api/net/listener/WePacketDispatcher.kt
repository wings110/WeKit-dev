package dev.ujhhgtg.wekit.features.api.net.listener

import android.os.Handler
import android.os.Looper
import androidx.core.os.postDelayed
import com.tencent.kinda.framework.module.impl.WXPCommReqResp
import dev.ujhhgtg.reflekt.reflekt
import dev.ujhhgtg.wekit.R
import dev.ujhhgtg.wekit.constants.Preferences
import dev.ujhhgtg.wekit.dexkit.abc.IResolveDex
import dev.ujhhgtg.wekit.dexkit.dsl.dexClass
import dev.ujhhgtg.wekit.features.api.core.WeMessageApi
import dev.ujhhgtg.wekit.features.api.net.WePacketManager
import dev.ujhhgtg.wekit.features.core.ApiFeature
import dev.ujhhgtg.wekit.features.core.FeatureCategoryIds
import dev.ujhhgtg.wekit.utils.WeLogger
import dev.ujhhgtg.wekit.utils.reflection.ClassLoaders
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

object WePacketDispatcher : ApiFeature(), IResolveDex {

    override val technicalId = "数据包拦截与篡改服务"
    override val nameRes = R.string.feature_we_packet_dispatcher_name
    override val categoryIds = listOf(FeatureCategoryIds.API)
    override val descriptionRes = R.string.feature_we_packet_dispatcher_description

    private const val TAG = "WePacketDispatcher"
    private const val DEDUP_WINDOW_MS = 500L
    private const val MAX_RECENT_REQUESTS = 10
    private val EMPTY_ARGS = emptyArray<Any?>()

    /**
     * Optional fast-path filters. Wire these from WePacketManager to avoid
     * Protobuf toByteArray() and Proxy.newProxyInstance() on unmatched CGIs.
     * When null, existing behavior is preserved (all packets inspected).
     */
    @Volatile
    var requestUriFilter: ((uri: String, cgiId: Int) -> Boolean)? = null

    @Volatile
    var responseUriFilter: ((uri: String, cgiId: Int) -> Boolean)? = null

    private val classOnGYNetEnd by dexClass {
        searchPackages("com.tencent.mm.network")
        matcher {
            methodCount(1)
            methods {
                add {
                    name = "onGYNetEnd"
                    paramCount = 6
                }
            }
        }
    }

    private val recentRequests = ConcurrentHashMap<String, Long>()
    private val getUriMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val getTypeMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val getReqObjMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val getRespObjMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val fieldACache = ConcurrentHashMap<Class<*>, Field>()
    private val noFieldAClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val fieldBCache = ConcurrentHashMap<Class<*>, Field>()
    private val noFieldBClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val toByteArrayMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val noToByteArrayClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val parseFromMethodCache = ConcurrentHashMap<Class<*>, Method>()
    private val setWxpRespDataMethodCache = ConcurrentHashMap<Class<*>, Method>()

    private fun invokeNoArgCached(
        cache: ConcurrentHashMap<Class<*>, Method>,
        target: Any,
        methodName: String,
    ): Any? {
        val method = cache.computeIfAbsent(target.javaClass) { clazz ->
            clazz.reflekt().firstMethod {
                name = methodName
                parameterCount = 0
                superclass()
            }.self.apply { isAccessible = true }
        }
        return method.invoke(target)
    }

    private fun getCachedField(
        cache: ConcurrentHashMap<Class<*>, Field>,
        missing: MutableSet<Class<*>>,
        target: Any,
        fieldName: String,
    ): Any? {
        val clazz = target.javaClass
        if (clazz in missing) return null
        val field = cache[clazz] ?: run {
            val found = clazz.reflekt().firstFieldOrNull {
                name = fieldName
                superclass()
            }?.self?.apply { isAccessible = true }
            if (found == null) {
                missing.add(clazz)
                return null
            }
            cache.putIfAbsent(clazz, found) ?: found
        }
        return field.get(target)
    }

    private fun invokeToByteArray(pbObj: Any): ByteArray? {
        val clazz = pbObj.javaClass
        if (clazz in noToByteArrayClasses) return null
        val method = toByteArrayMethodCache[clazz] ?: run {
            val found = clazz.reflekt().firstMethodOrNull {
                name = "toByteArray"
                parameterCount = 0
                superclass()
            }?.self?.apply { isAccessible = true }
            if (found == null) {
                noToByteArrayClasses.add(clazz)
                return null
            }
            toByteArrayMethodCache.putIfAbsent(clazz, found) ?: found
        }
        return method.invoke(pbObj) as? ByteArray
    }

    private fun invokeParseFrom(pbObj: Any, bytes: ByteArray) {
        val method = parseFromMethodCache.computeIfAbsent(pbObj.javaClass) { clazz ->
            clazz.reflekt().firstMethod {
                name = "parseFrom"
                parameters(ByteArray::class)
                superclass()
            }.self.apply { isAccessible = true }
        }
        method.invoke(pbObj, bytes)
    }

    private fun invokeSetWxpRespData(respV0: Any, bytes: ByteArray) {
        val method = setWxpRespDataMethodCache.computeIfAbsent(respV0.javaClass) { clazz ->
            clazz.reflekt().firstMethod {
                name = "setWXPRespData"
                parameters(ByteArray::class)
                superclass()
            }.self.apply { isAccessible = true }
        }
        method.invoke(respV0, bytes)
    }

    private fun evictExpiredOrOldest(currentTime: Long) {
        recentRequests.entries.removeIf { currentTime - it.value >= DEDUP_WINDOW_MS }
        while (recentRequests.size > MAX_RECENT_REQUESTS) {
            val oldest = recentRequests.entries.minByOrNull { it.value } ?: break
            recentRequests.remove(oldest.key, oldest.value)
        }
    }

    private fun tryTamperRequest(v0Var: Any, uri: String, cgiId: Int) {
        val reqWrapper = invokeNoArgCached(getReqObjMethodCache, v0Var, "getReqObj") ?: return
        val reqPbObj = getCachedField(fieldACache, noFieldAClasses, reqWrapper, "a") ?: return
        val reqBytes = try {
            invokeToByteArray(reqPbObj)
        } catch (e: InvocationTargetException) {
            // Some WeChat protobufs carry nullable nested fields; if serialization
            // blows up here, skip tamper and let the original request continue.
            if (e.cause is NullPointerException) {
                if (Preferences.verboseLog) {
                    WeLogger.w(
                        TAG,
                        "skip request tamper because toByteArray failed: ${reqPbObj.javaClass.name}",
                        e.cause ?: e
                    )
                }
                null
            } else {
                throw e
            }
        } ?: return

        // 构造唯一标识符（用长度+哈希避免高频大数组 contentToString 分配）
        val key =
            "$cgiId|$uri|${reqWrapper.javaClass.name}|${reqPbObj.javaClass.name}|${reqBytes.size}:${reqBytes.contentHashCode()}"

        val currentTime = System.currentTimeMillis()
        val lastTime = recentRequests[key]
        if (lastTime != null && currentTime - lastTime < DEDUP_WINDOW_MS) {
            // 仅跳过重复的请求篡改逻辑，不影响后续响应代理挂载
            if (Preferences.verboseLog) {
                WeLogger.d(TAG, "request tamper skipped (duplicate): $uri")
            }
            return
        }

        recentRequests[key] = currentTime
        if (recentRequests.size > MAX_RECENT_REQUESTS) {
            evictExpiredOrOldest(currentTime)
        }

        WePacketManager.handleRequestTamper(uri, cgiId, reqBytes)?.let { tampered ->
            invokeParseFrom(reqPbObj, tampered)
            WeLogger.i(TAG, "tampered request: $uri")
        }
    }

    override fun onEnable() {
        Handler(Looper.getMainLooper()).postDelayed(3000) {
            try {
                val netSceneBaseClass = WeMessageApi.classNetSceneBase.clazz
                val callbackInterface = classOnGYNetEnd.clazz

                netSceneBaseClass.reflekt().firstMethod { name = "dispatch" }.hookBefore {
                    if (!Preferences.verboseLog && !WePacketManager.hasInterceptors()) return@hookBefore
                    val v0Var = args[1] ?: return@hookBefore
                    val originalCallback = args[2] ?: return@hookBefore

                    // 有时 getUri / getType 返回 null 或异常类型
                    val uri = invokeNoArgCached(getUriMethodCache, v0Var, "getUri") as? String ?: "null"
                    val cgiId = invokeNoArgCached(getTypeMethodCache, v0Var, "getType") as? Int
                        ?: return@hookBefore

                    val reqFilter = requestUriFilter
                    val respFilter = responseUriFilter
                    val needReq = reqFilter == null || reqFilter(uri, cgiId)
                    val needResp = respFilter == null || respFilter(uri, cgiId)
                    if (!needReq && !needResp) return@hookBefore

                    if (needReq) {
                        try {
                            tryTamperRequest(v0Var, uri, cgiId)
                        } catch (_: NoSuchElementException) {
                            // ignored; toByteArray might not exist since a might be Integer
                        } catch (e: Exception) {
                            WeLogger.e(TAG, "failed to tamper request", e)
                        }
                    }

                    if (!needResp) return@hookBefore
                    if (Proxy.isProxyClass(originalCallback.javaClass)) return@hookBefore

                    args[2] = Proxy.newProxyInstance(
                        ClassLoaders.HOST,
                        arrayOf(callbackInterface)
                    ) { _, method, proxyArgs ->
                        when (method.name) {
                            "hashCode" -> return@newProxyInstance originalCallback.hashCode()
                            "toString" -> return@newProxyInstance originalCallback.toString()
                            "equals" -> return@newProxyInstance originalCallback == proxyArgs?.get(0)
                            "onGYNetEnd" -> {
                                runCatching {
                                    val respV0 = proxyArgs?.getOrNull(4) ?: v0Var

                                    // 处理 Kinda 框架的 WXPCommReqResp
                                    if (respV0 is WXPCommReqResp) {
                                        val originalRespBytes = respV0.wxpRespData
                                        if (originalRespBytes != null) {
                                            WePacketManager.handleResponseTamper(
                                                uri,
                                                cgiId,
                                                originalRespBytes
                                            )?.let { tampered ->
                                                invokeSetWxpRespData(respV0, tampered)
                                                WeLogger.i(
                                                    TAG,
                                                    "tampered response (WXP): $uri"
                                                )
                                            }
                                        }
                                    }
                                    // 处理标准混淆的 ICommReqResp 实现
                                    else {
                                        val respWrapper = getCachedField(fieldBCache, noFieldBClasses, respV0, "b")
                                            ?: runCatching {
                                                invokeNoArgCached(getRespObjMethodCache, respV0, "getRespObj")
                                            }.getOrNull()

                                        if (respWrapper != null) {
                                            val respPbObj = getCachedField(fieldACache, noFieldAClasses, respWrapper, "a")

                                            if (respPbObj != null) {
                                                runCatching {
                                                    val originalRespBytes = invokeToByteArray(respPbObj)
                                                        ?: return@runCatching
                                                    WePacketManager.handleResponseTamper(
                                                        uri,
                                                        cgiId,
                                                        originalRespBytes
                                                    )?.let { tampered ->
                                                        invokeParseFrom(respPbObj, tampered)
                                                        WeLogger.i(
                                                            TAG,
                                                            "tampered response (PB): $uri"
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }.onFailure { WeLogger.e(TAG, "failed to tamper inner logic", it) }
                            }
                        }

                        return@newProxyInstance method.invoke(
                            originalCallback,
                            *(proxyArgs ?: EMPTY_ARGS)
                        )
                    }
                }
            } catch (ex: IllegalStateException) {
                WeLogger.w(TAG, "exception occurred during entry", ex)
            }
        }
    }
}
