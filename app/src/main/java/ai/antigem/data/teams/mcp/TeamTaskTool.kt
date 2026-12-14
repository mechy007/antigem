package ai.antigem.data.teams.mcp

import ai.antigem.data.teams.Member
import ai.antigem.data.teams.Place
import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamTask
import ai.antigem.data.teams.tasks.TaskEngine
import org.json.JSONObject

/** `team_task` (docs/teams/04-tasks.md): every task action a member has, checked against who it is and where it calls from. */
object TeamTaskTool {
    private val c get() = TeamCore

    fun call(me: Member, sessionId: String, a: JSONObject): JSONObject {
        val row = c.db.session(sessionId)
        // the task this call comes from (the member's task session)
        val current: TeamTask? = row?.takeIf { it.place == Place.TASK }?.taskId?.let { c.db.task(it) }
        val own = current?.takeIf { it.owner == me.id }
        fun byNum(k: String): TeamTask? = k.trim().removePrefix("#").toIntOrNull()?.let { c.db.taskByNum(it) } ?: c.db.task(k.trim())
        return when (a.optString("action")) {
            "create" -> {
                val to = a.optString("to").trim()
                val brief = a.optString("brief").trim()
                if (to.isEmpty() || brief.isEmpty()) return TeamTools.refuse("Give to and brief (complete on its own).")
                TaskEngine.create(TaskEngine.NewTask(
                    requester = me.id, requesterSession = sessionId, to = to, title = a.optString("title"), brief = brief,
                    doneWhen = a.optString("done_when").takeIf { it.isNotBlank() },
                    needs = a.optString("needs").split(',').map { it.trim() }.filter { it.isNotEmpty() },
                    reviewer = a.optString("reviewer").takeIf { it.isNotBlank() }, parent = own?.id,
                    // a task given from a chat shows its card there; one given from a task folds into that task's card
                    cardChat = if (own == null) row?.chatId else null
                )).fold(
                    { t -> TeamTools.text("Task #${t.num} \"${t.title}\" given to ${TaskEngine.nameOf(t.owner)}" +
                        (if (t.needs.isNotEmpty()) ", starts when #${t.needs.mapNotNull { c.db.task(it)?.num }.joinToString(", #")} are done" else "") +
                        ". The report comes back to you here; end your turn now if you need it.") },
                    { TeamTools.refuse(it.message ?: "Could not make the task.") }
                )
            }
            "finish" -> {
                val t = own ?: return TeamTools.refuse("You can only finish a task you own, from its own chat.")
                // a routine's run: its final words are the message (docs/teams/04-tasks.md § Recurring)
                if (t.routineId != null) return TeamTools.refuse("This is a routine run: don't finish it with the tool. End your turn with the message " +
                    "itself (it is posted as you write it), or with exactly NOTHING NEW.")
                val summary = a.optString("summary").trim().ifEmpty { return TeamTools.refuse("Give a short summary of what you did.") }
                if (c.db.tasks("parent = ?", arrayOf(t.id)).any { !it.settled }) return TeamTools.refuse("Tasks you handed out are still open: wait for their reports first.")
                if (!TaskEngine.ownerFinished(t, summary)) return TeamTools.refuse("The task changed while this turn was finishing. Re-read its current status before reporting completion.")
                TeamTools.text(if (t.reviewer != null) "Sent for review to ${TaskEngine.nameOf(t.reviewer)}." else "Task #${t.num} is done.")
            }
            "ask", "block" -> {
                val t = own ?: return TeamTools.refuse("Ask or block from the chat of a task you own.")
                val q = (a.optString("question").ifBlank { a.optString("reason") }).trim().ifEmpty { return TeamTools.refuse("Say what you need.") }
                if (!TaskEngine.ask(t, q, blocked = a.optString("action") == "block")) return TeamTools.refuse("The task changed while your question was being submitted. Read its current state and try again if it is still open.")
                TeamTools.text("Sent to ${TaskEngine.nameOf(t.requester)}. Their answer comes back here; end your turn now.")
            }
            "update" -> {
                val t = own ?: return TeamTools.refuse("Update a task you own, from its chat.")
                if (!TaskEngine.update(t.copy(note = a.optString("note").take(120)), expectedStatus = t.status)) return TeamTools.refuse("The task changed while the note was being saved. Re-read it before updating again.")
                TeamTools.text("Noted.")
            }
            "answer" -> {
                val t = byNum(a.optString("task")) ?: return TeamTools.refuse("No task ${a.optString("task")}.")
                if (t.requester != me.id) return TeamTools.refuse("Only who gave task #${t.num} answers its questions.")
                if (!TaskEngine.answer(t, a.optString("answer").trim().ifEmpty { return TeamTools.refuse("Give the answer.") }, me.id)) return TeamTools.refuse("The task changed while the answer was being submitted. Re-read its current state and try again if it is still waiting.")
                TeamTools.text("Sent to ${TaskEngine.nameOf(t.owner)}.")
            }
            "reassign", "cancel" -> {
                val t = byNum(a.optString("task")) ?: return TeamTools.refuse("No task ${a.optString("task")}.")
                val lead = c.teams.value.any { it.id == t.team && it.lead == me.id }
                if (t.requester != me.id && !lead) return TeamTools.refuse("Only who gave task #${t.num} (or its team's lead) can change it.")
                if (a.optString("action") == "cancel") {
                    if (!TaskEngine.cancel(t.id)) return TeamTools.refuse("The task changed or already settled before cancellation completed.")
                    TeamTools.text("Task #${t.num} cancelled.")
                }
                else TaskEngine.reassign(t.id, a.optString("to"), actor = me.id).fold({ TeamTools.text("Task #${t.num} given to ${a.optString("to")}.") },
                    { TeamTools.refuse(it.message ?: "Could not reassign.") })
            }
            "list" -> {
                val mine = c.db.tasks().filter { (it.owner == me.id || it.requester == me.id) && it.status != TaskStatus.CANCELLED }.take(20)
                TeamTools.text(mine.joinToString("\n") { t ->
                    "#${t.num} ${t.title} · ${if (t.owner == me.id) "yours" else "given to ${TaskEngine.nameOf(t.owner)}"} · ${TaskEngine.statusWord(t.status)}"
                }.ifBlank { "No tasks." })
            }
            else -> TeamTools.refuse("action must be create, finish, ask, block, update, answer, reassign, cancel or list.")
        }
    }
}
