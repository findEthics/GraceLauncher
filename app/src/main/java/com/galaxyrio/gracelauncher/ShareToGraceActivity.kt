package com.galaxyrio.gracelauncher

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.galaxyrio.gracelauncher.assistant.extractSharedText

/** "Ask Grace" share / text-selection target: no UI; hands the text to Home chat and finishes. Read-only, never returns a result. */
class ShareToGraceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = extractSharedText(
            intent.action,
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
            intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString(),
            intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString(),
        )
        when {
            text.isEmpty() -> Unit
            !getSharedPreferences("offline_assistant", Context.MODE_PRIVATE).getBoolean("enabled", false) ->
                Toast.makeText(this, R.string.ask_grace_disabled, Toast.LENGTH_LONG).show()
            else -> startActivity(Intent(MainActivity.ACTION_SHARED_TEXT).setComponent(ComponentName(this, MainActivity::class.java))
                .putExtra(MainActivity.EXTRA_SHARED_TEXT, text).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        finish()
    }
}
