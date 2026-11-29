package dev.xferd.server

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import javax.net.ssl.SSLContext

/**
 * Embedded NanoHTTPD 2.3.1 server (SPEC §2).
 * Binds all interfaces (LAN server, SPEC §6: no port forwarding, no relay).
 */
open class XferdServer(
    private val appContext: Context,
    port: Int,
) : NanoHTTPD("0.0.0.0", port) {

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        return try {
            if (uri == "/api" || uri.startsWith("/api/")) {
                Api.serve(appContext, session)
            } else {
                Static.serve(appContext, session)
            }
        } catch (e: ResponseException) {
            jsonErr(e.status, e.message ?: "request failed").api()
        } catch (t: Throwable) {
            jsonErr(Status.INTERNAL_ERROR, t.message ?: "server error").api()
        }
    }
}

/**
 * Same app, served over TLS. Chrome/Edge block API+media fetches from
 * http://<private-ip> origins (Private/Local Network Access); a self-signed
 * HTTPS origin is classified secure so Chromium permits local-network
 * subresources and fetches.
 */
class SecureXferdServer(
    ctx: Context,
    port: Int,
    ssl: SSLContext,
) : XferdServer(ctx, port) {
    init {
        makeSecure(ssl.serverSocketFactory, null)
    }
}
