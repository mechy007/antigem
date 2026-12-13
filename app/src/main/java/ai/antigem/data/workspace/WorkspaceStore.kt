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
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

/** A user-authored note card in the primary workspace. */
data class WorkspaceNote(
    val id: String,
    val title: String,
    val body: String,
    val updatedAt: Long
)

/** Position of a user-movable card on the project canvas, stored in density-independent units. */
data class WorkspaceCanvasPosition(
    val id: String,
    val x: Int,
    val y: Int
)

/**
 * Small, versioned workspace store. It deliberately uses app-private storage and AtomicFile:
 * a process death during a write must not leave a half-written workspace file.
 */
object WorkspaceStore {
    private const val TAG = "WorkspaceStore"
    private const val SCHEMA_VERSION = 2
    private const val MAX_TITLE_CHARS = 120
    private const val MAX_BODY_CHARS = 30_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _notes = MutableStateFlow<List<WorkspaceNote>>(emptyList())
    val notes: StateFlow<List<WorkspaceNote>> = _notes.asStateFlow()
    private val _canvasPositions = MutableStateFlow<Map<String, WorkspaceCanvasPosition>>(emptyMap())
    val canvasPositions: StateFlow<Map<String, WorkspaceCanvasPosition>> = _canvasPositions.asStateFlow()
    private val _ready = MutableStateFlow(false)
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()
    private var atomicFile: AtomicFile? = null
    private var workspaceBaseFile: File? = null

    /** A malformed, unreadable, or future-version file is preserved; writes remain disabled. */
    private var loadFailure: Exception? = null

    /** Safe to call repeatedly from Activity recreation or Compose. */
    @Synchronized
    fun initialize(context: Context): Exception? {
        if (atomicFile != null) return null
        loadFailure?.let { return it }
        return try {
            val directory = File(context.applicationContext.filesDir, "workspace").apply {
                if (!exists() && !mkdirs() && !isDirectory) {
                    throw IOException("Could not create the workspace directory.")
                }
            }
            val baseFile = File(directory, "default-workspace.json")
            workspaceBaseFile = baseFile
            atomicFile = AtomicFile(baseFile)
            scope.launch { reload() }
            null
        } catch (error: Exception) {
            loadFailure = error
            _loadError.value = error.message ?: "Workspace storage could not be initialized."
            _ready.value = true
            Log.e(TAG, "Could not initialize workspace storage; writes are disabled", error)
            error
        }
    }

    private suspend fun awaitReady() {
        _ready.first { it }
    }

    private fun requiredString(item: JSONObject, key: String): String {
        require(item.has(key) && !item.isNull(key)) { "Workspace field '$key' is missing." }
        return item.get(key) as? String
            ?: throw IllegalArgumentException("Workspace field '$key' must be text.")
    }

    private fun requiredInteger(item: JSONObject, key: String): Long {
        require(item.has(key) && !item.isNull(key)) { "Workspace field '$key' is missing." }
        val raw = item.get(key)
        require(raw is Number) { "Workspace field '$key' must be a number." }
        val value = raw.toDouble()
        require(value.isFinite() && value % 1.0 == 0.0 && value >= Long.MIN_VALUE.toDouble() && value <= Long.MAX_VALUE.toDouble()) {
            "Workspace field '$key' must be an integer."
        }
        return value.toLong()
    }

