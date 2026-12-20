package com.neo.browser.browser

import android.util.Log
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Gecko 内核本地广告拦截代理。
 *
 * GeckoView 的扩展 webRequest 阻塞拦截在引擎层不可用（AdGuard 等扩展只能观察、
 * 无法取消请求），因此改为：让 Gecko 的全部 HTTP/HTTPS 流量经过本进程内的一个
 * 127.0.0.1 代理（通过 Gecko 的 network.proxy.* pref 指向本代理），在代理处用
 * [AdBlocker] 的域名/关键词名单做拦截：
 *  - 普通 HTTP：解析绝对 URI，命中名单则返回 204 空响应，否则转发（强制
 *    Connection: close，避免解析响应分帧，保证稳健）。
 *  - HTTPS：处理 CONNECT，按目标域名命中名单则拒绝建立隧道（403），否则
 *    建立隧道并双向盲转字节（HTTPS 只能做到域名级拦截，URL 路径级需 MITM）。
 *
 * 代理失败（端口绑定失败等）时 [start] 返回 -1，调用方应跳过代理 pref 配置，
 * Gecko 退回直连（无拦截但可用）。
 */
object GeckoAdProxy {

    private const val TAG = "GeckoAdProxy"

    private val running = AtomicBoolean(false)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    var port: Int = -1
        private set

    /** 累计拦截次数（进程生命周期内）。 */
    val blockedCount = AtomicLong(0)

