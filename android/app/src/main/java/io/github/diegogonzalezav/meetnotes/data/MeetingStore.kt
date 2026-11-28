package io.github.diegogonzalezav.meetnotes.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Everything lives in the app's private storage, one folder per meeting:
 *   meetings/<id>/meta.json, audio.ogg (or .m4a), summary.md, transcript.txt
 * Other apps can't read it, and it's excluded from cloud backups.
 */
object MeetingStore {
    private lateinit var root: File
    private val lock = Any()
    private val _meetings = MutableStateFlow<List<Meeting>>(emptyList())
    val meetings: StateFlow<List<Meeting>> = _meetings

    fun init(context: Context) {
        root = File(context.filesDir, "meetings").apply { mkdirs() }
        synchronized(lock) { reloadLocked() }
    }

    fun dir(id: String) = File(root, id)
    fun summaryFile(id: String) = File(dir(id), "summary.md")
    fun transcriptFile(id: String) = File(dir(id), "transcript.txt")

    fun audio(m: Meeting): File? =
        m.audioFile?.let { File(dir(m.id), it) }?.takeIf { it.exists() && !m.audioDeleted }

    fun get(id: String): Meeting? = synchronized(lock) { read(id) }

    fun save(m: Meeting) = synchronized(lock) {
        val d = dir(m.id).apply { mkdirs() }
        val tmp = File(d, "meta.json.tmp")
        tmp.writeText(m.toJson().toString())
        val target = File(d, "meta.json")
        if (!tmp.renameTo(target)) {
            target.writeText(m.toJson().toString())
            tmp.delete()
        }
        reloadLocked()
    }

    /** Read-modify-write under one lock, so workers and the UI never clobber each other. */
    fun update(id: String, change: (Meeting) -> Meeting): Meeting? = synchronized(lock) {
        val current = read(id) ?: return null
        val next = change(current)
        save(next)
        next
    }

    fun delete(id: String) = synchronized(lock) {
        dir(id).deleteRecursively()
        reloadLocked()
    }

    private fun read(id: String): Meeting? = runCatching {
        Meeting.fromJson(JSONObject(File(dir(id), "meta.json").readText()))
    }.getOrNull()

    private fun reloadLocked() {
        _meetings.value = (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { read(it.name) }
            .sortedByDescending { it.createdAt }
    }
}
