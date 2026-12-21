package com.friday.assistant.tools.documents

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.pdf.PdfRenderer
import android.os.*
import kotlinx.serialization.json.*
import java.util.concurrent.Executors

/** Private, isolated native parser. Only a read-only document FD crosses the boundary. */
class IsolatedPdfService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != EXTRACT) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            if (getCallingUid() != applicationInfo.uid) throw SecurityException("Unexpected PDF caller")
            val fd = data.readTypedObject(ParcelFileDescriptor.CREATOR) ?: return false
            val start = data.readInt()
            val limit = data.readInt()
            val callback = data.readStrongBinder()
            data.enforceNoDataAvail()
            worker.execute {
                val result = try {
                    require(Process.isIsolated())
                    require(checkSelfPermission(android.Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
                    require(fd.statSize in 1..MAX_BYTES)
                    require(start >= 1 && limit in 1..20)
                    fd.use {
                        PdfRenderer(it).use { renderer ->
                            require(start <= renderer.pageCount)
                            val pages = mutableListOf<JsonElement>()
                            var remaining = 48_000
                            var truncated = false
                            val end = minOf(renderer.pageCount.toLong(), start.toLong() - 1 + limit).toInt()
                            for (index in start - 1 until end) {
                                renderer.openPage(index).use { page ->
                                    val text = buildString {
                                        for (part in page.textContents) {
                                            if (length >= remaining) { truncated = true; break }
                                            val available = remaining - length
                                            append(part.text.take(available))
                                            if (part.text.length > available) truncated = true
                                            if (length < remaining) append('\n')
                                        }
                                    }.trim()
                                    remaining -= text.length
                                    pages += buildJsonObject {
                                        put("page", index + 1)
                                        put("untrusted_text", text)
                                        put("ocr_required", text.isBlank())
                                    }
                                }
                                if (remaining <= 0) { truncated = true; break }
                            }
                            buildJsonObject {
                                put("success", true)
                                put("page_count", renderer.pageCount)
                                put("pages", JsonArray(pages))
                                put("truncated", truncated || end < renderer.pageCount)
                                put("isolated", true)
                                put("network_permission", false)
                            }.toString()
                        }
                    }
                } catch (_: Exception) {
                    runCatching { fd.close() }
                    buildJsonObject { put("success", false); put("error", "PDF could not be read locally.") }.toString()
                }
                if (callback != null) {
                    val response = Parcel.obtain()
                    try {
                        response.writeString(result)
                        callback.transact(RESULT, response, null, IBinder.FLAG_ONEWAY)
                    } catch (_: RemoteException) {
                        // Caller canceled or died. No document data is persisted.
                    } finally { response.recycle() }
                }
            }
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // Reclaim native parser state promptly, including a timed-out or malformed PDF.
        Process.killProcess(Process.myPid())
        return false
    }

    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }

    companion object {
        const val DESCRIPTOR = "com.friday.assistant.pdf.extract"
        const val EXTRACT = IBinder.FIRST_CALL_TRANSACTION
        const val RESULT = IBinder.FIRST_CALL_TRANSACTION
        const val MAX_BYTES = 32L * 1024 * 1024
    }
}
