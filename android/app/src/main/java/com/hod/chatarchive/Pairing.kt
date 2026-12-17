package com.hod.chatarchive

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.journeyapps.barcodescanner.CaptureActivity
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/** What the server's QR code says. [pin] is empty when the server's certificate is an ordinary one. */
class Pairing(val server: String, val pin: String, val code: String) {
    companion object {
        /** Null if this is some other QR code. */
        fun read(text: String): Pairing? {
            val uri = Uri.parse(text.trim())
            if (uri.scheme != "chatich" || uri.host != "pair" || uri.getQueryParameter("v") != "1") return null
            val server = uri.getQueryParameter("s")?.let(Api::normalize) ?: return null
            val pin = runCatching { Base64.decode(uri.getQueryParameter("f").orEmpty(), Base64.URL_SAFE) }.getOrNull()
                ?.joinToString("") { "%02x".format(it) } ?: return null
            val code = uri.getQueryParameter("c").orEmpty()
            if (code.isEmpty() || (pin.isNotEmpty() && pin.length != 64)) return null
            if (pin.isNotEmpty() && !server.startsWith("https://")) return null
            return Pairing(server, pin, code)
        }
    }
}

/**
 * Trust in exactly one certificate, by its SHA-256. A home server makes its own certificate, which no
 * authority vouches for; its fingerprint came to the phone in the QR code.
 */
@SuppressLint("CustomX509TrustManager") // stricter than the default, not looser
class Pinned private constructor(private val pin: String) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty() || !matches(chain[0])) throw CertificateException("not the paired server")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException()
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun matches(certificate: X509Certificate) =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) } == pin

    val sockets: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@Pinned), null) }.socketFactory

    /** The certificate names no address, since a home server's address can change. The fingerprint identifies it. */
    val names = HostnameVerifier { _, session ->
        runCatching { matches(session.peerCertificates[0] as X509Certificate) }.getOrDefault(false)
    }

    companion object {
        @Volatile private var last: Pinned? = null

        /** Null for an empty [pin]: then Android's usual checks apply. One object per pin, so connections are reused. */
        fun of(pin: String): Pinned? =
            if (pin.isEmpty()) null else last?.takeIf { it.pin == pin } ?: Pinned(pin).also { last = it }
    }
}

/** The camera screen, upright like the rest of the app. */
class ScanActivity : CaptureActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android draws the app behind the navigation bar, which would cover the instruction.
        val content = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }
}
