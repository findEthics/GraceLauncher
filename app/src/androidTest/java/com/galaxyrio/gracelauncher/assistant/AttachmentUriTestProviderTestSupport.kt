package com.galaxyrio.gracelauncher.assistant

internal suspend fun cleanupAttachmentUriAfterFailure(
    primaryFailure: Throwable?,
    vararg actions: suspend () -> Unit,
) {
    var cleanupFailure: Throwable? = null
    actions.forEach { action ->
        try {
            action()
        } catch (failure: Throwable) {
            val priorFailure = cleanupFailure
            if (priorFailure == null) cleanupFailure = failure
            else if (priorFailure !== failure) priorFailure.addSuppressed(failure)
        }
    }
    cleanupFailure?.let { failure ->
        if (primaryFailure == null) throw failure
        else if (primaryFailure !== failure) primaryFailure.addSuppressed(failure)
    }
}
