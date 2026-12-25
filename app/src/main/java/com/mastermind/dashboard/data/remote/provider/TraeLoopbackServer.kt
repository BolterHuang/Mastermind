package com.mastermind.dashboard.data.remote.provider

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Trae OAuth 本地回环回调服务器：绑定 127.0.0.1 随机端口，
 * 供系统浏览器完成 OAuth 后跳回 http://127.0.0.1:<port>/authorize?... 直接交回 App。
 * 纯 JVM 实现（仅监听本机回环地址，不对外网开放）。
 */
class TraeLoopbackServer {
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var closed = false
    private val callbackDelivered = AtomicBoolean(false)

    val port: Int get() = serverSocket?.localPort ?: 0
    val callbackUrl: String get() = "http://127.0.0.1:$port/authorize"

    fun start(onCallback: (String) -> Unit): String {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        val t = Thread {
            while (!closed) {
                val socket = try {
                    ss.accept()
                } catch (e: Exception) {
                    if (closed) break else continue
                }
                runCatching { handleSocket(socket, onCallback) }
            }
        }
        t.name = "trae-oauth-loopback"
        t.isDaemon = true
        t.start()
        return callbackUrl
    }

    private fun handleSocket(socket: Socket, onCallback: (String) -> Unit) {
        socket.soTimeout = 8_000
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))
            val requestLine = reader.readLine() ?: return
            // 读完请求头，避免浏览器因未读完请求而 RST
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }
            val parts = requestLine.split(" ")
            val rawPath = parts.getOrElse(1) { "/" }
            val fullUrl = "http://127.0.0.1:${port}${rawPath}"

            val isCallback = rawPath.startsWith("/authorize") ||
                rawPath.contains("userJwt=") || rawPath.contains("authCode") || rawPath.contains("code=")
            if (isCallback && callbackDelivered.compareAndSet(false, true)) {
                writeHtml(socket, 200, "授权回调已接收", "已收到 Trae 登录信息，正在返回 Mastermind 完成凭据验证。<br>请稍候或手动切换回 App 查看结果。")
                onCallback(fullUrl)
            } else {
                val note = if (isCallback) "本次登录已收到回调，请勿重复提交" else "此端口仅用于 Mastermind Trae 授权回调"
                writeHtml(socket, 200, "Mastermind", note)
            }
        } catch (_: Exception) {
            // 忽略单个连接的读取异常
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun writeHtml(socket: Socket, status: Int, title: String, message: String) {
        val html = """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$title</title>
            <style>
            body{font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;background:#f4f5f7;color:#1c1d1f;display:flex;align-items:center;justify-content:center;min-height:88vh;margin:0;padding:20px}
            .card{background:#fff;border-radius:20px;padding:32px 26px;max-width:380px;box-shadow:0 4px 20px rgba(0,0,0,.06);text-align:center}
            .ok{width:56px;height:56px;border-radius:50%;background:#2b96f3;color:#fff;font-size:30px;line-height:56px;margin:0 auto 18px}
            h2{font-size:19px;margin:0 0 12px}p{font-size:14px;color:#5a6e86;line-height:1.7;margin:0}
            @media(prefers-color-scheme:dark){body{background:#121316;color:#e8eaed}.card{background:#1e2026}p{color:#9aa3b2}}
            </style>
            </head>
            <body><div class="card"><div class="ok">✓</div><h2>$title</h2><p>$message</p></div></body></html>
        """.trimIndent()
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $status OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(header.toByteArray(StandardCharsets.US_ASCII))
        socket.getOutputStream().write(bytes)
        socket.getOutputStream().flush()
    }

    fun stop() {
        closed = true
        runCatching { serverSocket?.close() }
        serverSocket = null
    }
}
