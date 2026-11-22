package com.galaxyrio.gracelauncher.platform

internal enum class NotesStatus { OK, NOT_INSTALLED, NOT_VERIFIED, UNSUPPORTED, FAILED }

private val NOTES_CERTIFICATES = setOf(
    "c413059b07f32e655a5210b978ad91f82451cb7c54666ff077d01f551e4499e9",
    "33c2ff93cd66e872b17ed7f970e67546e77fd98ff22733da90a4cb46a038414c",
    "f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2")

internal fun notesProviderVerdict(packageName: String?, certificateSha256: List<String>): NotesStatus = when {
    packageName == null -> NotesStatus.NOT_INSTALLED
    packageName != "com.example.notes" -> NotesStatus.NOT_VERIFIED
    certificateSha256.singleOrNull() !in NOTES_CERTIFICATES -> NotesStatus.NOT_VERIFIED
    else -> NotesStatus.OK
}

internal fun notesResponseStatus(method: String, ok: Boolean?): NotesStatus = when {
    ok == true -> NotesStatus.OK
    method == "list_tasks" || method == "search_notes" -> NotesStatus.UNSUPPORTED
    else -> NotesStatus.FAILED
}