    private suspend fun reload() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val file = atomicFile ?: return@withLock
                val baseFile = workspaceBaseFile ?: return@withLock
                // AtomicFile may have a recoverable .bak after an interrupted write.
                val hasExistingSnapshot = baseFile.exists() || File(baseFile.path + ".bak").exists()
                val root = if (hasExistingSnapshot) {
                    file.openRead().bufferedReader(StandardCharsets.UTF_8).use { JSONObject(it.readText()) }
                } else {
                    null
                }
                if (root != null) {
                    val rawVersion = root.opt("schemaVersion")
                    require(rawVersion is Number) { "Workspace schemaVersion must be an integer." }
                    val versionValue = rawVersion.toDouble()
                    require(versionValue.isFinite() && versionValue % 1.0 == 0.0) {
                        "Workspace schemaVersion must be an integer."
                    }
                    require(versionValue >= 1.0 && versionValue <= SCHEMA_VERSION.toDouble()) {
                        "Unsupported workspace schema: $versionValue"
                    }
                    val version = versionValue.toInt()

                    // Required fields must be valid. Missing canvasCards remains valid for v1 snapshots.
                    val rawNotes = root.opt("notes")
                    val array = rawNotes as? JSONArray
                        ?: throw IllegalArgumentException("Workspace notes must be an array.")
                    val cards = when {
                        !root.has("canvasCards") -> JSONArray()
                        root.isNull("canvasCards") -> throw IllegalArgumentException("Workspace canvasCards must be an array.")
                        root.opt("canvasCards") is JSONArray -> root.getJSONArray("canvasCards")
                        else -> throw IllegalArgumentException("Workspace canvasCards must be an array.")
                    }

                    val loadedPositions = buildMap {
                        for (index in 0 until cards.length()) {
                            val item = cards.opt(index) as? JSONObject
                                ?: throw IllegalArgumentException("Workspace canvas card at index $index is malformed.")
                            val id = requiredString(item, "id")
                            require(id.isNotBlank()) { "Workspace canvas card at index $index has an empty id." }
                            val x = requiredInteger(item, "x")
                            val y = requiredInteger(item, "y")
                            require(x in 0..2_000L && y in 0..3_000L) {
                                "Workspace canvas card '$id' has an out-of-range position."
                            }
                            put(id, WorkspaceCanvasPosition(id = id, x = x.toInt(), y = y.toInt()))
                        }
                    }
                    val loaded = buildList {
                        for (index in 0 until array.length()) {
                            val item = array.opt(index) as? JSONObject
                                ?: throw IllegalArgumentException("Workspace note at index $index is malformed.")
                            val id = requiredString(item, "id")
                            require(id.isNotBlank()) { "Workspace note at index $index has an empty id." }
                            val title = requiredString(item, "title")
                            val body = requiredString(item, "body")
                            val updatedAt = if (item.has("updatedAt") && !item.isNull("updatedAt")) {
                                requiredInteger(item, "updatedAt")
                            } else {
                                0L
                            }
                            add(
                                WorkspaceNote(
                                    id = id,
                                    title = title.take(MAX_TITLE_CHARS),
                                    body = body.take(MAX_BODY_CHARS),
                                    updatedAt = updatedAt
                                )
                            )
                        }
                    }
                    require(loaded.map { it.id }.toSet().size == loaded.size) {
                        "Workspace snapshot contains duplicate note IDs."
                    }
                    require(loadedPositions.size == cards.length()) {
                        "Workspace snapshot contains duplicate canvas card IDs."
                    }
                    _notes.value = loaded.sortedByDescending { it.updatedAt }
                    _canvasPositions.value = loadedPositions
                    _loadError.value = null
                }
            } catch (error: Exception) {
                // Never turn an unreadable/malformed snapshot into an empty state that can be overwritten.
                loadFailure = error
                _loadError.value = error.message ?: "The saved workspace could not be restored. The file was preserved and writes are disabled."
                Log.e(TAG, "Could not load workspace; preserving the file and disabling writes", error)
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
                write(updated, _canvasPositions.value)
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
                write(updated, _canvasPositions.value)
                _notes.value = updated
            }
        }
    }

    suspend fun saveCanvasPosition(position: WorkspaceCanvasPosition) {
        awaitReady()
        val safe = position.copy(
            x = position.x.coerceIn(0, 2_000),
            y = position.y.coerceIn(0, 3_000)
        )
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val updated = _canvasPositions.value + (safe.id to safe)
                write(_notes.value, updated)
                _canvasPositions.value = updated
            }
        }
    }

    private fun write(notes: List<WorkspaceNote>, positions: Map<String, WorkspaceCanvasPosition>) {
        val target = atomicFile ?: error("WorkspaceStore has not been initialized")
        val baseFile = workspaceBaseFile ?: error("WorkspaceStore has not been initialized")
        loadFailure?.let { failure ->
            throw IllegalStateException(
                "The existing workspace file could not be read; it was preserved and no changes were written.",
                failure
            )
        }
        val bytes = JSONObject()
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
            .put("canvasCards", JSONArray().apply {
                positions.values.forEach { position ->
                    put(
                        JSONObject()
                            .put("id", position.id)
                            .put("x", position.x)
                            .put("y", position.y)
                    )
                }
            })
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val stream = target.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
        } catch (error: Exception) {
            runCatching { target.failWrite(stream) }
            throw error
        }

        // finishWrite can log a failed rename without throwing. Verify the committed bytes
        // before publishing new StateFlow values or closing the editor.
        try {
            target.finishWrite(stream)
        } catch (error: Exception) {
            runCatching { target.failWrite(stream) }
            throw error
        }
        val committed = try {
            target.openRead().use { it.readBytes() }
        } catch (error: Exception) {
            throw IOException("Workspace write could not be confirmed.", error)
        }
        if (!committed.contentEquals(bytes)) {
            throw IOException("Workspace write was not committed; the previous snapshot was retained.")
        }
    }
}