package com.galaxyrio.gracelauncher.assistant

import android.content.Context
import android.os.Bundle
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.platform.*
import com.google.ai.edge.litertlm.ToolCall
import kotlinx.coroutines.CancellationException

internal fun notesWarning(context: Context, status: NotesStatus): String = context.getString(when (status) {
    NotesStatus.NOT_INSTALLED -> R.string.notes_not_installed
    NotesStatus.NOT_VERIFIED -> R.string.notes_app_not_verified
    NotesStatus.UNSUPPORTED -> R.string.notes_update_required
    else -> R.string.notes_read_failed
})

internal suspend fun readNotes(context: Context, call: ToolCall): NotesRead {
    if (call.name == "list_notes") {
        val result = NotesCaptureContract.call(context, "list_notes", "", Bundle().apply { putInt("limit", 5) })
        if (result.status != NotesStatus.OK) throw NotesFailure(notesWarning(context, result.status))
        try {
            val bundle = requireNotNull(result.bundle)
            val ids = requireNotNull(bundle.getLongArray("ids"))
            val titles = requireNotNull(bundle.getStringArrayList("titles"))
            require(ids.size <= 5 && ids.size == titles.size)
            return listedNotes(ids.indices.map { SelectedNote(ids[it], titles[it]) })
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw NotesFailure(notesWarning(context, NotesStatus.FAILED)) }
    }
    val tasks = call.name == "list_tasks"
    val result = NotesCaptureContract.call(context, call.name, if (tasks) null else (call.arguments["query"] as String).trim(),
        if (tasks) Bundle().apply { putBoolean("include_completed", call.arguments["include_completed"] as Boolean) } else null)
    if (result.status != NotesStatus.OK) throw NotesFailure(notesWarning(context, result.status))
    try {
        val bundle = requireNotNull(result.bundle)
        val ids = requireNotNull(bundle.getLongArray("ids"))
        if (tasks) {
            val texts = requireNotNull(bundle.getStringArray("texts"))
            val completed = requireNotNull(bundle.getBooleanArray("completed"))
            val updated = requireNotNull(bundle.getStringArray("updated"))
            require(ids.size <= 40 && texts.size == ids.size && completed.size == ids.size && updated.size == ids.size)
            val open = completed.count { !it }; val done = completed.count { it }
            return NotesRead(texts.indices.joinToString("\n", prefix = "To-dos ($open open, $done done shown):\n") {
                "- [${if (completed[it]) "x" else " "}] ${texts[it].take(300)} (updated ${updated[it].take(30)})"
            }, open, done)
        }
        val titles = requireNotNull(bundle.getStringArray("titles"))
        val excerpts = requireNotNull(bundle.getStringArray("excerpts"))
        val timestamps = requireNotNull(bundle.getStringArray("timestamps"))
        require(ids.size <= 3 && titles.size == ids.size && excerpts.size == ids.size && timestamps.size == ids.size)
        return NotesRead(titles.indices.joinToString("\n", prefix = "Notes matching \"${call.arguments["query"]}\":\n") {
            "${it + 1}. \"${titles[it].take(120)}\" (${timestamps[it].take(30)}): ${excerpts[it].take(600)}"
        }, titles = titles.map { it.take(120) })
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { throw NotesFailure(notesWarning(context, NotesStatus.FAILED)) }
}

internal suspend fun proposeNotes(context: Context, call: ToolCall, id: Long): NotesProposal {
    val title = (call.arguments["append_to_title"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    val target = title?.let {
        var status = NotesStatus.FAILED
        val notes = NotesCaptureContract.listNotes(context, it) { s -> status = s }
            ?: throw NotesFailure(notesWarning(context, status))
        notesAppendTarget(it, notes)
    }
    return NotesProposal(id, call.name == "add_todo", (call.arguments["text"] as String).trim(), target, title)
}
