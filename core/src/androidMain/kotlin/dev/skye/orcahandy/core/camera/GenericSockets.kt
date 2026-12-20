package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.CameraSocketFactory
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Connections to cameras that are not Bambu printers: plain TCP, or TLS that
 * is checked like a web browser checks a site (system certificate authorities,
 * host name), unless the user said to accept this camera's own certificate.
 */
object GenericSockets {
    /** A plain TCP connection. The raw socket is reported at once so a hung connect can be aborted. */
    fun plain(host: String, port: Int, timeoutMs: Int, connectTimeoutMs: Int = timeoutMs): CameraSocketFactory = CameraSocketFactory { onSocket, onTcpConnected ->
        val socket = Socket()
        onSocket(socket)
        try {
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            onTcpConnected()
            socket.soTimeout = timeoutMs
            socket.tcpNoDelay = true
            socket
        } catch (error: Exception) {
            closeQuietly(socket)
            throw error
        }
    }

    /**
     * TLS. With [trustSelfSigned] any certificate is accepted and the host name
     * is not checked: the user chose that for this camera, which is the usual
     * case for a camera with its own certificate. Otherwise the system's trust
     * store and the host name decide.
     */
    fun tls(host: String, port: Int, timeoutMs: Int, trustSelfSigned: Boolean, connectTimeoutMs: Int = timeoutMs): CameraSocketFactory = CameraSocketFactory { onSocket, onTcpConnected ->
        val plain = Socket()
        onSocket(plain)
        try {
            plain.connect(InetSocketAddress(host, port), connectTimeoutMs)
            onTcpConnected()
            plain.soTimeout = timeoutMs
            plain.tcpNoDelay = true
            val socket = context(trustSelfSigned).socketFactory.createSocket(plain, host, port, true) as SSLSocket
            if (!trustSelfSigned) {
                socket.sslParameters = SSLParameters().apply { endpointIdentificationAlgorithm = "HTTPS" }
            }
            socket.startHandshake()
            socket
        } catch (error: Exception) {
            closeQuietly(plain)
            throw error
        }
    }

    /** A socket factory for [url]: TLS for rtsps:// and https://, plain otherwise. */
    fun forUrl(url: CameraUrl, timeoutMs: Int, trustSelfSigned: Boolean, connectTimeoutMs: Int = timeoutMs): CameraSocketFactory =
        if (url.isSecure) tls(url.host, url.effectivePort, timeoutMs, trustSelfSigned, connectTimeoutMs) else plain(url.host, url.effectivePort, timeoutMs, connectTimeoutMs)

    private fun context(trustSelfSigned: Boolean): SSLContext =
        if (!trustSelfSigned) {
            SSLContext.getDefault()
        } else {
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(AcceptAnyCertificate), SecureRandom()) }
        }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (ignored: IOException) {
            // Already failing.
        }
    }

    /** Only used when the user accepted a camera's own certificate (see [tls]). */
    private object AcceptAnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

/** RTSP and RTSPS clients for custom cameras. */
object CustomRtsp {
    /**
     * A client for [camera]. The address is sent without any user name or password;
     * those (typed in the fields or in the address) answer the camera's Basic or Digest challenge.
     * Throws [IllegalArgumentException] when the address is not a usable RTSP address.
     */
    fun client(
        camera: CustomCamera,
        listener: CameraListener,
        settings: RtspCameraClient.Settings = RtspCameraClient.Settings(),
    ): RtspCameraClient {
        require(camera.kind == CameraKind.RTSP) { "not an RTSP camera" }
        val url = (CameraUrl.parse(camera.url, CameraKind.RTSP) as? CameraUrl.Result.Ok)?.url
            ?: throw IllegalArgumentException("not a usable camera address")
        val user = camera.username.ifEmpty { url.username.orEmpty() }
        val password = if (camera.username.isNotEmpty()) camera.password else url.password ?: camera.password
        return RtspCameraClient(
            url = url.withoutUserInfo(),
            username = user,
            password = password,
            sockets = GenericSockets.forUrl(url, settings.controlTimeoutMs, camera.trustSelfSigned, settings.connectTimeoutMs),
            listener = listener,
            settings = settings,
        )
    }
}
