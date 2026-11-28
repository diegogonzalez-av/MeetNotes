package io.github.diegogonzalezav.meetnotes.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.data.str
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(message: String, val code: Int = 0) : IOException(message)

/**
 * Talks only to YOUR MeetNotes server (reached through Tailscale).
 * Blocking calls: use from a background thread.
 */
object Api {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.MINUTES)
        .writeTimeout(20, TimeUnit.MINUTES)   // long recordings on slow uplinks
        .build()

    private fun base(): String {
        val url = Prefs.serverUrl
        if (url.isBlank()) throw ApiException("Set your server address in Settings.")
        if (!url.startsWith("https://")) throw ApiException("The server address must start with https://")
        return url
    }

    fun ping(): JSONObject = exec(Request.Builder().url(base() + "/api/config").get().build())

    /** Returns the server job id. Retrying with the same clientId never creates a duplicate. */
    fun upload(file: File, mime: String, context: String, lang: String, clientId: String): Int {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("client_id", clientId)
            .addFormDataPart("context", context)
            .addFormDataPart("lang", lang)
            .addFormDataPart("file", file.name, file.asRequestBody(mime.toMediaType()))
            .build()
        val res = exec(Request.Builder().url(base() + "/api/upload").post(body).build())
        return res.getInt("id")
    }

    fun job(id: Int): JSONObject = exec(Request.Builder().url(base() + "/api/jobs/$id").get().build())

    fun retry(id: Int) {
        exec(Request.Builder().url(base() + "/api/jobs/$id/retry")
            .post(ByteArray(0).toRequestBody(null)).build())
    }

    /** Deleting something that's already gone counts as success. */
    fun delete(id: Int) {
        exec(Request.Builder().url(base() + "/api/jobs/$id").delete().build(), okIf404 = true)
    }

    private fun exec(req: Request, okIf404: Boolean = false): JSONObject {
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 404 && okIf404) return JSONObject()
            if (!r.isSuccessful) {
                val detail = runCatching { JSONObject(text).str("detail") }.getOrDefault("")
                throw ApiException(detail.ifBlank { "Server error ${r.code}" }, r.code)
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }
}

object Net {
    /** True when the phone has Wi-Fi (or Ethernet), even with the Tailscale VPN on top. */
    fun onWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)!!
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@any false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }
}
