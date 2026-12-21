package com.friday.assistant.tools.core

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.tools.FridayTool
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
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CalendarTool @Inject constructor(
    @ApplicationContext private val context: Context
) : FridayTool {

    override val name: String = "manage_calendar"
    override val description: String = "List upcoming calendar events, check scheduling conflicts, or create a new calendar event."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "action" to stringProp(
                "Operation: list_upcoming, check_conflicts, or create_event",
                listOf("list_upcoming", "check_conflicts", "create_event")
            ),
            "hours_ahead" to intProp("Hours ahead to search for upcoming events (default 24)"),
            "title" to stringProp("Event title when creating an event"),
            "start_epoch_ms" to intProp("Start timestamp in epoch milliseconds (optional; defaults to +1 hour)"),
            "duration_minutes" to intProp("Duration in minutes (default 60)")
        ),
        required = listOf("action")
    )
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.READ_INFO
    override val requiredPermissions: List<String> = listOf(Manifest.permission.READ_CALENDAR)
    override val allowsDegradedPermissionExecution: Boolean = true
    override val timeoutMs: Long = 5_000L

    private data class CalendarEventItem(
        val title: String,
        val beginMs: Long,
        val endMs: Long,
        val location: String
    )

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val action = (args.str("action") ?: "list_upcoming").lowercase()
        if (action == "create_event") {
            val title = args.str("title") ?: "Friday Event"
            val startMs = args.long("start_epoch_ms") ?: (System.currentTimeMillis() + 3_600_000L)
            val durationMin = (args.int("duration_minutes") ?: 60).coerceIn(5, 1440)
            val endMs = startMs + durationMin * 60_000L
            val conflicts = queryWindowEvents(startMs, endMs).getOrNull().orEmpty()
            if (conflicts.isNotEmpty()) {
                val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
                val names = conflicts.take(2).joinToString(" and ") { "${it.title} (${fmt.format(Date(it.beginMs))})" }
                return ToolPreparationResult(
                    readyToConfirmOrExecute = true,
                    resolvedArgs = args,
                    confirmationSummary = "Create event '$title' despite conflict with $names",
                    readBackPrompt = "You already have $names at that time. Should I still create $title? Say yes or tap Confirm.",
                    forceConfirmation = true
                )
            }
        }
        return ToolPreparationResult(readyToConfirmOrExecute = true, resolvedArgs = args)
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult = withContext(Dispatchers.IO) {
        val action = (args.str("action") ?: "list_upcoming").lowercase()
        when (action) {
            "list_upcoming" -> listUpcoming(args.int("hours_ahead") ?: 24)
            "check_conflicts" -> checkConflicts(args)
            "create_event" -> createEvent(args)
            else -> ToolExecutionResult(false, """{"success":false,"error":"Unknown calendar action"}""", "Unknown calendar action.")
        }
    }

    private fun checkConflicts(args: JsonObject): ToolExecutionResult {
        if (!hasReadPermission()) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"READ_CALENDAR permission not granted"}""",
                spokenSummary = "Calendar permission is not granted. Enable Calendar access in Permissions to check conflicts."
            )
        }
        val startMs = args.long("start_epoch_ms") ?: (System.currentTimeMillis() + 3_600_000L)
        val durationMin = (args.int("duration_minutes") ?: 60).coerceIn(5, 1440)
        val endMs = startMs + durationMin * 60_000L
        val fmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())

        return queryWindowEvents(startMs, endMs).fold(
            onSuccess = { events ->
                val conflictsJson = events.map { ev ->
                    buildJsonObject {
                        put("title", ev.title)
                        put("beginEpochMs", ev.beginMs)
                        put("endEpochMs", ev.endMs)
                        if (ev.location.isNotBlank()) put("location", ev.location)
                    }
                }
                val summary = if (events.isEmpty()) {
                    "You are free between ${fmt.format(Date(startMs))} and ${fmt.format(Date(endMs))}."
                } else {
                    val desc = events.take(3).joinToString("; ") { "${it.title} at ${fmt.format(Date(it.beginMs))}" }
                    "Found ${events.size} conflict${if (events.size == 1) "" else "s"}: $desc."
                }
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("hasConflict", events.isNotEmpty())
                        put("conflictCount", events.size)
                        put("conflicts", JsonArray(conflictsJson))
                    }.toString(),
                    spokenSummary = summary
                )
            },
            onFailure = { err ->
                ToolExecutionResult(
                    success = false,
                    outputJson = """{"success":false,"error":"${err.message ?: "Calendar conflict check failed"}"}""",
                    spokenSummary = "Could not check calendar availability."
                )
            }
        )
    }

    private fun listUpcoming(hoursAhead: Int): ToolExecutionResult {
        if (!hasReadPermission()) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"READ_CALENDAR permission not granted"}""",
                spokenSummary = "Calendar permission is not granted. You can enable it in Permissions."
            )
        }

        val now = System.currentTimeMillis()
        val end = now + hoursAhead.coerceIn(1, 720) * 3_600_000L
        val fmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())

        return queryWindowEvents(now, end).fold(
            onSuccess = { items ->
                val events = items.map { ev ->
                    buildJsonObject {
                        put("title", ev.title)
                        put("beginEpochMs", ev.beginMs)
                        put("endEpochMs", ev.endMs)
                        if (ev.location.isNotBlank()) put("location", ev.location)
                    }
                }
                val summaries = items.map { "${it.title} at ${fmt.format(Date(it.beginMs))}" }
                val spoken = if (summaries.isEmpty()) {
                    "You have no upcoming events in the next $hoursAhead hours."
                } else {
                    "Upcoming events: ${summaries.take(3).joinToString("; ")}."
                }
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("count", events.size)
                        put("events", JsonArray(events))
                    }.toString(),
                    spokenSummary = spoken
                )
            },
            onFailure = { err ->
                ToolExecutionResult(
                    success = false,
                    outputJson = """{"success":false,"error":"${err.message ?: "Calendar query failed"}"}""",
                    spokenSummary = "Could not read your calendar."
                )
            }
        )
    }

    private fun queryWindowEvents(startMs: Long, endMs: Long): Result<List<CalendarEventItem>> {
        if (!hasReadPermission()) return Result.success(emptyList())
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(startMs.toString())
            .appendPath(endMs.toString())
            .build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION
        )
        return runCatching {
            val items = mutableListOf<CalendarEventItem>()
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
                val beginIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
                val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)
                val locIdx = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_LOCATION)
                while (cursor.moveToNext() && items.size < 15) {
                    val title = cursor.getString(titleIdx)?.trim().orEmpty().ifBlank { "Untitled event" }
                    val begin = cursor.getLong(beginIdx)
                    val end = cursor.getLong(endIdx)
                    val loc = cursor.getString(locIdx)?.trim().orEmpty()
                    items += CalendarEventItem(title, begin, end, loc)
                }
            }
            items
        }
    }

    private fun createEvent(args: JsonObject): ToolExecutionResult {
        val title = args.str("title") ?: "Friday Event"
        val startMs = args.long("start_epoch_ms") ?: (System.currentTimeMillis() + 3_600_000L)
        val durationMin = (args.int("duration_minutes") ?: 60).coerceIn(5, 1440)
        val endMs = startMs + durationMin * 60_000L

        val hasWrite = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        val hasRead = hasReadPermission()
        val conflicts = if (hasRead) queryWindowEvents(startMs, endMs).getOrNull().orEmpty() else emptyList()

        if (hasWrite && hasRead) {
            val calendarId = findPrimaryCalendarId()
            if (calendarId != null) {
                val values = ContentValues().apply {
                    put(CalendarContract.Events.DTSTART, startMs)
                    put(CalendarContract.Events.DTEND, endMs)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.CALENDAR_ID, calendarId)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                }
                val inserted = runCatching {
                    context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                }.getOrNull()
                if (inserted != null) {
                    val conflictNote = if (conflicts.isNotEmpty()) {
                        " Note: overlaps with ${conflicts.first().title}."
                    } else ""
                    return ToolExecutionResult(
                        success = true,
                        outputJson = buildJsonObject {
                            put("success", true)
                            put("eventUri", inserted.toString())
                            put("title", title)
                            put("conflictCount", conflicts.size)
                        }.toString(),
                        spokenSummary = "Added calendar event: $title.$conflictNote"
                    )
                }
            }
        }

        return runCatching {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val outcome = ActivityLaunchHelper.launch(
                context = context,
                label = "calendar draft for $title",
                packageName = null,
                intent = intent,
                notificationId = 4209
            )
            if (outcome.succeeded) {
                ToolExecutionResult(
                    success = true,
                    outputJson = buildJsonObject {
                        put("success", true)
                        put("status", outcome.status.name)
                        put("openedDraft", true)
                        put("title", title)
                        put("conflictCount", conflicts.size)
                    }.toString(),
                    spokenSummary = "Opened calendar draft for $title."
                )
            } else {
                outcome.toToolResult(mapOf("title" to title))
            }
        }.getOrElse { t ->
            ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"${t.message ?: "Calendar insert failed"}"}""",
                spokenSummary = "Could not create calendar event."
            )
        }
    }

    private fun hasReadPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    private fun findPrimaryCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY
        )
        return runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                null
            )?.use { cursor ->
                var firstId: Long? = null
                val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars._ID)
                val primaryIdx = cursor.getColumnIndexOrThrow(CalendarContract.Calendars.IS_PRIMARY)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    if (firstId == null) firstId = id
                    if (cursor.getInt(primaryIdx) == 1) return@use id
                }
                firstId
            }
        }.getOrNull()
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
