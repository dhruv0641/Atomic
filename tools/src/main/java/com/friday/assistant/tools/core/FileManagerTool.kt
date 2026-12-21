package com.friday.assistant.tools.core

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import com.friday.assistant.core.logging.SafeLog
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolCandidate
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.int
import com.friday.assistant.tools.intProp
import com.friday.assistant.tools.long
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class FileEntrySummary(
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val source: String,
    val relativePath: String? = null
)

@Singleton
class FileManagerTool @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "manage_files"
    override val description: String =
        "Search, list recent PDFs/downloads/large files, open, copy, rename, organize, or delete (with confirmation) files using Android MediaStore and user-granted SAF folders."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp(
                "File operation",
                listOf("search", "recent_pdfs", "large_files", "open", "copy", "rename", "organize", "delete", "list_saf_folders")
            ),
            "query" to stringProp("Filename substring or search term"),
            "extension" to stringProp("Optional file extension filter (e.g. pdf, jpg, mp4, txt)"),
            "mime_type" to stringProp("Optional MIME type or prefix (e.g. application/pdf, image/)"),
            "date_filter" to stringProp("Optional date window", listOf("today", "yesterday", "last_7_days", "any")),
            "min_size_mb" to intProp("Minimum file size in MB (default 50 for large_files)"),
            "uri" to stringProp("Target content:// URI for open, copy, rename, or delete"),
            "target_tree_uri" to stringProp("Optional destination SAF tree content:// URI for copy or organize"),
            "new_name" to stringProp("New filename for rename or copy"),
            "limit" to intProp("Maximum files to return (default 10, max 25)")
        ),
        required = listOf("action")
    )
    override val riskLevel: RiskLevel = RiskLevel.LOW
    override val actionCategory: ActionCategory = ActionCategory.DEVICE_CONTROL
    override val requiredPermissions: List<String> = emptyList()
    override val executionStrategy: String = "mediastore_and_saf_documents_contract"
    override val verificationStrategy: String = "content_resolver_state_verify"
    override val knownLimitations: List<String> = listOf(
        "File scope covers Android MediaStore collections (Downloads/Documents/Media) and explicitly user-granted SAF folders; protected /data/data and Android/data remain restricted."
    )
    override val timeoutMs: Long = 15_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult = withContext(Dispatchers.IO) {
        val action = (args.str("action") ?: "search").lowercase()
        when (action) {
            "delete" -> {
                val uriStr = args.str("uri")
                val query = args.str("query")
                if (uriStr.isNullOrBlank() && query.isNullOrBlank()) {
                    return@withContext ToolPreparationResult(
                        readyToConfirmOrExecute = false,
                        resolvedArgs = args,
                        failureMessage = "Specify the file URI or name to delete."
                    )
                }
                val resolvedTarget = if (!uriStr.isNullOrBlank()) {
                    resolveSingleMetadata(uriStr.toUri()) ?: FileEntrySummary(
                        uri = uriStr,
                        displayName = query ?: uriStr.toUri().lastPathSegment ?: "file",
                        mimeType = "*/*",
                        sizeBytes = 0L,
                        modifiedMs = 0L,
                        source = "uri"
                    )
                } else {
                    val found = findMatchingFiles(query = query, extension = args.str("extension"), limit = 5)
                    when {
                        found.isEmpty() -> return@withContext ToolPreparationResult(
                            readyToConfirmOrExecute = false,
                            resolvedArgs = args,
                            failureMessage = "No accessible file found matching '$query'."
                        )
                        found.size == 1 -> found.first()
                        else -> return@withContext ToolPreparationResult(
                            readyToConfirmOrExecute = false,
                            resolvedArgs = args,
                            confirmationSummary = "Multiple files match '$query'. Tap which file to delete:",
                            readBackPrompt = "I found ${found.size} files matching $query. Tap the file you want to delete.",
                            candidates = found.mapIndexed { idx, f ->
                                ToolCandidate(
                                    id = "del_file_$idx",
                                    displayTitle = f.displayName,
                                    subtitle = "${formatBytes(f.sizeBytes)} • ${f.relativePath ?: f.source}",
                                    patchedArgs = buildJsonObject {
                                        put("action", "delete")
                                        put("uri", f.uri)
                                        put("query", f.displayName)
                                    }
                                )
                            }
                        )
                    }
                }
                ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = buildJsonObject {
                        put("action", "delete")
                        put("uri", resolvedTarget.uri)
                        put("query", resolvedTarget.displayName)
                    },
                    confirmationSummary = "Permanently delete file '${resolvedTarget.displayName}' (${formatBytes(resolvedTarget.sizeBytes)})",
                    readBackPrompt = "Should I permanently delete ${resolvedTarget.displayName}? Say yes or tap Confirm.",
                    forceConfirmation = true
                )
            }
            "rename" -> {
                val newName = args.str("new_name")
                if (newName.isNullOrBlank()) {
                    return@withContext ToolPreparationResult(false, args, failureMessage = "Specify the new filename.")
                }
                if (args.str("uri").isNullOrBlank() && args.str("query").isNullOrBlank()) {
                    return@withContext ToolPreparationResult(false, args, failureMessage = "Specify which file to rename.")
                }
                ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = args,
                    confirmationSummary = "Rename file to '$newName'",
                    readBackPrompt = "Rename file to $newName? Say yes or tap Confirm.",
                    forceConfirmation = true
                )
            }
            else -> ToolPreparationResult(readyToConfirmOrExecute = true, resolvedArgs = args)
        }
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult = withContext(Dispatchers.IO) {
        val action = (args.str("action") ?: "search").lowercase()
        when (action) {
            "search" -> handleSearch(args)
            "recent_pdfs" -> handleSearch(
                buildJsonObject {
                    put("action", "search")
                    args.str("query")?.let { put("query", it) }
                    put("extension", "pdf")
                    put("mime_type", "application/pdf")
                    put("date_filter", args.str("date_filter") ?: "last_7_days")
                    put("limit", args.int("limit") ?: 10)
                }
            )
            "large_files" -> handleLargeFiles(args)
            "open" -> handleOpen(args)
            "copy" -> handleCopy(args)
            "rename" -> handleRename(args)
            "organize" -> handleOrganize(args)
            "delete" -> handleDelete(args)
            "list_saf_folders" -> handleListSafFolders()
            else -> ToolExecutionResult(false, """{"success":false,"error":"Unsupported file action '$action'"}""", "Unsupported file action.")
        }
    }

    private fun handleListSafFolders(): ToolExecutionResult {
        val perms = context.contentResolver.persistedUriPermissions
        val list = perms.map { p ->
            buildJsonObject {
                put("uri", p.uri.toString())
                put("read", p.isReadPermission)
                put("write", p.isWritePermission)
                put("persistedTimeMs", p.persistedTime)
            }
        }
        val spoken = if (perms.isEmpty()) {
            "No external SAF folders are currently granted. You can grant a folder in Settings or Diagnostics."
        } else {
            "Friday has access to ${perms.size} user-granted folder${if (perms.size == 1) "" else "s"}."
        }
        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("count", perms.size)
                put("folders", JsonArray(list))
            }.toString(),
            spokenSummary = spoken
        )
    }

    private fun handleSearch(args: JsonObject): ToolExecutionResult {
        val query = args.str("query")
        val ext = args.str("extension")
        val mime = args.str("mime_type")
        val dateFilter = args.str("date_filter") ?: "any"
        val minBytes = args.long("min_size_bytes") ?: (args.int("min_size_mb")?.let { it.toLong() * 1024L * 1024L } ?: 0L)
        val limit = (args.int("limit") ?: 10).coerceIn(1, 25)

        val entries = findMatchingFiles(
            query = query,
            extension = ext,
            mimeType = mime,
            dateFilter = dateFilter,
            minSizeBytes = minBytes,
            limit = limit
        )
        return buildSearchResult(entries, query, ext, dateFilter)
    }

    private fun handleLargeFiles(args: JsonObject): ToolExecutionResult {
        val minMb = (args.int("min_size_mb") ?: 50).coerceAtLeast(1)
        val limit = (args.int("limit") ?: 10).coerceIn(1, 25)
        val entries = findMatchingFiles(
            query = args.str("query"),
            extension = args.str("extension"),
            mimeType = args.str("mime_type"),
            dateFilter = args.str("date_filter") ?: "any",
            minSizeBytes = minMb.toLong() * 1024L * 1024L,
            limit = limit
        ).sortedByDescending { it.sizeBytes }
        return buildSearchResult(entries, query = "files >= ${minMb}MB", extension = null, dateFilter = "any")
    }

    private fun buildSearchResult(
        entries: List<FileEntrySummary>,
        query: String?,
        extension: String?,
        dateFilter: String
    ): ToolExecutionResult {
        val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        val filesJson = entries.map { f ->
            buildJsonObject {
                put("uri", f.uri)
                put("name", f.displayName)
                put("mimeType", f.mimeType)
                put("sizeBytes", f.sizeBytes)
                put("modifiedEpochMs", f.modifiedMs)
                put("source", f.source)
                f.relativePath?.let { put("relativePath", it) }
            }
        }
        val spoken = if (entries.isEmpty()) {
            val desc = listOfNotNull(extension?.uppercase(), query).joinToString(" ").ifBlank { "matching files" }
            "No accessible $desc found${if (dateFilter != "any") " for $dateFilter" else ""}."
        } else {
            val preview = entries.take(3).joinToString("; ") {
                "${it.displayName} (${formatBytes(it.sizeBytes)}, ${dateFmt.format(Date(it.modifiedMs))})"
            }
            "Found ${entries.size} file${if (entries.size == 1) "" else "s"}: $preview."
        }
        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("count", entries.size)
                put("files", JsonArray(filesJson))
            }.toString(),
            spokenSummary = spoken
        )
    }

    private fun handleOpen(args: JsonObject): ToolExecutionResult {
        val targetEntry = resolveSingleTarget(args)
            ?: return ToolExecutionResult(
                false,
                """{"success":false,"error":"No matching file found to open"}""",
                "Could not find an accessible file matching your request."
            )
        val uri = targetEntry.uri.toUri()
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, targetEntry.mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(context.packageManager) == null) {
                return ToolExecutionResult(
                    false,
                    """{"success":false,"error":"No viewer app installed for ${targetEntry.mimeType}"}""",
                    "No installed app can open ${targetEntry.displayName}."
                )
            }
            val outcome = ActivityLaunchHelper.launch(
                context = context,
                label = targetEntry.displayName,
                packageName = null,
                intent = intent,
                notificationId = 4216
            )
            if (outcome.succeeded) {
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", outcome.status.name)
                        put("openedUri", targetEntry.uri)
                        put("name", targetEntry.displayName)
                        put("mimeType", targetEntry.mimeType)
                    }.toString(),
                    spokenSummary = "Opened ${targetEntry.displayName}."
                )
            } else {
                outcome.toToolResult(mapOf("name" to targetEntry.displayName, "mimeType" to targetEntry.mimeType))
            }
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Open file failed: ${t.message}")
            ToolExecutionResult(
                false,
                buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Unable to open file")
                }.toString(),
                "Could not open ${targetEntry.displayName}."
            )
        }
    }

    private fun handleCopy(args: JsonObject): ToolExecutionResult {
        val src = resolveSingleTarget(args)
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Source file not found"}""", "Could not find the source file to copy.")
        val targetTreeStr = args.str("target_tree_uri")
            ?: context.contentResolver.persistedUriPermissions.firstOrNull { it.isWritePermission }?.uri?.toString()
            ?: return ToolExecutionResult(
                false,
                """{"success":false,"error":"No writable SAF folder available"}""",
                "No writable folder is granted. Grant a folder via Storage Access Framework first."
            )
        val targetTreeUri = targetTreeStr.toUri()
        val targetName = args.str("new_name")?.takeIf { it.isNotBlank() } ?: "copy_${src.displayName}"

        return try {
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                targetTreeUri,
                DocumentsContract.getTreeDocumentId(targetTreeUri)
            )
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                src.mimeType.ifBlank { "application/octet-stream" },
                targetName
            ) ?: error("DocumentsContract.createDocument returned null")

            var bytesCopied = 0L
            context.contentResolver.openInputStream(src.uri.toUri())?.use { input ->
                context.contentResolver.openOutputStream(createdUri)?.use { output ->
                    bytesCopied = input.copyTo(output)
                } ?: error("Cannot open destination output stream")
            } ?: error("Cannot open source input stream")

            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("sourceUri", src.uri)
                    put("destinationUri", createdUri.toString())
                    put("name", targetName)
                    put("bytesCopied", bytesCopied)
                }.toString(),
                spokenSummary = "Copied ${src.displayName} as $targetName (${formatBytes(bytesCopied)})."
            )
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Copy file failed: ${t.message}")
            ToolExecutionResult(
                false,
                buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Copy failed")
                }.toString(),
                "Could not copy ${src.displayName}: ${t.message ?: "permission denied"}."
            )
        }
    }

    private fun handleRename(args: JsonObject): ToolExecutionResult {
        val newName = args.str("new_name")?.trim()
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Missing new_name"}""", "Missing new filename.")
        val target = resolveSingleTarget(args)
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Target file not found"}""", "Could not find the file to rename.")
        val uri = target.uri.toUri()

        return try {
            val renamedUri = if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.renameDocument(context.contentResolver, uri, newName)
            } else {
                val values = android.content.ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
                }
                val updated = context.contentResolver.update(uri, values, null, null)
                if (updated > 0) uri else null
            } ?: error("Rename not permitted for this file URI")

            val observed = resolveSingleMetadata(renamedUri)
            val observedName = observed?.displayName ?: newName
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("oldUri", target.uri)
                    put("newUri", renamedUri.toString())
                    put("newName", observedName)
                }.toString(),
                spokenSummary = "Renamed ${target.displayName} to $observedName."
            )
        } catch (t: Throwable) {
            SafeLog.w(TAG, "Rename failed: ${t.message}")
            ToolExecutionResult(
                false,
                buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Rename failed")
                }.toString(),
                "Could not rename ${target.displayName}: ${t.message ?: "denied"}."
            )
        }
    }

    private fun handleOrganize(args: JsonObject): ToolExecutionResult {
        val treeStr = args.str("target_tree_uri")
            ?: context.contentResolver.persistedUriPermissions.firstOrNull { it.isWritePermission }?.uri?.toString()
        if (treeStr.isNullOrBlank()) {
            // Read-only categorization summary over recent Downloads
            val entries = findMatchingFiles(limit = 25)
            val grouped = entries.groupBy { bucketForFile(it) }
            val summaryJson = buildJsonObject {
                grouped.forEach { (bucket, list) -> put(bucket, list.size) }
            }
            val desc = grouped.entries.joinToString(", ") { "${it.value.size} ${it.key}" }.ifBlank { "no files" }
            return ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("mode", "preview_summary")
                    put("totalFiles", entries.size)
                    put("buckets", summaryJson)
                }.toString(),
                spokenSummary = "Categorized ${entries.size} recent files: $desc. Grant a SAF folder to move files into subfolders."
            )
        }

        val treeUri = treeStr.toUri()
        return try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
            val children = listSafChildren(treeUri, rootDocId, maxDepth = 1, maxEntries = 100)
            val existingDirs = mutableMapOf<String, Uri>()
            val filesToMove = mutableListOf<Pair<Uri, FileEntrySummary>>()

            for ((docUri, meta) in children) {
                if (meta.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    existingDirs[meta.displayName] = docUri
                } else {
                    filesToMove += docUri to meta
                }
            }

            var movedCount = 0
            for ((docUri, meta) in filesToMove) {
                val bucket = bucketForFile(meta)
                val destDirUri = existingDirs.getOrPut(bucket) {
                    DocumentsContract.createDocument(
                        context.contentResolver,
                        rootDocUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        bucket
                    ) ?: rootDocUri
                }
                if (destDirUri != rootDocUri) {
                    val moved = runCatching {
                        DocumentsContract.moveDocument(context.contentResolver, docUri, rootDocUri, destDirUri)
                    }.getOrNull()
                    if (moved != null) movedCount++
                }
            }

            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("mode", "saf_organized")
                    put("movedCount", movedCount)
                    put("scannedCount", filesToMove.size)
                }.toString(),
                spokenSummary = "Organized $movedCount of ${filesToMove.size} files into typed subfolders."
            )
        } catch (t: Throwable) {
            ToolExecutionResult(
                false,
                buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Organize failed")
                }.toString(),
                "Could not organize folder: ${t.message ?: "error"}."
            )
        }
    }

    private fun handleDelete(args: JsonObject): ToolExecutionResult {
        val target = resolveSingleTarget(args)
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Target file not found"}""", "Could not find the file to delete.")
        val uri = target.uri.toUri()
        return try {
            val deleted = if (DocumentsContract.isDocumentUri(context, uri)) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
            if (!deleted) {
                return ToolExecutionResult(
                    false,
                    buildJsonObject {
                        put("success", false)
                        put("error", "OS rejected deletion of ${target.displayName}")
                    }.toString(),
                    "Android did not permit deleting ${target.displayName}."
                )
            }
            val stillExists = resolveSingleMetadata(uri) != null
            ToolExecutionResult(
                success = !stillExists,
                outputJson = buildJsonObject {
                    put("success", !stillExists)
                    put("deletedUri", target.uri)
                    put("deletedName", target.displayName)
                }.toString(),
                spokenSummary = if (!stillExists) {
                    "Deleted ${target.displayName}."
                } else {
                    "Deletion could not be verified for ${target.displayName}."
                }
            )
        } catch (t: Throwable) {
            ToolExecutionResult(
                false,
                buildJsonObject {
                    put("success", false)
                    put("error", t.message ?: "Delete failed")
                }.toString(),
                "Could not delete ${target.displayName}: ${t.message ?: "permission denied"}."
            )
        }
    }

    private fun resolveSingleTarget(args: JsonObject): FileEntrySummary? {
        val uriRaw = args.str("uri")
        if (!uriRaw.isNullOrBlank()) {
            val uri = uriRaw.toUri()
            return resolveSingleMetadata(uri) ?: FileEntrySummary(
                uri = uriRaw,
                displayName = args.str("query") ?: uri.lastPathSegment ?: "file",
                mimeType = context.contentResolver.getType(uri) ?: "*/*",
                sizeBytes = 0L,
                modifiedMs = System.currentTimeMillis(),
                source = "uri"
            )
        }
        val query = args.str("query") ?: return null
        return findMatchingFiles(query = query, extension = args.str("extension"), limit = 1).firstOrNull()
    }

    private fun resolveSingleMetadata(uri: Uri): FileEntrySummary? =
        runCatching {
            val projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val name = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "file"
                val size = if (!cursor.isNull(1)) cursor.getLong(1) else 0L
                val mime = cursor.getString(2)?.takeIf { it.isNotBlank() }
                    ?: context.contentResolver.getType(uri)
                    ?: "*/*"
                val modSec = if (!cursor.isNull(3)) cursor.getLong(3) else 0L
                FileEntrySummary(
                    uri = uri.toString(),
                    displayName = name,
                    mimeType = mime,
                    sizeBytes = size,
                    modifiedMs = if (modSec > 10_000_000_000L) modSec else modSec * 1000L,
                    source = uri.scheme ?: "content"
                )
            }
        }.getOrNull()

    fun findMatchingFiles(
        query: String? = null,
        extension: String? = null,
        mimeType: String? = null,
        dateFilter: String = "any",
        minSizeBytes: Long = 0L,
        limit: Int = 10
    ): List<FileEntrySummary> {
        val (minModifiedMs, maxModifiedMs) = resolveDateRange(dateFilter)
        val extNorm = extension?.trim()?.lowercase()?.removePrefix(".")
        val queryNorm = query?.trim()?.lowercase()
        val mimeNorm = mimeType?.trim()?.lowercase()

        val results = LinkedHashMap<String, FileEntrySummary>()

        // 1. Query MediaStore.Downloads & MediaStore.Files
        val mediaCollections = listOf(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI to "downloads",
            MediaStore.Files.getContentUri("external") to "mediastore"
        )
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.RELATIVE_PATH
        )

        for ((collectionUri, sourceName) in mediaCollections) {
            if (results.size >= limit * 2) break
            runCatching {
                context.contentResolver.query(
                    collectionUri,
                    projection,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)

                    var scanned = 0
                    while (cursor.moveToNext() && scanned < 250 && results.size < limit * 2) {
                        scanned++
                        if (idIdx < 0 || nameIdx < 0) continue
                        val id = cursor.getLong(idIdx)
                        val name = cursor.getString(nameIdx)?.trim().orEmpty()
                        if (name.isEmpty()) continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                        val modMs = modSec * 1000L
                        val rel = if (relIdx >= 0) cursor.getString(relIdx) else null

                        if (matchesFilters(name, mime, size, modMs, queryNorm, extNorm, mimeNorm, minModifiedMs, maxModifiedMs, minSizeBytes)) {
                            val itemUri = ContentUris.withAppendedId(collectionUri, id).toString()
                            results.putIfAbsent(
                                itemUri,
                                FileEntrySummary(
                                    uri = itemUri,
                                    displayName = name,
                                    mimeType = mime.ifBlank { guessMimeType(name) },
                                    sizeBytes = size,
                                    modifiedMs = modMs,
                                    source = sourceName,
                                    relativePath = rel
                                )
                            )
                        }
                    }
                }
            }
        }

        // 2. Traverse persisted SAF folders
        for (perm in context.contentResolver.persistedUriPermissions) {
            if (!perm.isReadPermission) continue
            runCatching {
                val treeDocId = DocumentsContract.getTreeDocumentId(perm.uri)
                val children = listSafChildren(perm.uri, treeDocId, maxDepth = 2, maxEntries = 150)
                for ((docUri, meta) in children) {
                    if (meta.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    if (matchesFilters(meta.displayName, meta.mimeType, meta.sizeBytes, meta.modifiedMs, queryNorm, extNorm, mimeNorm, minModifiedMs, maxModifiedMs, minSizeBytes)) {
                        results.putIfAbsent(docUri.toString(), meta)
                    }
                }
            }
        }

        return results.values
            .sortedByDescending { it.modifiedMs }
            .take(limit)
    }

    private fun listSafChildren(
        treeUri: Uri,
        parentDocId: String,
        maxDepth: Int,
        maxEntries: Int,
        currentDepth: Int = 0
    ): List<Pair<Uri, FileEntrySummary>> {
        if (currentDepth >= maxDepth) return emptyList()
        val out = mutableListOf<Pair<Uri, FileEntrySummary>>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

                while (cursor.moveToNext() && out.size < maxEntries) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else continue
                    val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    val modMs = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out += docUri to FileEntrySummary(
                        uri = docUri.toString(),
                        displayName = name,
                        mimeType = mime.ifBlank { guessMimeType(name) },
                        sizeBytes = size,
                        modifiedMs = modMs,
                        source = "saf"
                    )
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR && currentDepth + 1 < maxDepth) {
                        out += listSafChildren(treeUri, docId, maxDepth, maxEntries - out.size, currentDepth + 1)
                    }
                }
            }
        }
        return out
    }

    private fun matchesFilters(
        name: String,
        mime: String,
        size: Long,
        modifiedMs: Long,
        queryNorm: String?,
        extNorm: String?,
        mimeNorm: String?,
        minModifiedMs: Long?,
        maxModifiedMs: Long?,
        minSizeBytes: Long
    ): Boolean {
        if (!queryNorm.isNullOrBlank() && !name.lowercase().contains(queryNorm)) return false
        if (!extNorm.isNullOrBlank() && !name.lowercase().endsWith(".$extNorm")) return false
        if (!mimeNorm.isNullOrBlank() && !mime.lowercase().startsWith(mimeNorm) && !mime.lowercase().contains(mimeNorm)) {
            if (!(mimeNorm == "application/pdf" && name.lowercase().endsWith(".pdf"))) return false
        }
        if (minSizeBytes > 0L && size < minSizeBytes) return false
        if (minModifiedMs != null && modifiedMs < minModifiedMs) return false
        if (maxModifiedMs != null && modifiedMs > maxModifiedMs) return false
        return true
    }

    private fun bucketForFile(entry: FileEntrySummary): String {
        val name = entry.displayName.lowercase()
        val mime = entry.mimeType.lowercase()
        return when {
            name.endsWith(".pdf") || mime == "application/pdf" -> "PDFs"
            mime.startsWith("image/") || name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") -> "Images"
            mime.startsWith("audio/") || name.endsWith(".mp3") || name.endsWith(".wav") -> "Audio"
            mime.startsWith("video/") || name.endsWith(".mp4") -> "Videos"
            name.endsWith(".zip") || name.endsWith(".rar") || name.endsWith(".tar") -> "Archives"
            name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".txt") || name.endsWith(".md") -> "Documents"
            else -> "Other"
        }
    }

    private fun guessMimeType(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".txt") -> "text/plain"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".mp3") -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private const val TAG = "FileManagerTool"

        fun resolveDateRange(dateFilter: String, nowMs: Long = System.currentTimeMillis()): Pair<Long?, Long?> {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val startOfToday = cal.timeInMillis
            return when (dateFilter.lowercase()) {
                "today" -> startOfToday to nowMs
                "yesterday" -> (startOfToday - 86_400_000L) to (startOfToday - 1L)
                "last_7_days" -> (nowMs - 7L * 86_400_000L) to nowMs
                else -> null to null
            }
        }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "$bytes B"
        }
    }
}
