package com.friday.assistant.tools.documents

import android.content.*
import android.net.Uri
import android.os.*
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class IsolatedPdfClient @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val mutex = Mutex()

    suspend fun extract(uri: Uri, startPage: Int, pageLimit: Int): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("PDF unavailable")
            fd.use {
                require(fd.statSize in 1..IsolatedPdfService.MAX_BYTES)
                val connected = CompletableDeferred<IBinder>()
                val completed = CompletableDeferred<String>()
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.complete(service) }
                    override fun onServiceDisconnected(name: ComponentName) {
                        completed.completeExceptionally(IllegalStateException("PDF worker stopped"))
                    }
                    override fun onBindingDied(name: ComponentName) {
                        connected.completeExceptionally(IllegalStateException("PDF worker unavailable"))
                        completed.completeExceptionally(IllegalStateException("PDF worker unavailable"))
                    }
                    override fun onNullBinding(name: ComponentName) { onBindingDied(name) }
                }
                val callback = object : Binder() {
                    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                        if (code != IsolatedPdfService.RESULT) return super.onTransact(code, data, reply, flags)
                        completed.complete(data.readString() ?: error("Missing PDF result"))
                        return true
                    }
                }
                var bound = false
                try {
                    withTimeout(15_000L) {
                        bound = context.bindIsolatedService(Intent(context, IsolatedPdfService::class.java),
                            Context.BIND_AUTO_CREATE, java.util.UUID.randomUUID().toString().replace("-", "_"),
                            context.mainExecutor, connection)
                        check(bound) { "PDF worker unavailable" }
                        val service = connected.await()
                        val request = Parcel.obtain()
                        try {
                            request.writeInterfaceToken(IsolatedPdfService.DESCRIPTOR)
                            request.writeTypedObject(fd, 0)
                            request.writeInt(startPage)
                            request.writeInt(pageLimit)
                            request.writeStrongBinder(callback)
                            check(service.transact(IsolatedPdfService.EXTRACT, request, null, IBinder.FLAG_ONEWAY))
                        } finally { request.recycle() }
                        completed.await()
                    }
                } finally {
                    if (bound) runCatching { context.unbindService(connection) }
                }
            }
        }
    }
}
