package com.galaxyrio.gracelauncher.assistant

import android.app.Application
import android.app.Service
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.BadParcelableException
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

/** Non-exported, same UID, dedicated :attachment_provider process; accepts no paths or PIDs. */
class AttachmentProviderService : Service() {
    private val started = AtomicBoolean()
    private val stopping = AtomicBoolean()
    private val signal = CancellationSignal()
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val terminate = Runnable {
        // Fail closed if someone wires this service into the main process by mistake.
        if (Application.getProcessName() == "$packageName:attachment_provider") Process.killProcess(Process.myPid())
        else stopSelf()
    }

    override fun onCreate() {
        super.onCreate()
        if (Application.getProcessName() != "$packageName:attachment_provider") { stopSelf(); return }
        main.postDelayed(terminate, ATTACHMENT_PROVIDER_DEADLINE_MS)
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (Application.getProcessName() != "$packageName:attachment_provider") return null
        return object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PROVIDER_COPY && code != PROVIDER_CANCEL) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != Process.myUid()) return false
            data.enforceInterface(PROVIDER_INTERFACE)
            if (code == PROVIDER_CANCEL) {
                if (data.dataAvail() != 0) throw BadParcelableException("Unexpected trailing attachment provider data")
                stopWorker()
                return true
            }
            if (data.dataSize() > 20_000 || !started.compareAndSet(false, true)) { stopWorker(); return true }
            var output: ParcelFileDescriptor? = null
            try {
                val uri = data.readString() ?: error("Missing URI")
                check(uri.length <= 8192)
                output = data.readFileDescriptor() ?: error("Missing output")
                val callback = data.readStrongBinder() ?: error("Missing callback")
                 if (data.dataAvail() != 0) throw BadParcelableException("Unexpected trailing attachment provider data")
                val fd = output
                val stat = Os.fstat(fd.fileDescriptor)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == 0L)
                // shortcut: API 28–29 lack a public FD mode query; revisit if this service accepts other UIDs.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    check((Os.fcntlInt(fd.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE) == OsConstants.O_WRONLY)
                }
                executor.execute {
                    try {
                        val result = AttachmentIntake(ProviderSource(contentResolver, signal), cacheDir, packageName).use { intake ->
                            runBlocking { intake.copyProviderTo(uri) { ParcelFileDescriptor.AutoCloseOutputStream(fd) } }
                        }
                        val done = Parcel.obtain()
                        try {
                            done.writeInterfaceToken(PROVIDER_INTERFACE)
                            val copied = result as? ProviderCopyResult.Copied
                            done.writeInt(copied?.kind?.ordinal ?: -1)
                            done.writeLong(copied?.size ?: -1)
                            done.writeString(copied?.displayName)
                            done.writeInt((result as? ProviderCopyResult.Failed)?.reason?.ordinal ?: -1)
                            callback.transact(PROVIDER_DONE, done, null, IBinder.FLAG_ONEWAY)
                        } finally { done.recycle() }
                    } catch (_: Exception) {
                        stopWorker()
                    } finally { fd.close() }
                }
                output = null
            } catch (_: Exception) {
                stopWorker()
            } finally { output?.close() }
            return true
        }
        }
    }

    private fun stopWorker() {
        if (!stopping.compareAndSet(false, true)) return
        // CancellationSignal itself may make a blocked remote Binder call; never await it.
        Thread({ runCatching { signal.cancel() } }, "attachment-provider-cancel").start()
        main.postDelayed(terminate, 100)
    }

    override fun onUnbind(intent: Intent?): Boolean { stopWorker(); return false }
    override fun onDestroy() { stopWorker(); executor.shutdownNow(); super.onDestroy() }
}

private class ProviderSource(private val resolver: ContentResolver, private val signal: CancellationSignal) : AttachmentContentSource {
    override fun getType(uri: String): String? = resolver.getType(Uri.parse(uri))
    override fun getDisplayName(uri: String): String? =
        resolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    override fun open(uri: String): InputStream? =
        resolver.openAssetFileDescriptor(Uri.parse(uri), "r", signal)?.createInputStream()
}