    /** 拦截回调（任意线程触发），由 UI 层注册以更新计数。 */
    @Volatile
    var blockedListener: ((String) -> Unit)? = null

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "NeoGeckoAdProxyConn").apply { isDaemon = true }
    }

    /**
     * 启动代理。成功返回监听端口（>0），失败返回 -1。
     * 重复调用幂等（已启动则直接返回当前端口）。
     */
    @Synchronized
    fun start(): Int {
        if (running.get()) return port
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("127.0.0.1", 0))
            serverSocket = ss
            port = ss.localPort
            running.set(true)
            val t = Thread({ acceptLoop() }, "NeoGeckoAdProxy").apply { isDaemon = true }
            t.start()
            Log.i(TAG, "Gecko ad proxy listening on 127.0.0.1:$port")
            port
        } catch (t: Throwable) {
            Log.w(TAG, "failed to start Gecko ad proxy", t)
            running.set(false)
            serverSocket = null
            port = -1
            -1
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = -1
    }

    private fun acceptLoop() {
        while (running.get()) {
            val ss = serverSocket ?: return
            val client = try {
                ss.accept()
            } catch (t: Throwable) {
                if (running.get()) Log.w(TAG, "accept error", t)
                continue
            }
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.tcpNoDelay = true
            client.soTimeout = 30_000
            val input = client.getInputStream()
            val output = client.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.trim().split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val target = parts[1]
            if (method == "CONNECT") {
                handleConnect(client, input, output, target)
            } else {
                handleHttp(client, input, output, method, target)
            }
        } catch (_: Throwable) {
            // 单个连接失败不影响其它连接
        } finally {
            runCatching { client.close() }
        }
    }

    /** HTTPS CONNECT 隧道：按域名拦截，否则盲转字节。 */
    private fun handleConnect(client: Socket, input: InputStream, output: OutputStream, target: String) {
        val host: String
        val port: Int
        val idx = target.lastIndexOf(':')
        if (idx > 0) {
            host = target.substring(0, idx)
            port = target.substring(idx + 1).toIntOrNull() ?: 443
        } else {
            host = target
            port = 443
        }
        // 读完 CONNECT 剩余头部（到空行）后丢弃
        while (true) {
            val l = readLine(input) ?: break
            if (l.isEmpty()) break
        }
        val testUrl = "https://$host/"
        if (AdBlocker.isAdUrl(testUrl)) {
            blockAndCount(testUrl)
            runCatching {
                output.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n".toByteArray())
                output.flush()
            }
            return
        }
        val origin = Socket()
        try {
            // 隧道不设超时：支持 keep-alive / WebSocket 等长连接，
            // 由 Gecko 自行关闭空闲连接（否则 30s 超时会掉线）。
            client.soTimeout = 0
            origin.connect(InetSocketAddress(host, port), 15_000)
            origin.tcpNoDelay = true
            runCatching {
                // Gecko 只认 200 作为 CONNECT 成功（201 会被拒绝，导致 TLS 握手不发起）
                output.write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray())
                output.flush()
            }
            // 双向盲转：一个方向结束后关闭两端，对端随之退出。
            // 注意：getInputStream()/getOutputStream() 必须在 runCatching 内——隧道拆除竞态时
            // 对端可能已关闭 socket，裸调会抛 SocketException 且本线程无兼底捕获导致 FATAL。
            val up = Thread({
                runCatching { relayTunnel(origin.getInputStream(), output) }
                runCatching { client.close() }
                runCatching { origin.close() }
            }, "NeoGeckoTunnelUp").apply { isDaemon = true }
            up.start()
            runCatching { relayTunnel(input, origin.getOutputStream()) }
            runCatching { client.close() }
            runCatching { origin.close() }
        } catch (t: Throwable) {
            Log.w(TAG, "CONNECT tunnel failed for $host:$port", t)
            runCatching { client.close() }
            runCatching { origin.close() }
        }
    }

    /** 普通 HTTP 代理请求：命中名单返回 204，否则转发（强制 Connection: close）。 */
    private fun handleHttp(client: Socket, input: InputStream, output: OutputStream, method: String, target: String) {
        val headers = mutableListOf<String>()
        while (true) {
            val l = readLine(input) ?: break
            if (l.isEmpty()) break
            headers.add(l)
        }
        val uri = runCatching { URI(target) }.getOrNull()
        val host = uri?.host
        if (host.isNullOrBlank()) {
            runCatching { output.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray()); output.flush() }
            return
        }
        val port = if (uri.port > 0) uri.port else 80
        val path = (uri.rawPath ?: "").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        val fullUrl = "http://$host" + (if (port != 80) ":$port" else "") + path

        // 读取请求体（Content-Length）
        var contentLength = 0
        for (h in headers) {
            if (h.startsWith("content-length:", ignoreCase = true)) {
                contentLength = h.substring(15).trim().toIntOrNull() ?: 0
                break
            }
        }
        val body = if (contentLength in 1..(4 shl 20)) {
            val buf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(buf, read, contentLength - read)
                if (n == -1) break
                read += n
            }
            if (read < contentLength) buf.copyOf(read) else buf
        } else ByteArray(0)

        if (AdBlocker.isAdUrl(fullUrl)) {
            blockAndCount(fullUrl)
            runCatching {
                // RFC 7230：204 响应不得携带 Content-Length
                output.write("HTTP/1.1 204 No Content\r\n\r\n".toByteArray())
                output.flush()
            }
            return
        }

        val origin = Socket()
        try {
            origin.connect(InetSocketAddress(host, port), 15_000)
            origin.tcpNoDelay = true
            origin.soTimeout = 30_000
            val originOut = origin.getOutputStream()
            val req = StringBuilder()
            req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
            val hostHeader = if (port != 80) "$host:$port" else host
            var hostAdded = false
            for (h in headers) {
                val lower = h.lowercase()
                when {
                    lower.startsWith("connection:") -> {} // 丢弃，统一自行追加
                    lower.startsWith("proxy-") -> {} // 丢弃代理专属头
                    lower.startsWith("host:") -> {
                        if (!hostAdded) {
                            req.append("Host: ").append(hostHeader).append("\r\n")
                            hostAdded = true
                        }
                    }

                    else -> req.append(h).append("\r\n")
                }
            }
            if (!hostAdded) req.append("Host: ").append(hostHeader).append("\r\n")
            req.append("Connection: close\r\n\r\n")
            originOut.write(req.toString().toByteArray(Charsets.ISO_8859_1))
            if (body.isNotEmpty()) originOut.write(body)
            originOut.flush()
            // Connection: close 保证源站响应完即关闭，直接盲转到底
            origin.getInputStream().copyTo(output)
            output.flush()
        } catch (t: Throwable) {
            Log.w(TAG, "HTTP proxy failed for $fullUrl", t)
        } finally {
            runCatching { origin.close() }
        }
    }

    /** 盲转一个方向的字节（一个方向结束即关闭两端，对端随之退出）。 */
    private fun relayTunnel(from: java.io.InputStream, to: java.io.OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (true) {
                val n = from.read(buf)
                if (n == -1) break
                to.write(buf, 0, n)
                to.flush()
            }
        } catch (_: Throwable) {
            // 连接断开/超时：静默结束该方向
        }
    }

    private fun blockAndCount(url: String) {
        blockedCount.incrementAndGet()
        Log.d(TAG, "blocked: $url")
        runCatching { blockedListener?.invoke(url) }
    }

    /** 逐行读取（到 \n 为止，去掉尾部 \r\n）。超长行视为协议错误返回 null。 */
    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder(128)
        var count = 0
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (++count > 65536) return null
            if (b == '\n'.code) return sb.toString().trimEnd('\r', '\n')
            sb.append(b.toChar())
        }
    }
}
