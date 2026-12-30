package io.github.akagiyui.easytier.engine

import io.github.akagiyui.easytier.model.Uplink
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Negotiates only with the selected loopback port. UDP ASSOCIATE allocates an endpoint on the proxy
 * and releases it when the control connection is closed. No CONNECT, DNS lookup or application
 * payload is sent to a remote target.
 */
internal fun inspectProxy(config: Uplink): String {
    config.validate()
    val addr = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), config.port)
    val credentials = config.user.isNotEmpty()
    val method = if (credentials) 2 else 0
    try {
        Socket().use { socket ->
            socket.connect(addr, 2500)
            socket.soTimeout = 2500
            val output = socket.getOutputStream()
            val input = DataInputStream(socket.getInputStream())
            output.write(byteArrayOf(5, 1, method.toByte()))
            if (input.readUnsignedByte() != 5) throw OperationFailed("此端口没有响应 SOCKS5 协议")
            if (input.readUnsignedByte() != method) throw OperationFailed("认证方式不兼容，请检查本机代理的登录设置")
            if (credentials) {
                val username = config.user.toByteArray()
                val password = config.password.toByteArray()
                output.write(
                    byteArrayOf(1, username.size.toByte()) +
                        username +
                        byteArrayOf(password.size.toByte()) +
                        password,
                )
                if (input.readUnsignedByte() != 1 || input.readUnsignedByte() != 0)
                    throw OperationFailed("本机 SOCKS5 身份验证失败")
            }
            output.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
            if (input.readUnsignedByte() != 5) throw OperationFailed("代理返回的 UDP 响应格式无效")
            if (input.readUnsignedByte() != 0) throw OperationFailed("SOCKS5 协商成功，但代理拒绝建立 UDP 关联")
            if (input.readUnsignedByte() != 0) throw OperationFailed("代理返回的 UDP 响应格式无效")
            val size =
                when (input.readUnsignedByte()) {
                    1 -> 4
                    3 -> input.readUnsignedByte()
                    4 -> 16
                    else -> 0
                }
            if (size == 0) throw OperationFailed("代理未返回 UDP 地址")
            input.readFully(ByteArray(size))
            if (input.readUnsignedShort() == 0) throw OperationFailed("代理未返回可用的 UDP 端口")
            return if (credentials) "SOCKS5 认证与 UDP 协商通过" else "SOCKS5 免密连接与 UDP 协商通过"
        }
    } catch (_: SocketTimeoutException) {
        throw OperationFailed("本机代理响应超时")
    } catch (_: EOFException) {
        throw OperationFailed("代理提前断开，请确认端口支持 SOCKS5 和 UDP")
    } catch (_: IOException) {
        throw OperationFailed("无法连接 127.0.0.1:${config.port}，请先启动代理应用")
    }
}
