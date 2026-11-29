package io.github.diegogonzalezav.meetnotes.data

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Status { RECORDING, WAITING_UPLOAD, UPLOADING, PROCESSING, READY, FAILED }

/** One meeting, stored as meta.json in its own folder (see MeetingStore). */
data class Meeting(
    val id: String,
    val createdAt: Long,
    val status: Status,
    val durationMs: Long = 0,
    val context: String = "",
    val lang: String = "auto",          // auto | en | es
    val audioFile: String? = null,      // file name inside the meeting folder
    val audioBytes: Long = 0,
    val audioDeleted: Boolean = false,
    val uploadRound: Int = 0,           // bumps on "try again" so the server makes a new job
    val serverJobId: Int? = null,
    val serverDeleted: Boolean = false, // results removed from the server after download
    val stage: String = "",
    val title: String = "",
    val language: String = "",
    val error: String = "",
    val readyAt: Long = 0,
    val holdUntil: Long = 0,            // don't upload before this (time to add context)
) {
    val clientId: String get() = "$id-$uploadRound"

    fun displayTitle(): String =
        title.ifBlank { "Recording " + SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(createdAt)) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("createdAt", createdAt); put("status", status.name)
        put("durationMs", durationMs); put("context", context); put("lang", lang)
        put("audioFile", audioFile ?: JSONObject.NULL); put("audioBytes", audioBytes)
        put("audioDeleted", audioDeleted); put("uploadRound", uploadRound)
        put("serverJobId", serverJobId ?: JSONObject.NULL); put("serverDeleted", serverDeleted)
        put("stage", stage); put("title", title); put("language", language)
        put("error", error); put("readyAt", readyAt); put("holdUntil", holdUntil)
    }

    companion object {
        fun fromJson(o: JSONObject) = Meeting(
            id = o.getString("id"),
            createdAt = o.getLong("createdAt"),
            status = runCatching { Status.valueOf(o.getString("status")) }.getOrDefault(Status.FAILED),
            durationMs = o.optLong("durationMs"),
            context = o.str("context"),
            lang = o.str("lang").ifBlank { "auto" },
            audioFile = o.str("audioFile").ifBlank { null },
            audioBytes = o.optLong("audioBytes"),
            audioDeleted = o.optBoolean("audioDeleted"),
            uploadRound = o.optInt("uploadRound"),
            serverJobId = if (o.isNull("serverJobId")) null else o.optInt("serverJobId"),
            serverDeleted = o.optBoolean("serverDeleted"),
            stage = o.str("stage"),
            title = o.str("title"),
            language = o.str("language"),
            error = o.str("error"),
            readyAt = o.optLong("readyAt"),
            holdUntil = o.optLong("holdUntil"),
        )
    }
}

/** optString() turns JSON null into the text "null"; this doesn't. */
fun JSONObject.str(name: String): String = if (isNull(name)) "" else optString(name)
