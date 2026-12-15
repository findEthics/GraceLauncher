package com.galaxyrio.gracelauncher.assistant.eval

import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.assistant.AssistantModel
import com.galaxyrio.gracelauncher.assistant.AttachmentKind
import com.galaxyrio.gracelauncher.assistant.DeviceTurnModel
import com.galaxyrio.gracelauncher.assistant.ModelFiles
import com.galaxyrio.gracelauncher.assistant.NewsArchive
import com.galaxyrio.gracelauncher.assistant.PdfPageRange
import com.galaxyrio.gracelauncher.assistant.StagedAttachment
import com.galaxyrio.gracelauncher.assistant.attachmentAnswerInput
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in device runner (`-e harnessEval true`), replay-only: tasks, fixtures and replay are pushed by `evaluate.py --device`
 * into the app's external files dir (`-e evalDir`); traces and `run.json` are written to `-e evalOut` (same area) and pulled.
 * Builds its own engine from the already-installed model: no app preferences, Room, Notes, Health state or model selection
 * is read or written. Attachments are materialized as real files and prepared by the production pipeline.
 */
class DeviceEvalTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private val context get() = instrumentation.targetContext

    @Test fun run() {
        assumeTrue("Opt-in device eval", args.getString("harnessEval") == "true")
        assertEquals("Dedicated model-matrix AVD required", "grace-model-matrix-api36", shell("getprop ro.boot.qemu.avd_name").trim())
        val root = requireNotNull(context.getExternalFilesDir(null))
        val dir = File(root, requireNotNull(args.getString("evalDir")) { "evalDir is required" })
        val out = File(root, requireNotNull(args.getString("evalOut")) { "evalOut is required" }).apply { deleteRecursively(); mkdirs() }
        val modelName = args.getString("model") ?: "Gemma4E4B"
        val model = AssistantModel.valueOf(modelName)
        val files = ModelFiles(context)
        assertTrue("$model must already be installed and verified; the eval never downloads or switches models", files.ready(model))
        val tasks = EvalTasks.parse(File(dir, "tasks.jsonl").readLines())
        val replay = ReplayStore(
            frozen = File(dir, "replay").takeIf { it.isDirectory }?.let(ReplayFiles::load) ?: ReplayLayer(),
            overlay = File(dir, "overlay").takeIf { it.isDirectory }?.let(ReplayFiles::load) ?: ReplayLayer(),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val work = File(context.cacheDir, "harness-eval").apply { deleteRecursively(); mkdirs() }
        try {
            DeviceTurnModel(model, files.file(model), context.noBackupFilesDir).use { device ->
                val runner = EvalRunner(RecordingTurnModel(device), replay, { task ->
                    task.newsArchive?.let { NewsArchive.fromJson(File(dir, "fixtures/$it").readText()) } ?: NewsArchive.EMPTY
                }, { context.getString(it) }, scope, model, attachmentInput = { materialize(dir, work, it) })
                runBlocking { for (task in tasks) EvalOutput.writeTrace(out, runner.run(task)) }
            }
        } finally {
            scope.cancel()
            work.deleteRecursively()
        }
        File(out, "run.json").writeText(EvalOutput.meta(tasks.map { it.id }, "current", model.name, "cpu-device")
            .put("tavily_live_calls", replay.liveTavilyCalls).put("replay_misses", replay.misses).toString(2))
    }

    /** A real file through the production [attachmentAnswerInput]: the task's fixture, else its stored text as a UTF-8 .txt. */
    private fun materialize(dir: File, work: File, spec: EvalAttachmentSpec) = run {
        val kind = when (spec.kind) { "pdf" -> AttachmentKind.PDF; "docx" -> AttachmentKind.DOCX; else -> AttachmentKind.TXT }
        val source = spec.file?.let { File(dir, "fixtures/$it") }
        val file = File.createTempFile("eval-", ".bin", work)
        if (source != null) source.copyTo(file, overwrite = true) else {
            require(kind == AttachmentKind.TXT) { "A ${spec.kind} attachment needs a fixture file" }
            file.writeText(spec.pages.joinToString("\n\n"))
        }
        val selected = if (kind == AttachmentKind.PDF) spec.range?.let { PdfPageRange(it.first, it.last) } else null
        attachmentAnswerInput(context, StagedAttachment(kind, file.length(), file, spec.name), spec.name, selected, release = { file.delete() })
    }

    private fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }
}
