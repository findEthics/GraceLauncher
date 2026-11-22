package com.galaxyrio.gracelauncher.magic

import android.content.Context
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.SearchContact
import com.galaxyrio.gracelauncher.data.SearchContacts
import com.galaxyrio.gracelauncher.platform.NotesCaptureContract
import com.galaxyrio.gracelauncher.platform.NotesStatus
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.platform.SelectedNote
import kotlinx.coroutines.flow.Flow

/** Per-controller source injection; synthetic fixtures cannot dispatch external actions. */
internal interface MagicDataSource {
    val externalActionsAllowed: Boolean get() = false
    fun hasContactAccess(): Boolean
    fun installed(packageName: String): Boolean
    fun contacts(provider: String?): Flow<List<SearchContact>>
    fun effectivePreferredPackage(provider: String?): String? = provider
    suspend fun conversations(apps: List<LauncherApp>, automatic: Boolean, provider: String?): List<MagicConversation>
    fun conversationEligible(conversation: MagicConversation): Boolean
    suspend fun notes(query: String): List<SelectedNote>? = emptyList()
    val notesFailure: Int? get() = null
    suspend fun saveNoteOrTodo(text: String, todo: Boolean, noteId: Long?): Boolean
    fun onCaptureToast(message: String) {}
}

internal class PlatformMagicDataSource(private val context: Context, private val actions: MagicActions) : MagicDataSource {
    private val generic = SearchContacts(context)
    private val synced = ProviderSyncedContacts(context)
    override val externalActionsAllowed = true
    override fun hasContactAccess() = generic.hasAccess()
    override fun installed(packageName: String) = synced.installed(packageName)
    override fun contacts(provider: String?) = strictContactProvider(provider)?.let(synced::observe) ?: generic.observe()
    override fun effectivePreferredPackage(provider: String?) = provider ?: actions.messaging.defaultMessagingPackage()
    override suspend fun conversations(apps: List<LauncherApp>, automatic: Boolean, provider: String?) =
        actions.conversations(apps, actions.messaging.recentConversationPackages(automatic, provider), effectivePreferredPackage(provider))
    override fun conversationEligible(conversation: MagicConversation) = actions.conversationEligible(conversation)
    override var notesFailure: Int? = null
        private set
    private fun notesFailed(status: NotesStatus) {
        notesFailure = if (status == NotesStatus.NOT_VERIFIED) R.string.notes_app_not_verified else null
    }
    override suspend fun notes(query: String): List<SelectedNote>? {
        notesFailure = null
        return NotesCaptureContract.listNotes(context, query, ::notesFailed)
    }
    override suspend fun saveNoteOrTodo(text: String, todo: Boolean, noteId: Long?): Boolean {
        notesFailure = null
        return NotesCaptureContract.save(context, text, todo, noteId, ::notesFailed)
    }
}
