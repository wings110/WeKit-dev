package dev.ujhhgtg.wekit.features.api.net

import dev.ujhhgtg.wekit.constants.Preferences
import dev.ujhhgtg.wekit.features.api.net.abc.IWePacketInterceptor
import dev.ujhhgtg.wekit.features.api.net.listener.WePacketDispatcher
import dev.ujhhgtg.wekit.utils.WeLogger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

object WePacketManager {

    private class RouteMeta(
        val uris: Set<String>?,
        val cgiIds: Set<Int>?,
        val interceptRequest: Boolean,
        val interceptResponse: Boolean,
    ) {
        fun matches(uri: String, cgiId: Int): Boolean {
            if (uris != null && uri in uris) return true
            if (cgiIds != null && cgiId in cgiIds) return true
            return uris == null && cgiIds == null
        }
    }

    private val listeners = CopyOnWriteArrayList<IWePacketInterceptor>()
    private val routes = ConcurrentHashMap<IWePacketInterceptor, RouteMeta>()

    init {
        WePacketDispatcher.requestUriFilter = ::hasRequestInterceptor
        WePacketDispatcher.responseUriFilter = ::hasResponseInterceptor
    }

    fun addInterceptor(interceptor: IWePacketInterceptor): Boolean =
        listeners.addIfAbsent(interceptor)

    /**
     * Optional route-scoped registration to skip Protobuf serialization and dynamic proxies
     * for unrelated WeChat CGI packets.
     */
    fun addInterceptor(
        interceptor: IWePacketInterceptor,
        uris: Set<String>? = null,
        cgiIds: Set<Int>? = null,
        interceptRequest: Boolean = true,
        interceptResponse: Boolean = true,
    ): Boolean {
        routes[interceptor] = RouteMeta(uris, cgiIds, interceptRequest, interceptResponse)
        return listeners.addIfAbsent(interceptor)
    }

    fun removeInterceptor(interceptor: IWePacketInterceptor): Boolean {
        routes.remove(interceptor)
        return listeners.remove(interceptor)
    }

    fun hasInterceptors(): Boolean = listeners.isNotEmpty()

    fun hasRequestInterceptor(uri: String, cgiId: Int): Boolean {
        if (Preferences.verboseLog) return true
        for (listener in listeners) {
            val meta = routes[listener] ?: return true
            if (meta.interceptRequest && meta.matches(uri, cgiId)) return true
        }
        return false
    }

    fun hasResponseInterceptor(uri: String, cgiId: Int): Boolean {
        if (Preferences.verboseLog) return true
        for (listener in listeners) {
            val meta = routes[listener] ?: return true
            if (meta.interceptResponse && meta.matches(uri, cgiId)) return true
        }
        return false
    }

    fun handleRequestTamper(uri: String, cgiId: Int, reqBytes: ByteArray): ByteArray? {
        if (Preferences.verboseLog) {
            val data = WeProtoData.fromBytes(reqBytes)
            WeLogger.logChunkedI(
                "WePacketInterceptor.Request",
                "Request: $uri, CGI=$cgiId, LEN=${reqBytes.size}, Data=${data.toJsonObject()}, Stack=${WeLogger.currentStackTrace}"
            )
        }
        if (listeners.isEmpty()) return null

        for (listener in listeners) {
            val meta = routes[listener]
            if (meta != null && (!meta.interceptRequest || !meta.matches(uri, cgiId))) continue
            val tampered = listener.onRequest(uri, cgiId, reqBytes)
            if (tampered != null) return tampered
        }
        return null
    }

    fun handleResponseTamper(uri: String, cgiId: Int, respBytes: ByteArray): ByteArray? {
        if (Preferences.verboseLog) {
            val data = WeProtoData.fromBytes(respBytes)
            WeLogger.logChunkedI(
                "WePacketInterceptor.Response",
                "Response: $uri, CGI=$cgiId, LEN=${respBytes.size}, Data=${data.toJsonObject()}"
            )
        }
        if (listeners.isEmpty()) return null

        for (listener in listeners) {
            val meta = routes[listener]
            if (meta != null && (!meta.interceptResponse || !meta.matches(uri, cgiId))) continue
            val tampered = listener.onResponse(uri, cgiId, respBytes)
            if (tampered != null) return tampered
        }
        return null
    }
}
