package com.galaxyrio.gracelauncher.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.BadParcelableException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Shared by every chat/intake instance in the app process.
@Volatile private var androidProviderWorker: AttachmentProviderWorker? = null
internal fun androidAttachmentProviderWorker(context: Context): AttachmentProviderWorker =
    androidProviderWorker ?: synchronized(AttachmentProviderWorker::class.java) {
        androidProviderWorker ?: AttachmentProviderWorker({ AndroidAttachmentProviderProcess(context) })
            .also { androidProviderWorker = it }
    }

internal const val PROVIDER_INTERFACE = "com.galaxyrio.gracelauncher.AttachmentProvider"
internal const val PROVIDER_COPY = IBinder.FIRST_CALL_TRANSACTION
internal const val PROVIDER_CANCEL = IBinder.FIRST_CALL_TRANSACTION + 1
internal const val PROVIDER_DONE = IBinder.FIRST_CALL_TRANSACTION + 2

/** The main process does only one-way IPC and regular-file I/O, never provider Binder or pipe I/O. */
private class AndroidAttachmentProviderProcess(private val app: Context) : AttachmentProviderProcess {
    override val stopped = CompletableDeferred<Unit>()
    private val result = CompletableDeferred<ProviderCopyResult>()
    private val main = Handler(Looper.getMainLooper())
    private var remote: IBinder? = null
    private var bound = false
    private var closed = false
    private var output: ParcelFileDescriptor? = null
    private var selectedUri: String? = null
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PROVIDER_DONE) return super.onTransact(code, data, reply, flags)
            if (getCallingUid() != Process.myUid()) return false
            data.enforceInterface(PROVIDER_INTERFACE)
            val kind = data.readInt()
            val size = data.readLong()
            val displayName = sanitizeAttachmentDisplayName(data.readString())
            val failure = data.readInt()
            if (data.dataAvail() != 0) throw BadParcelableException("Unexpected trailing attachment provider data")
            val value = if (kind in AttachmentKind.entries.indices && size in 0..AttachmentIntake.BINARY_LIMIT_BYTES) {
                ProviderCopyResult.Copied(AttachmentKind.entries[kind], size, displayName)
            } else {
                ProviderCopyResult.Failed(AttachmentIntakeFailure.entries.getOrNull(failure) ?: AttachmentIntakeFailure.UNREADABLE)
            }
            result.complete(value)
            return true
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            remote = service
            try {
                service.linkToDeath({
                    stopped.complete(Unit)
                    result.complete(ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE))
                }, 0)
                if (closed) { stopOnMain(); return }
                val request = Parcel.obtain()
                try {
                    request.writeInterfaceToken(PROVIDER_INTERFACE)
                    request.writeString(checkNotNull(selectedUri))
                    request.writeFileDescriptor(checkNotNull(output).fileDescriptor)
                    request.writeStrongBinder(callback)
                    check(service.transact(PROVIDER_COPY, request, null, IBinder.FLAG_ONEWAY))
                } finally { request.recycle() }
            } catch (_: Exception) {
                if (!service.isBinderAlive) stopped.complete(Unit)
                result.complete(ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE))
            }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            stopped.complete(Unit)
            result.complete(ProviderCopyResult.Failed(AttachmentIntakeFailure.UNREADABLE))
        }
        override fun onBindingDied(name: ComponentName) { detachFailedBinding(); onServiceDisconnected(name) }
        override fun onNullBinding(name: ComponentName) { detachFailedBinding(); onServiceDisconnected(name) }
    }

    private fun detachFailedBinding() {
        if (bound) try { app.unbindService(connection) } catch (_: IllegalArgumentException) { }
        bound = false
    }

    override suspend fun copy(uri: String, destination: File): ProviderCopyResult {
        try {
            withContext(Dispatchers.IO) {
                output = ParcelFileDescriptor.open(destination, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
            }
            withContext(Dispatchers.Main.immediate) {
                selectedUri = uri
                bound = app.bindService(Intent(app, AttachmentProviderService::class.java), connection, Context.BIND_AUTO_CREATE)
                if (!bound) { stopped.complete(Unit); error("Worker unavailable") }
            }
            return result.await()
        } finally {
            // Only a duplicate regular-file FD is held remotely; closing here never calls a provider.
            output?.close()
            output = null
        }
    }

    override fun close() { main.post { closed = true; stopOnMain() } }

    private fun stopOnMain() {
        val service = remote
        if (service != null) {
            val request = Parcel.obtain()
            try {
                request.writeInterfaceToken(PROVIDER_INTERFACE)
                service.transact(PROVIDER_CANCEL, request, null, IBinder.FLAG_ONEWAY)
            } catch (_: Exception) { if (!service.isBinderAlive) stopped.complete(Unit) }
            finally { request.recycle() }
            if (bound) {
                try { app.unbindService(connection) } catch (_: IllegalArgumentException) { }
                bound = false
            }
        } else if (!bound) {
            stopped.complete(Unit)
        }
        // If still binding, onServiceConnected cancels before submitting any URI.
        selectedUri = null
    }
}
