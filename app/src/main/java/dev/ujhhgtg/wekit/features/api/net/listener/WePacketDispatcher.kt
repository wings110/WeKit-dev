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
import dev.ujhhgtg.wekit.features.api.net.WePacketHelper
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

    override fun onEnable() {
        Handler(Looper.getMainLooper()).postDelayed(3000) {
            try {
                val netSceneBaseClass = WeMessageApi.classNetSceneBase.clazz
                val callbackInterface = classOnGYNetEnd.clazz

                netSceneBaseClass.reflekt().firstMethod { name = "dispatch" }.hookBefore {
                    if (!Preferences.verboseLog && !WePacketManager.hasInterceptors()) return@hookBefore
                    val v0Var = args[1] ?: return@hookBefore
                    val originalCallback = args[2] ?: return@hookBefore

                    // 有时 getUri 返回 null
                    val uri = invokeNoArgCached(getUriMethodCache, v0Var, "getUri") as? String ?: "null"
                    val cgiId = invokeNoArgCached(getTypeMethodCache, v0Var, "getType") as Int

                    try {
                        val reqWrapper = invokeNoArgCached(getReqObjMethodCache, v0Var, "getReqObj")!!
                        val reqPbObj = getCachedField(fieldACache, noFieldAClasses, reqWrapper, "a")
                            ?: return@hookBefore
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
                        } ?: return@hookBefore

                        // 构造唯一标识符（用长度+哈希避免高频大数组 contentToString 分配）
                        val key =
                            "$cgiId|$uri|${reqWrapper.javaClass.name}|${reqPbObj.javaClass.name}|${reqBytes.size}:${reqBytes.contentHashCode()}"

                        // 检查是否在缓存中且时间间隔小于500毫秒
                        val currentTime = System.currentTimeMillis()
                        val lastTime = recentRequests[key]
                        if (lastTime != null && currentTime - lastTime < 500) {
                            // 直接返回，不执行任何请求处理
                            WeLogger.d(TAG, "request skipped (duplicate): $uri")
                            return@hookBefore
                        }

                        // 更新缓存
                        recentRequests[key] = currentTime
                        // 限制缓存大小为10条
                        if (recentRequests.size > 10) {
                            // 移除最旧的条目
                            val oldestEntry = recentRequests.entries.firstOrNull()
                            oldestEntry?.let {
                                recentRequests.remove(it.key)
                            }
                        }

                        WePacketManager.handleRequestTamper(uri, cgiId, reqBytes)?.let { tampered ->
                            invokeParseFrom(reqPbObj, tampered)
                            WeLogger.i(TAG, "tampered request: $uri")
                        }
                    } catch (_: NoSuchElementException) {
                        // ignored; toByteArray might not exist since a might be Integer
                    } catch (e: Exception) {
                        WeLogger.e(TAG, "failed to tamper request", e)
                    }

                    if (Proxy.isProxyClass(originalCallback.javaClass)) return@hookBefore

                    args[2] = Proxy.newProxyInstance(
                        ClassLoaders.HOST,
                        arrayOf(callbackInterface)
                    ) { _, method, args ->
                        when (method.name) {
                            "hashCode" -> return@newProxyInstance originalCallback.hashCode()
                            "toString" -> return@newProxyInstance originalCallback.toString()
                            "equals" -> return@newProxyInstance originalCallback == args?.get(0)
                            "onGYNetEnd" -> {
                                runCatching {
                                    val respV0 = args!![4] ?: v0Var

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
                            *(args ?: emptyArray())
                        )
                    }
                }
            } catch (ex: IllegalStateException) {
                WeLogger.w(TAG, "exception occurred during entry", ex)
            }
        }
    }
}
