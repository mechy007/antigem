package ai.antigem.data.workspace

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.util.UUID

/** A user-authored note card in the primary workspace. */
data class WorkspaceNote(
    val id: String,
    val title: String,
    val body: String,
    val updatedAt: Long
)

/**
 * Small, versioned workspace store. It deliberately uses app-private storage and AtomicFile:
 * a process death during a write must not leave a half-written workspace file.
 */
object WorkspaceStore {
    private const val TAG = "WorkspaceStore"
    private const val SCHEMA_VERSION = 1
    private const val MAX_TITLE_CHARS = 120
    private const val MAX_BODY_CHARS = 30_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _notes = MutableStateFlow<List<WorkspaceNote>>(emptyList())
    val notes: StateFlow<List<WorkspaceNote>> = _notes.asStateFlow()
    private val _ready = MutableStateFlow(false)
    private var atomicFile: AtomicFile? = null
    /** A malformed or future-version file is preserved; writes stay disabled until it can be read safely. */
    private var loadFailure: Exception? = null

    /** Safe to call repeatedly from Activity recreation or Compose. */
    @Synchronized
    fun initialize(context: Context) {
        if (atomicFile != null) return
        val directory = File(context.applicationContext.filesDir, "workspace").apply { mkdirs() }
        atomicFile = AtomicFile(File(directory, "default-workspace.json"))
        scope.launch { reload() }
    }

    private suspend fun awaitReady() {
        _ready.first { it }
    }

    private suspend fun reload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val file = atomicFile ?: return@withLock
                val root = try {
                    file.openRead().bufferedReader(StandardCharsets.UTF_8).use { JSONObject(it.readText()) }
                } catch (_: FileNotFoundException) {
                    // First launch: no workspace file exists yet.
                    null
                } catch (error: Exception) {
                    loadFailure = error
                    throw error
                }
                if (root != null) {
                    val version = root.optInt("schemaVersion", 0)
                    require(version in 1..SCHEMA_VERSION) { "Unsupported workspace schema: $version" }
                    val array = root.optJSONArray("notes") ?: JSONArray()
                    val loaded = buildList {
                        for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                            add(
                                WorkspaceNote(
                                    id = id,
                                    title = item.optString("title").take(MAX_TITLE_CHARS),
                                    body = item.optString("body").take(MAX_BODY_CHARS),
                                    updatedAt = item.optLong("updatedAt", 0L)
                                )
                            )
                        }
                    }
                    _notes.value = loaded.sortedByDescending { it.updatedAt }
                }
            } catch (error: Exception) {
                // Keep the original file intact for recovery; the user can still create new notes.
                Log.e(TAG, "Could not load workspace; preserving the file", error)
            } finally {
                _ready.value = true
            }
        }
    }

    suspend fun saveNote(id: String?, title: String, body: String): WorkspaceNote {
        awaitReady()
        val cleanTitle = title.trim().take(MAX_TITLE_CHARS).ifBlank { "Untitled note" }
        val cleanBody = body.take(MAX_BODY_CHARS)
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                val timestamp = System.currentTimeMillis()
                val note = WorkspaceNote(
                    id = id?.takeIf { key -> _notes.value.any { it.id == key } } ?: UUID.randomUUID().toString(),
                    title = cleanTitle,
                    body = cleanBody,
                    updatedAt = timestamp
                )
                val updated = (listOf(note) + _notes.value.filterNot { it.id == note.id })
                    .sortedByDescending { it.updatedAt }
                write(updated)
                _notes.value = updated
                note
            }
        }
    }

    suspend fun deleteNote(id: String) {
        awaitReady()
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val updated = _notes.value.filterNot { it.id == id }
                write(updated)
                _notes.value = updated
            }
        }
    }

    private fun write(notes: List<WorkspaceNote>) {
        val target = atomicFile ?: error("WorkspaceStore has not been initialized")
        loadFailure?.let { failure ->
            throw IllegalStateException("The existing workspace file could not be read; it was preserved and no changes were written.", failure)
        }
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("notes", JSONArray().apply {
                notes.forEach { note ->
                    put(
                        JSONObject()
                            .put("id", note.id)
                            .put("title", note.title)
                            .put("body", note.body)
                            .put("updatedAt", note.updatedAt)
                    )
                }
            })
        val stream = target.startWrite()
        try {
            stream.write(root.toString().toByteArray(StandardCharsets.UTF_8))
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
    }
}
