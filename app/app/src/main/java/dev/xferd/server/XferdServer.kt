package dev.xferd.server

import android.content.Context
import fi.iki.elonen.NanoHTTPD

/**
 * Embedded NanoHTTPD 2.3.1 server (SPEC §2).
 * Binds all interfaces (LAN server, SPEC §6: no port forwarding, no relay).
 */
class XferdServer(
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
