package ai.antigem.data.teams.store

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.TeamJson
import ai.antigem.data.teams.project.ProjectRun
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import ai.antigem.domain.model.AgentKind
import java.io.File

/**
 * `teams.db`: everything of Teams that changes often or must survive a killed app in one piece (chats, letters,
 * sessions, tasks, life log, signals, growth, needs, routines, activity, usage). Schema: docs/teams/10-storage-and-tools.md.
 * Android's own SQLite, no extra library. The file lives in `~/.antigem/teams/` next to the Markdown files.
 */
class TeamsDb(context: Context, file: File) : SQLiteOpenHelper(context, file.absolutePath, null, VERSION) {
    private val transactionDepth = ThreadLocal.withInitial { 0 }
    private val transactionRollbackOnly = ThreadLocal.withInitial { false }

    data class UsageOverview(
        val turns: Long = 0,
        val providerReportedTurns: Long = 0,
        val estimatedTurns: Long = 0,
        val mixedTurns: Long = 0,
        val unknownTurns: Long = 0,
        val inputTokens: Long = 0,
        val outputTokens: Long = 0,
        val cachedTokens: Long = 0,
        val totalTokens: Long = 0,
        val costUsd: Double? = null,
        val apiCalls: Long = 0
    )

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        SCHEMA_V1.forEach { db.execSQL(it) }
        onUpgrade(db, 1, VERSION)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2: life lines know the session they were written in ("since you were last here" leaves its own out)
        if (oldVersion < 2) db.execSQL("ALTER TABLE life ADD COLUMN sessionId TEXT")
        // v3: chats remember what the user read and who is held; lines know the user message (round) they answer
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE chats ADD COLUMN lastReadSeq INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE chats ADD COLUMN holds TEXT")
            db.execSQL("ALTER TABLE lines ADD COLUMN round INTEGER")
        }
        // v4: tasks know their card, where the report goes, a progress note and the user's words that started the tree
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN requesterSession TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN cardChat TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN cardSeq INTEGER")
            db.execSQL("ALTER TABLE tasks ADD COLUMN note TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN userWords TEXT")
        }
        // v5: growth (docs/teams/05-growth.md): what the user / a member last saw, and lookups by member
        if (oldVersion < 5) {
            db.execSQL("CREATE TABLE seen (key TEXT PRIMARY KEY, value INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX signals_member ON signals(memberId, id)")
            db.execSQL("CREATE INDEX signals_line ON signals(lineSeq)")
            db.execSQL("CREATE INDEX growth_member ON growth(memberId, id)")
        }
        // v6: tasks keep their questions and answers and know their routine; routines have a title (Phase 6)
        if (oldVersion < 6) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN qa TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN routineId TEXT")
            db.execSQL("ALTER TABLE routines ADD COLUMN title TEXT")
            db.execSQL("ALTER TABLE routines ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
        }
        // v7: provider/model/source and richer token details; prior rows stay valid as unknown usage.
        if (oldVersion < 7) {
            db.execSQL("ALTER TABLE usage ADD COLUMN providerId TEXT")
            db.execSQL("ALTER TABLE usage ADD COLUMN modelId TEXT")
            db.execSQL("ALTER TABLE usage ADD COLUMN usageSource TEXT NOT NULL DEFAULT 'unknown'")
            db.execSQL("ALTER TABLE usage ADD COLUMN tokensCacheCreation INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE usage ADD COLUMN tokensReasoning INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE usage ADD COLUMN tokensTotal INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE usage ADD COLUMN apiCalls INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX usage_at ON usage(at)")
            db.execSQL("CREATE INDEX usage_provider_model ON usage(providerId, modelId, at)")
        }
        // v8: project-run snapshots and task assignment/category provenance. Existing tasks remain non-project tasks.
        if (oldVersion < 8) {
            db.execSQL("ALTER TABLE tasks ADD COLUMN projectRunId TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN primaryCategory TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN secondaryCategories TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE tasks ADD COLUMN customCategoryName TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN assignmentMode TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN assignmentLocked INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tasks ADD COLUMN fallbackAllowed INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tasks ADD COLUMN assignmentSource TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN assignmentReason TEXT")
            db.execSQL("ALTER TABLE tasks ADD COLUMN assignmentUpdatedAt INTEGER")
            db.execSQL("CREATE INDEX tasks_project_run ON tasks(projectRunId, updatedAt)")
            db.execSQL("CREATE TABLE project_runs (id TEXT PRIMARY KEY, snapshot TEXT NOT NULL, status TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX project_runs_status ON project_runs(status, updatedAt)")
        }
        // v9: remember provider-enforced read-only planner/reviewer sessions so the chat-screen setup hook cannot add worker tools.
        if (oldVersion < 9) {
            db.execSQL("ALTER TABLE sessions ADD COLUMN readOnlyRole TEXT")
        }
        // v10: attribute every Teams turn to its project run/task when applicable; legacy rows remain unassigned.
        if (oldVersion < 10) {
            db.execSQL("ALTER TABLE usage ADD COLUMN projectRunId TEXT")
            db.execSQL("ALTER TABLE usage ADD COLUMN taskId TEXT")
            db.execSQL("CREATE INDEX usage_project_run ON usage(projectRunId, at)")
        }
    }

    // ------------------------------------------------------------------ sessions

    fun putSession(s: TeamSession) {
        writableDatabase.insertWithOnConflict("sessions", null, ContentValues().apply {
            put("id", s.id); put("memberId", s.memberId); put("agent", s.agent.name); put("nativeChatId", s.nativeChatId)
            put("place", s.place); put("chatId", s.chatId); put("taskId", s.taskId); put("title", s.title)
            put("listed", if (s.listed) 1 else 0); put("setupHash", s.setupHash); put("contextTokens", s.contextTokens)
            put("lastLifeSeq", s.lastLifeSeq); put("freshFrom", s.freshFrom); put("freshCount", s.freshCount); put("lastLineSeq", s.lastLineSeq)
            put("archived", if (s.archived) 1 else 0); put("createdAt", s.createdAt); put("lastTurnAt", s.lastTurnAt)
            put("readOnlyRole", s.readOnlyRole)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun sessions(memberId: String? = null, includeArchived: Boolean = false): List<TeamSession> {
        val where = listOfNotNull(memberId?.let { "memberId = ?" }, if (includeArchived) null else "archived = 0").joinToString(" AND ")
        return readableDatabase.query("sessions", null, where.ifEmpty { null }, memberId?.let { arrayOf(it) }, null, null, "createdAt DESC")
            .use { c -> generateSequence { if (c.moveToNext()) sessionOf(c) else null }.toList() }
    }

    fun session(id: String): TeamSession? =
        readableDatabase.query("sessions", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) sessionOf(c) else null }

    fun sessionByNative(nativeChatId: String): TeamSession? =
        readableDatabase.query("sessions", null, "nativeChatId = ?", arrayOf(nativeChatId), null, null, null)
            .use { c -> if (c.moveToNext()) sessionOf(c) else null }

    /** Every native chat id Teams owns (archived ones too: they stay out of the chat list). */
    fun allNativeIds(): Pair<Set<String>, Set<String>> {
        val all = HashSet<String>()
        val listed = HashSet<String>()
        readableDatabase.rawQuery("SELECT nativeChatId, listed, archived FROM sessions", null).use { c ->
            while (c.moveToNext()) {
                all += c.getString(0)
                if (c.getInt(1) == 1 && c.getInt(2) == 0) listed += c.getString(0)
            }
        }
        return all to listed
    }

    /** Native chat id → member id of the DMs the user opened (listed, not archived): the chat list shows their faces. */
    fun listedMembers(): Map<String, String> {
        val out = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT nativeChatId, memberId FROM sessions WHERE listed = 1 AND archived = 0", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
        }
        return out
    }

    fun deleteSessionsOf(memberId: String) {
        writableDatabase.delete("sessions", "memberId = ?", arrayOf(memberId))
    }

    private fun sessionOf(c: Cursor) = TeamSession(
        id = c.str("id"), memberId = c.str("memberId"),
        agent = runCatching { AgentKind.valueOf(c.str("agent")) }.getOrDefault(AgentKind.CLAUDE),
        nativeChatId = c.str("nativeChatId"), place = c.str("place"), chatId = c.strOrNull("chatId"), taskId = c.strOrNull("taskId"),
        title = c.str("title"), listed = c.int("listed") == 1, setupHash = c.str("setupHash"), contextTokens = c.long("contextTokens"),
        lastLifeSeq = c.long("lastLifeSeq"), freshFrom = c.strOrNull("freshFrom"), freshCount = c.int("freshCount"), lastLineSeq = c.long("lastLineSeq"),
        archived = c.int("archived") == 1, createdAt = c.long("createdAt"), lastTurnAt = c.long("lastTurnAt"),
        readOnlyRole = c.strOrNull("readOnlyRole")
    )

    // ------------------------------------------------------------------ chats and lines (docs/teams/03-conversations.md)

    fun putChat(c: ai.antigem.data.teams.TeamChat) {
        writableDatabase.insertWithOnConflict("chats", null, ContentValues().apply {
            put("id", c.id); put("kind", c.kind); put("title", c.title); put("memberIds", c.memberIds.joinToString(","))
            put("hostId", c.hostId); put("teamId", c.teamId); put("mutedUntil", c.mutedUntil); put("notifyMode", c.notifyMode)
            put("lastReadSeq", c.lastReadSeq); put("holds", c.holds.joinToString(","))
            put("createdAt", c.createdAt); put("updatedAt", c.updatedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun chats(): List<ai.antigem.data.teams.TeamChat> =
        readableDatabase.query("chats", null, null, null, null, null, "updatedAt DESC").use { c -> generateSequence { if (c.moveToNext()) chatOf(c) else null }.toList() }

    fun chat(id: String): ai.antigem.data.teams.TeamChat? =
        readableDatabase.query("chats", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) chatOf(c) else null }

    fun deleteChat(id: String) {
        writableDatabase.delete("lines", "chatId = ?", arrayOf(id))
        writableDatabase.delete("chats", "id = ?", arrayOf(id))
    }

    private fun chatOf(c: Cursor) = ai.antigem.data.teams.TeamChat(
        id = c.str("id"), kind = c.str("kind"), title = c.str("title"),
        memberIds = c.str("memberIds").split(',').filter { it.isNotBlank() }, hostId = c.strOrNull("hostId"), teamId = c.strOrNull("teamId"),
        mutedUntil = c.long("mutedUntil"), notifyMode = c.strOrNull("notifyMode") ?: "default", lastReadSeq = c.long("lastReadSeq"),
        holds = (c.strOrNull("holds") ?: "").split(',').filter { it.isNotBlank() }.toSet(),
        createdAt = c.long("createdAt"), updatedAt = c.long("updatedAt")
    )

    /** Appends a line; returns its seq. */
    fun addLine(l: ai.antigem.data.teams.ChatLine): Long = writableDatabase.insert("lines", null, ContentValues().apply {
        put("chatId", l.chatId); put("speaker", l.speaker); put("text", l.text); l.replyTo?.let { put("replyTo", it) }
        put("mentions", l.mentions.joinToString(",")); put("digest", l.digest); put("taskRef", l.taskRef); put("reactions", l.reactions)
        put("level", l.level); l.round?.let { put("round", it) }; put("createdAt", l.createdAt)
    })

    /** Lines of [chatId] after [afterSeq], oldest first (at most [limit] of the newest). */
    fun lines(chatId: String, afterSeq: Long = 0, limit: Int = 500): List<ai.antigem.data.teams.ChatLine> =
        readableDatabase.rawQuery("SELECT * FROM lines WHERE chatId = ? AND seq > ? ORDER BY seq DESC LIMIT ?",
            arrayOf(chatId, afterSeq.toString(), limit.toString())).use { c -> generateSequence { if (c.moveToNext()) lineOf(c) else null }.toList() }.reversed()

    fun lastLineSeq(chatId: String): Long =
        readableDatabase.rawQuery("SELECT MAX(seq) FROM lines WHERE chatId = ?", arrayOf(chatId)).use { c -> if (c.moveToNext()) c.getLong(0) else 0L }

    /** Lines for the user (level ≥ 1) after [afterSeq]: the unread count of a chat. */
    fun unreadFor(chatId: String, afterSeq: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM lines WHERE chatId = ? AND seq > ? AND level >= 1 AND speaker != 'user'",
            arrayOf(chatId, afterSeq.toString())).use { c -> if (c.moveToNext()) c.getInt(0) else 0 }

    private fun lineOf(c: Cursor) = ai.antigem.data.teams.ChatLine(
        seq = c.long("seq"), chatId = c.str("chatId"), speaker = c.str("speaker"), text = c.str("text"),
        replyTo = c.getColumnIndexOrThrow("replyTo").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        mentions = (c.strOrNull("mentions") ?: "").split(',').filter { it.isNotBlank() }, digest = c.strOrNull("digest"),
        taskRef = c.strOrNull("taskRef"), reactions = c.strOrNull("reactions"), level = c.int("level"),
        round = c.getColumnIndexOrThrow("round").let { i -> if (c.isNull(i)) null else c.getLong(i) }, createdAt = c.long("createdAt")
    )

    fun line(seq: Long): ai.antigem.data.teams.ChatLine? =
        readableDatabase.rawQuery("SELECT * FROM lines WHERE seq = ?", arrayOf(seq.toString())).use { c -> if (c.moveToNext()) lineOf(c) else null }

    /** The user's reaction on a line: "up", "down" or null. */
    fun setReaction(seq: Long, reaction: String?) {
        writableDatabase.update("lines", ContentValues().apply { if (reaction == null) putNull("reactions") else put("reactions", reaction) },
            "seq = ?", arrayOf(seq.toString()))
    }

    fun updateLineText(seq: Long, text: String, level: Int? = null) {
        writableDatabase.update("lines", ContentValues().apply { put("text", text); level?.let { put("level", it) } }, "seq = ?", arrayOf(seq.toString()))
    }

    // ------------------------------------------------------------------ project runs

    /** Store a validated, immutable-roster project-run snapshot. */
    /** Run a group of Teams storage mutations as one durable SQLite transaction. Nested calls share the outer transaction. */
    fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        val depth = transactionDepth.get()
        val outermost = depth == 0
        if (outermost) {
            transactionRollbackOnly.set(false)
            db.beginTransaction()
        }
        transactionDepth.set(depth + 1)
        try {
            val result = block()
            if (outermost && !transactionRollbackOnly.get()) db.setTransactionSuccessful()
            return result
        } catch (failure: Throwable) {
            transactionRollbackOnly.set(true)
            throw failure
        } finally {
            transactionDepth.set(depth)
            if (outermost) {
                try {
                    db.endTransaction()
                } finally {
                    transactionRollbackOnly.set(false)
                    transactionDepth.set(0)
                }
            }
        }
    }

    fun putProjectRun(run: ProjectRun) = transaction {
        ai.antigem.data.teams.project.ProjectRunPolicy.validateRun(run)?.let { error(it) }
        projectRun(run.id)?.let { existing ->
            ai.antigem.data.teams.project.ProjectRunPolicy.validateUpdate(existing, run)?.let { error(it) }
        }
        val snapshot = TeamJson.encodeToString(ProjectRun.serializer(), run)
        writableDatabase.insertWithOnConflict("project_runs", null, ContentValues().apply {
            put("id", run.id)
            put("snapshot", snapshot)
            put("status", run.status)
            put("updatedAt", run.updatedAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }

    /** A corrupt/future snapshot is preserved in SQLite but not returned as a usable run. */
    fun projectRun(id: String): ProjectRun? =
        readableDatabase.query("project_runs", arrayOf("snapshot"), "id = ?", arrayOf(id), null, null, null).use { c ->
            if (!c.moveToNext()) null else runCatching {
                TeamJson.decodeFromString<ProjectRun>(c.getString(0))
            }.getOrNull()?.takeIf { it.id == id }
        }

    fun projectRuns(): List<ProjectRun> =
        readableDatabase.query("project_runs", arrayOf("id", "snapshot"), null, null, null, null, "updatedAt DESC").use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val run = runCatching { TeamJson.decodeFromString<ProjectRun>(c.getString(1)) }.getOrNull()
                    if (run != null && run.id == id) add(run)
                }
            }
        }

    // ------------------------------------------------------------------ tasks (docs/teams/04-tasks.md)

    fun putTask(t: ai.antigem.data.teams.TeamTask) {
        writableDatabase.insertWithOnConflict("tasks", null, ContentValues().apply {
            put("id", t.id); put("num", t.num); put("title", t.title); put("brief", t.brief); put("doneWhen", t.doneWhen)
            put("owner", t.owner); put("team", t.team); put("requester", t.requester); put("requesterSession", t.requesterSession)
            put("cardChat", t.cardChat); t.cardSeq?.let { put("cardSeq", it) }; put("parent", t.parent); put("rootId", t.rootId)
            put("depth", t.depth); put("needs", t.needs.joinToString(",")); put("reviewer", t.reviewer); put("status", t.status)
            put("note", t.note); put("result", t.result); put("evidence", t.evidence); put("question", t.question)
            put("sessionId", t.sessionId); put("attempts", t.attempts); put("rework", t.rework); put("userWords", t.userWords)
            put("qa", t.qa); put("routineId", t.routineId)
            put("createdAt", t.createdAt); t.startedAt?.let { put("startedAt", it) }; t.doneAt?.let { put("doneAt", it) }
            put("updatedAt", t.updatedAt)
            put("projectRunId", t.projectRunId); put("primaryCategory", t.primaryCategory)
            put("secondaryCategories", t.secondaryCategories.joinToString(","))
            put("customCategoryName", t.customCategoryName); put("assignmentMode", t.assignmentMode)
            put("assignmentLocked", if (t.assignmentLocked) 1 else 0)
            put("fallbackAllowed", if (t.fallbackAllowed) 1 else 0)
            put("assignmentSource", t.assignmentSource); put("assignmentReason", t.assignmentReason)
            t.assignmentUpdatedAt?.let { put("assignmentUpdatedAt", it) } ?: putNull("assignmentUpdatedAt")
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun task(id: String): ai.antigem.data.teams.TeamTask? =
        readableDatabase.query("tasks", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) taskOf(c) else null }

    /** Removes an un-dispatched task during an atomic project-plan materialization rollback. */
    fun deleteTask(id: String) {
        writableDatabase.delete("letters", "taskId = ?", arrayOf(id))
        writableDatabase.delete("activity", "taskId = ?", arrayOf(id))
        writableDatabase.delete("tasks", "id = ?", arrayOf(id))
    }

    fun taskByNum(num: Int): ai.antigem.data.teams.TeamTask? =
        readableDatabase.query("tasks", null, "num = ?", arrayOf(num.toString()), null, null, null).use { c -> if (c.moveToNext()) taskOf(c) else null }

    fun tasks(where: String? = null, args: Array<String>? = null, limit: Int = 500): List<ai.antigem.data.teams.TeamTask> =
        readableDatabase.query("tasks", null, where, args, null, null, "updatedAt DESC", limit.toString()).use { c ->
            generateSequence { if (c.moveToNext()) taskOf(c) else null }.toList()
        }

    fun nextTaskNum(): Int = readableDatabase.rawQuery("SELECT MAX(num) FROM tasks", null).use { c -> if (c.moveToNext()) c.getInt(0) + 1 else 1 }

    private fun taskOf(c: Cursor) = ai.antigem.data.teams.TeamTask(
        id = c.str("id"), num = c.int("num"), title = c.str("title"), brief = c.str("brief"), doneWhen = c.strOrNull("doneWhen"),
        owner = c.str("owner"), team = c.strOrNull("team"), requester = c.str("requester"), requesterSession = c.strOrNull("requesterSession"),
        cardChat = c.strOrNull("cardChat"), cardSeq = c.getColumnIndexOrThrow("cardSeq").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        parent = c.strOrNull("parent"), rootId = c.str("rootId"), depth = c.int("depth"),
        needs = (c.strOrNull("needs") ?: "").split(',').filter { it.isNotBlank() }, reviewer = c.strOrNull("reviewer"), status = c.str("status"),
        note = c.strOrNull("note") ?: "", result = c.strOrNull("result") ?: "", evidence = c.strOrNull("evidence") ?: "",
        question = c.strOrNull("question"), sessionId = c.strOrNull("sessionId"), attempts = c.int("attempts"), rework = c.int("rework"),
        userWords = c.strOrNull("userWords"), qa = c.strOrNull("qa") ?: "", routineId = c.strOrNull("routineId"), createdAt = c.long("createdAt"),
        startedAt = c.getColumnIndexOrThrow("startedAt").let { i -> if (c.isNull(i)) null else c.getLong(i) },
        doneAt = c.getColumnIndexOrThrow("doneAt").let { i -> if (c.isNull(i)) null else c.getLong(i) }, updatedAt = c.long("updatedAt"),
        projectRunId = c.strOrNull("projectRunId"), primaryCategory = c.strOrNull("primaryCategory"),
        secondaryCategories = (c.strOrNull("secondaryCategories") ?: "").split(',').filter { it.isNotBlank() },
        customCategoryName = c.strOrNull("customCategoryName"), assignmentMode = c.strOrNull("assignmentMode"),
        assignmentLocked = c.int("assignmentLocked") == 1, fallbackAllowed = c.int("fallbackAllowed") == 1,
        assignmentSource = c.strOrNull("assignmentSource"), assignmentReason = c.strOrNull("assignmentReason"),
        assignmentUpdatedAt = c.getColumnIndexOrThrow("assignmentUpdatedAt").let { i -> if (c.isNull(i)) null else c.getLong(i) }
    )

    // ------------------------------------------------------------------ needs you, allow rules, usage (Phase 4)

    fun putNeed(id: String, kind: String, memberId: String?, taskId: String?, chatId: String?, payload: String, level: Int) {
        writableDatabase.insertWithOnConflict("needs", null, ContentValues().apply {
            put("id", id); put("kind", kind); put("memberId", memberId); put("taskId", taskId); put("chatId", chatId)
            put("payload", payload); put("level", level); put("createdAt", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Open needs: (id, kind, memberId, taskId, chatId, payload, level, createdAt). */
    fun openNeeds(): List<Array<Any?>> =
        readableDatabase.rawQuery("SELECT id, kind, memberId, taskId, chatId, payload, level, createdAt FROM needs WHERE resolvedAt IS NULL ORDER BY createdAt", null).use { c ->
            generateSequence { if (c.moveToNext()) arrayOf<Any?>(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getInt(6), c.getLong(7)) else null }.toList()
        }

    fun resolveNeed(id: String) {
        writableDatabase.update("needs", ContentValues().apply { put("resolvedAt", System.currentTimeMillis()) }, "id = ?", arrayOf(id))
    }

    fun addAllow(memberId: String, key: String) {
        writableDatabase.insertWithOnConflict("allow", null, ContentValues().apply {
            put("memberId", memberId); put("key", key); put("createdAt", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun allowKeys(memberId: String): Set<String> =
        readableDatabase.rawQuery("SELECT key FROM allow WHERE memberId = ?", arrayOf(memberId)).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet()
        }

    fun allowRules(): List<Pair<String, String>> =
        readableDatabase.rawQuery("SELECT memberId, key FROM allow ORDER BY createdAt", null).use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) to c.getString(1) else null }.toList()
        }

    fun removeAllow(memberId: String, key: String) {
        writableDatabase.delete("allow", "memberId = ? AND key = ?", arrayOf(memberId, key))
    }

    /** Member turns since [since] (all, and those not the user's own work: place != dm). */
    fun turnsSince(since: Long): Pair<Int, Int> =
        readableDatabase.rawQuery("SELECT COUNT(*), SUM(CASE WHEN place = 'free' THEN 1 ELSE 0 END) FROM usage WHERE at >= ?", arrayOf(since.toString())).use { c ->
            if (c.moveToNext()) c.getInt(0) to c.getInt(1) else 0 to 0
        }

    // ------------------------------------------------------------------ letters (docs/teams/02-runtime.md § Letters)

    fun addLetter(l: ai.antigem.data.teams.Letter) {
        writableDatabase.insertWithOnConflict("letters", null, ContentValues().apply {
            put("id", l.id); put("toMember", l.to); put("kind", l.kind); put("chatId", l.chatId); put("taskId", l.taskId)
            put("fromWho", l.from); put("text", l.text); put("refs", l.replyToSession); put("priority", l.priority); put("rootId", l.rootId)
            put("createdAt", l.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Letters not delivered yet, oldest first. */
    fun pendingLetters(): List<ai.antigem.data.teams.Letter> =
        readableDatabase.query("letters", null, "deliveredAt IS NULL", null, null, null, "createdAt ASC").use { c ->
            generateSequence {
                if (!c.moveToNext()) null else ai.antigem.data.teams.Letter(
                    id = c.str("id"), to = c.str("toMember"), kind = c.str("kind"), chatId = c.strOrNull("chatId"), taskId = c.strOrNull("taskId"),
                    from = c.str("fromWho"), text = c.str("text"), replyToSession = c.strOrNull("refs"), priority = c.int("priority"),
                    rootId = c.strOrNull("rootId"), createdAt = c.long("createdAt")
                )
            }.toList()
        }

    fun updateLetterText(id: String, text: String) {
        writableDatabase.update("letters", ContentValues().apply { put("text", text) }, "id = ?", arrayOf(id))
    }

    fun markDelivered(ids: Collection<String>) {
        val now = System.currentTimeMillis()
        ids.forEach { writableDatabase.update("letters", ContentValues().apply { put("deliveredAt", now) }, "id = ?", arrayOf(it)) }
    }

    fun dropLettersOf(memberId: String) {
        writableDatabase.delete("letters", "toMember = ? AND deliveredAt IS NULL", arrayOf(memberId))
    }

    fun activity(limit: Int = 200): List<Pair<Long, String>> =
        readableDatabase.rawQuery("SELECT at, text FROM activity ORDER BY seq DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            generateSequence { if (c.moveToNext()) c.getLong(0) to c.getString(1) else null }.toList()
        }

    // ------------------------------------------------------------------ life log, activity

    /** One life-log line ([place] = where, in words); returns its seq. */
    fun addLife(memberId: String, place: String, text: String, sessionId: String? = null, at: Long = System.currentTimeMillis()): Long =
        writableDatabase.insert("life", null, ContentValues().apply {
            put("memberId", memberId); put("at", at); put("place", place); put("text", text); put("sessionId", sessionId)
        })

    data class LifeLine(val seq: Long, val at: Long, val place: String, val text: String, val sessionId: String?)

    /** The member's life lines after [afterSeq] (oldest first), at most [limit] of the newest, leaving out [exceptSession]'s. */
    fun lifeSince(memberId: String, afterSeq: Long, limit: Int = 50, exceptSession: String? = null): List<LifeLine> =
        readableDatabase.rawQuery(
            "SELECT seq, at, place, text, sessionId FROM life WHERE memberId = ? AND seq > ? AND (sessionId IS NULL OR sessionId != ?) " +
                "ORDER BY seq DESC LIMIT ?",
            arrayOf(memberId, afterSeq.toString(), exceptSession ?: "", limit.toString())
        ).use { c ->
            generateSequence { if (c.moveToNext()) LifeLine(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4)) else null }.toList()
        }.reversed()

    fun lastLifeSeq(memberId: String): Long =
        readableDatabase.rawQuery("SELECT MAX(seq) FROM life WHERE memberId = ?", arrayOf(memberId)).use { c -> if (c.moveToNext()) c.getLong(0) else 0L }

    fun addActivity(kind: String, text: String, memberId: String? = null, teamId: String? = null, chatId: String? = null, taskId: String? = null) {
        writableDatabase.insert("activity", null, ContentValues().apply {
            put("at", System.currentTimeMillis()); put("kind", kind); put("text", text)
            put("memberId", memberId); put("teamId", teamId); put("chatId", chatId); put("taskId", taskId)
        })
    }

    fun addUsage(
        turnId: String,
        memberId: String,
        place: String,
        tokensIn: Long,
        tokensOut: Long,
        tokensCached: Long,
        cost: Double?,
        providerId: String? = null,
        modelId: String? = null,
        usageSource: String = "unknown",
        tokensCacheCreation: Long = 0,
        tokensReasoning: Long = 0,
        tokensTotal: Long = 0,
        apiCalls: Int = 0,
        projectRunId: String? = null,
        taskId: String? = null
    ) {
        writableDatabase.insert("usage", null, ContentValues().apply {
            put("turnId", turnId); put("memberId", memberId); put("place", place); put("tokensIn", tokensIn)
            put("tokensOut", tokensOut); put("tokensCached", tokensCached); cost?.let { put("cost", it) }
            put("providerId", providerId); put("modelId", modelId); put("usageSource", usageSource)
            put("tokensCacheCreation", tokensCacheCreation); put("tokensReasoning", tokensReasoning)
            put("tokensTotal", tokensTotal); put("apiCalls", apiCalls)
            put("projectRunId", projectRunId); put("taskId", taskId)
            put("at", System.currentTimeMillis())
        })
    }

    /** A source-aware usage rollup. Legacy rows stay in unknownTurns and are excluded from token totals. */
    fun usageOverview(since: Long = 0, memberId: String? = null, projectRunId: String? = null): UsageOverview {
        val memberFilter = if (memberId == null) "" else " AND memberId = ?"
        val projectRunFilter = if (projectRunId == null) "" else " AND projectRunId = ?"
        val args = listOfNotNull(since.toString(), memberId, projectRunId).toTypedArray()
        val sql = """
            SELECT
                COUNT(*),
                SUM(CASE WHEN usageSource = 'provider_reported' THEN 1 ELSE 0 END),
                SUM(CASE WHEN usageSource = 'estimated' THEN 1 ELSE 0 END),
                SUM(CASE WHEN usageSource = 'mixed' THEN 1 ELSE 0 END),
                SUM(CASE WHEN usageSource IS NULL OR usageSource NOT IN ('provider_reported', 'estimated', 'mixed') THEN 1 ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') THEN COALESCE(tokensIn, 0) ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') THEN COALESCE(tokensOut, 0) ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') THEN COALESCE(tokensCached, 0) ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') THEN COALESCE(tokensTotal, 0) ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') AND cost IS NOT NULL THEN 1 ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') THEN COALESCE(cost, 0) ELSE 0 END),
                SUM(CASE WHEN usageSource IN ('provider_reported', 'estimated', 'mixed') THEN COALESCE(apiCalls, 0) ELSE 0 END)
            FROM usage
            WHERE at >= ?$memberFilter$projectRunFilter
        """.trimIndent()
        return readableDatabase.rawQuery(sql, args).use { c ->
            if (!c.moveToFirst()) return@use UsageOverview()
            UsageOverview(
                turns = c.getLong(0),
                providerReportedTurns = c.getLong(1),
                estimatedTurns = c.getLong(2),
                mixedTurns = c.getLong(3),
                unknownTurns = c.getLong(4),
                inputTokens = c.getLong(5),
                outputTokens = c.getLong(6),
                cachedTokens = c.getLong(7),
                totalTokens = c.getLong(8),
                costUsd = if (c.getLong(9) > 0) c.getDouble(10).takeIf { it.isFinite() } else null,
                apiCalls = c.getLong(11)
            )
        }
    }

    // ------------------------------------------------------------------ routines (docs/teams/04-tasks.md § Recurring)

    fun putRoutine(r: ai.antigem.data.teams.Routine) {
        writableDatabase.insertWithOnConflict("routines", null, ContentValues().apply {
            put("id", r.id); put("memberId", r.memberId); put("title", r.title); put("schedule", r.schedule); put("instructions", r.instructions)
            put("postTo", r.postTo); put("notify", if (r.notify) 1 else 0); put("alsoAtNight", if (r.alsoAtNight) 1 else 0)
            put("paused", if (r.paused) 1 else 0); put("lastRunAt", r.lastRunAt); put("nextRunAt", r.nextRunAt); put("stats", r.stats)
            put("createdAt", r.createdAt)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun routines(): List<ai.antigem.data.teams.Routine> =
        readableDatabase.query("routines", null, null, null, null, null, "createdAt ASC").use { c -> generateSequence { if (c.moveToNext()) routineOf(c) else null }.toList() }

    fun routine(id: String): ai.antigem.data.teams.Routine? =
        readableDatabase.query("routines", null, "id = ?", arrayOf(id), null, null, null).use { c -> if (c.moveToNext()) routineOf(c) else null }

    fun deleteRoutine(id: String) {
        writableDatabase.delete("routines", "id = ?", arrayOf(id))
    }

    private fun routineOf(c: Cursor) = ai.antigem.data.teams.Routine(
        id = c.str("id"), memberId = c.str("memberId"), title = c.strOrNull("title") ?: "", schedule = c.str("schedule"),
        instructions = c.str("instructions"), postTo = c.strOrNull("postTo"), notify = c.int("notify") == 1, alsoAtNight = c.int("alsoAtNight") == 1,
        paused = c.int("paused") == 1, lastRunAt = c.long("lastRunAt"), nextRunAt = c.long("nextRunAt"), stats = c.strOrNull("stats") ?: "{}",
        createdAt = c.long("createdAt")
    )

    // ------------------------------------------------------------------ growth (docs/teams/05-growth.md)

    data class Signal(val id: Long, val kind: String, val memberId: String, val otherId: String?, val taskId: String?,
                      val lineSeq: Long?, val data: String?, val at: Long)

    fun addSignal(kind: String, memberId: String, otherId: String? = null, taskId: String? = null, lineSeq: Long? = null, data: String? = null): Long =
        writableDatabase.insert("signals", null, ContentValues().apply {
            put("kind", kind); put("memberId", memberId); put("otherId", otherId); put("taskId", taskId)
            lineSeq?.let { put("lineSeq", it) }; put("data", data); put("at", System.currentTimeMillis())
        })

    /** Signals about [memberId] after [afterId], oldest first. */
    fun signalsOf(memberId: String, afterId: Long = 0, limit: Int = 200): List<Signal> =
        readableDatabase.rawQuery("SELECT id, kind, memberId, otherId, taskId, lineSeq, data, at FROM signals WHERE memberId = ? AND id > ? ORDER BY id DESC LIMIT ?",
            arrayOf(memberId, afterId.toString(), limit.toString())).use { c -> generateSequence { if (c.moveToNext()) signalOf(c) else null }.toList() }.reversed()

    fun signalsOfKinds(kinds: Collection<String>, limit: Int = 5_000): List<Signal> {
        if (kinds.isEmpty()) return emptyList()
        val q = kinds.joinToString(",") { "?" }
        return readableDatabase.rawQuery("SELECT id, kind, memberId, otherId, taskId, lineSeq, data, at FROM signals WHERE kind IN ($q) ORDER BY id DESC LIMIT $limit",
            kinds.toTypedArray()).use { c -> generateSequence { if (c.moveToNext()) signalOf(c) else null }.toList() }
    }

    fun deleteLineSignals(lineSeq: Long, kinds: Collection<String>) {
        val q = kinds.joinToString(",") { "?" }
        writableDatabase.delete("signals", "lineSeq = ? AND kind IN ($q)", arrayOf(lineSeq.toString()) + kinds.toTypedArray())
    }

    private fun signalOf(c: Cursor) = Signal(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
        if (c.isNull(5)) null else c.getLong(5), c.getString(6), c.getLong(7))

    /** One change to a member's files ([file]: SELF.md, PEOPLE.md#Name, MEMORY.md, notes/x.md, YOU.md, TEAM.md#teamId). */
    data class GrowthRow(val id: Long, val memberId: String, val file: String, val op: String, val before: String?, val after: String?,
                         val because: String?, val at: Long, val undoneAt: Long?)

    fun addGrowth(memberId: String, file: String, op: String, before: String?, after: String?, because: String?): Long =
        writableDatabase.insert("growth", null, ContentValues().apply {
            put("memberId", memberId); put("file", file); put("op", op); put("before", before); put("after", after)
            put("because", because); put("at", System.currentTimeMillis())
        })

    fun growthOf(memberId: String, limit: Int = 200): List<GrowthRow> =
        readableDatabase.rawQuery("SELECT id, memberId, file, op, before, after, because, at, undoneAt FROM growth WHERE memberId = ? ORDER BY id DESC LIMIT ?",
            arrayOf(memberId, limit.toString())).use { c -> generateSequence { if (c.moveToNext()) growthOf(c) else null }.toList() }

    fun growthRow(id: Long): GrowthRow? =
        readableDatabase.rawQuery("SELECT id, memberId, file, op, before, after, because, at, undoneAt FROM growth WHERE id = ?", arrayOf(id.toString()))
            .use { c -> if (c.moveToNext()) growthOf(c) else null }

    fun markUndone(id: Long) {
        writableDatabase.update("growth", ContentValues().apply { put("undoneAt", System.currentTimeMillis()) }, "id = ?", arrayOf(id.toString()))
    }

    /** The newest lesson or note about a person [memberId] saved itself (the "grew" dot). */
    fun lastGrewId(memberId: String): Long =
        readableDatabase.rawQuery("SELECT MAX(id) FROM growth WHERE memberId = ? AND op = 'add' AND (file = 'SELF.md' OR file LIKE 'PEOPLE.md#%') AND undoneAt IS NULL",
            arrayOf(memberId)).use { c -> if (c.moveToNext()) c.getLong(0) else 0L }

    private fun growthOf(c: Cursor) = GrowthRow(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
        c.getString(6), c.getLong(7), if (c.isNull(8)) null else c.getLong(8))

    fun seen(key: String): Long =
        readableDatabase.rawQuery("SELECT value FROM seen WHERE key = ?", arrayOf(key)).use { c -> if (c.moveToNext()) c.getLong(0) else 0L }

    fun setSeen(key: String, value: Long) {
        writableDatabase.insertWithOnConflict("seen", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun Cursor.str(col: String): String = getString(getColumnIndexOrThrow(col)) ?: ""
    private fun Cursor.strOrNull(col: String): String? = getString(getColumnIndexOrThrow(col))
    private fun Cursor.int(col: String): Int = getInt(getColumnIndexOrThrow(col))
    private fun Cursor.long(col: String): Long = getLong(getColumnIndexOrThrow(col))

    companion object {
        const val VERSION = 10

        val SCHEMA_V1 = listOf(
            """CREATE TABLE chats (id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT, memberIds TEXT NOT NULL, hostId TEXT,
                teamId TEXT, mutedUntil INTEGER, notifyMode TEXT, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)""",
            """CREATE TABLE lines (seq INTEGER PRIMARY KEY AUTOINCREMENT, chatId TEXT NOT NULL, speaker TEXT NOT NULL, text TEXT NOT NULL,
                replyTo INTEGER, mentions TEXT, digest TEXT, taskRef TEXT, reactions TEXT, level INTEGER NOT NULL DEFAULT 0,
                createdAt INTEGER NOT NULL)""",
            "CREATE INDEX lines_chat ON lines(chatId, seq)",
            """CREATE TABLE letters (id TEXT PRIMARY KEY, toMember TEXT NOT NULL, kind TEXT NOT NULL, chatId TEXT, taskId TEXT,
                fromWho TEXT NOT NULL, text TEXT NOT NULL, refs TEXT, priority INTEGER NOT NULL, rootId TEXT,
                createdAt INTEGER NOT NULL, deliveredAt INTEGER, settledAt INTEGER)""",
            "CREATE INDEX letters_to ON letters(toMember, deliveredAt)",
            """CREATE TABLE sessions (id TEXT PRIMARY KEY, memberId TEXT NOT NULL, agent TEXT NOT NULL, nativeChatId TEXT NOT NULL,
                place TEXT NOT NULL, chatId TEXT, taskId TEXT, title TEXT, listed INTEGER NOT NULL DEFAULT 0,
                lastLineSeq INTEGER NOT NULL DEFAULT 0, lastLifeSeq INTEGER NOT NULL DEFAULT 0, setupHash TEXT,
                contextTokens INTEGER NOT NULL DEFAULT 0, freshFrom TEXT, freshCount INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0, createdAt INTEGER NOT NULL, lastTurnAt INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX sessions_member ON sessions(memberId)",
            "CREATE UNIQUE INDEX sessions_native ON sessions(nativeChatId)",
            """CREATE TABLE turns (id TEXT PRIMARY KEY, sessionId TEXT NOT NULL, memberId TEXT NOT NULL, startedAt INTEGER NOT NULL,
                endedAt INTEGER, outcome TEXT, finalText TEXT, evidence TEXT, usage TEXT)""",
            """CREATE TABLE tasks (id TEXT PRIMARY KEY, num INTEGER NOT NULL, title TEXT NOT NULL, brief TEXT NOT NULL, doneWhen TEXT,
                owner TEXT, team TEXT, requester TEXT NOT NULL, origin TEXT, parent TEXT, rootId TEXT, depth INTEGER NOT NULL DEFAULT 0,
                needs TEXT, reviewer TEXT, status TEXT NOT NULL, result TEXT, evidence TEXT, artifacts TEXT, question TEXT,
                due INTEGER, sessionId TEXT, attempts INTEGER NOT NULL DEFAULT 0, rework INTEGER NOT NULL DEFAULT 0,
                createdAt INTEGER NOT NULL, startedAt INTEGER, doneAt INTEGER, updatedAt INTEGER NOT NULL)""",
            """CREATE TABLE life (seq INTEGER PRIMARY KEY AUTOINCREMENT, memberId TEXT NOT NULL, at INTEGER NOT NULL, place TEXT NOT NULL,
                text TEXT NOT NULL)""",
            "CREATE INDEX life_member ON life(memberId, seq)",
            """CREATE TABLE signals (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, memberId TEXT NOT NULL, otherId TEXT,
                taskId TEXT, lineSeq INTEGER, data TEXT, at INTEGER NOT NULL)""",
            """CREATE TABLE growth (id INTEGER PRIMARY KEY AUTOINCREMENT, memberId TEXT NOT NULL, file TEXT NOT NULL, op TEXT NOT NULL,
                before TEXT, after TEXT, because TEXT, at INTEGER NOT NULL, undoneAt INTEGER)""",
            """CREATE TABLE needs (id TEXT PRIMARY KEY, kind TEXT NOT NULL, memberId TEXT, taskId TEXT, chatId TEXT, payload TEXT,
                level INTEGER NOT NULL, createdAt INTEGER NOT NULL, resolvedAt INTEGER)""",
            """CREATE TABLE routines (id TEXT PRIMARY KEY, memberId TEXT NOT NULL, schedule TEXT NOT NULL, instructions TEXT NOT NULL,
                postTo TEXT, notify INTEGER NOT NULL DEFAULT 0, alsoAtNight INTEGER NOT NULL DEFAULT 0, paused INTEGER NOT NULL DEFAULT 0,
                lastRunAt INTEGER, nextRunAt INTEGER, stats TEXT)""",
            """CREATE TABLE activity (seq INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, memberId TEXT,
                teamId TEXT, chatId TEXT, taskId TEXT, text TEXT NOT NULL)""",
            """CREATE TABLE usage (turnId TEXT, memberId TEXT NOT NULL, place TEXT, tokensIn INTEGER, tokensOut INTEGER,
                tokensCached INTEGER, cost REAL, at INTEGER NOT NULL)""",
            "CREATE TABLE allow (memberId TEXT NOT NULL, key TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY (memberId, key))"
        )
    }
}
