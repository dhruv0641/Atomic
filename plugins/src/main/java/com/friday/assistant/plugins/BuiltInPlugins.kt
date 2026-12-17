package com.friday.assistant.plugins

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import com.friday.assistant.core.logging.SecretRedactor
import com.friday.assistant.core.safety.ActionCategory
import com.friday.assistant.core.safety.RiskLevel
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText
import com.friday.assistant.tools.FridayTool
import com.friday.assistant.tools.ToolExecutionResult
import com.friday.assistant.tools.ToolPreparationResult
import com.friday.assistant.tools.ToolVerificationResult
import com.friday.assistant.tools.objectSchema
import com.friday.assistant.tools.str
import com.friday.assistant.tools.stringProp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow
import kotlin.math.roundToLong

@Singleton
class CalculatorPlugin @Inject constructor() : FridayPlugin {
    override val pluginId: String = "builtin.calculator"
    override val displayName: String = "Calculator & Unit Converter"
    override val description: String = "Evaluates arithmetic expressions and common unit conversions locally."
    override val version: String = "1.0.0"
    override val defaultEnabled: Boolean = true

    private val calculateTool = CalculateMathTool()
    override fun tools(): List<FridayTool> = listOf(calculateTool)
}

class CalculateMathTool : FridayTool {
    override val name: String = "plugin_calculate"
    override val description: String = "Evaluate a math expression or unit conversion (e.g. '15 * 24 + 8', '10 km to miles', '37 c to f')."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "expression" to stringProp("Arithmetic expression or simple unit conversion")
        ),
        required = listOf("expression")
    )
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.PLUGIN_TOOL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 3_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val rawExpr = args.str("expression").orEmpty().trim()
        if (rawExpr.isBlank()) {
            return ToolExecutionResult(
                success = false,
                outputJson = """{"success":false,"error":"Empty expression"}""",
                spokenSummary = "Please provide a math expression or conversion."
            )
        }
        return try {
            val formatted = evaluateExpressionOrConversion(rawExpr)
            ToolExecutionResult(
                success = true,
                outputJson = buildJsonObject {
                    put("success", true)
                    put("expression", rawExpr)
                    put("result", formatted)
                }.toString(),
                spokenSummary = "$rawExpr equals $formatted."
            )
        } catch (e: Exception) {
            ToolExecutionResult(
                success = false,
                outputJson = buildJsonObject {
                    put("success", false)
                    put("error", e.message ?: "Invalid expression")
                }.toString(),
                spokenSummary = "Could not evaluate $rawExpr."
            )
        }
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)

    companion object {
        private val unitRegex = Regex(
            """^\s*(-?\d+(?:\.\d+)?)\s*(km|kilometers?|mi|miles?|m|meters?|cm|inch|inches|kg|kilograms?|lb|lbs|pounds?|c|celsius|f|fahrenheit)\s+(?:to|in)\s+(km|kilometers?|mi|miles?|m|meters?|cm|inch|inches|kg|kilograms?|lb|lbs|pounds?|c|celsius|f|fahrenheit)\s*$""",
            RegexOption.IGNORE_CASE
        )

        fun evaluateExpressionOrConversion(raw: String): String {
            unitRegex.matchEntire(raw)?.let { m ->
                val v = m.groupValues[1].toDouble()
                val from = normalizeUnit(m.groupValues[2])
                val to = normalizeUnit(m.groupValues[3])
                val converted = convertUnit(v, from, to)
                return "${formatDouble(converted)} $to"
            }
            val value = ArithmeticParser(raw).parse()
            return formatDouble(value)
        }

        private fun normalizeUnit(u: String): String = when (u.lowercase()) {
            "km", "kilometer", "kilometers" -> "km"
            "mi", "mile", "miles" -> "miles"
            "m", "meter", "meters" -> "m"
            "cm" -> "cm"
            "inch", "inches" -> "inches"
            "kg", "kilogram", "kilograms" -> "kg"
            "lb", "lbs", "pound", "pounds" -> "lb"
            "c", "celsius" -> "C"
            "f", "fahrenheit" -> "F"
            else -> u
        }

        private fun convertUnit(v: Double, from: String, to: String): Double {
            if (from == to) return v
            return when (from to to) {
                "km" to "miles" -> v * 0.621371
                "miles" to "km" -> v / 0.621371
                "m" to "km" -> v / 1000.0
                "km" to "m" -> v * 1000.0
                "cm" to "inches" -> v / 2.54
                "inches" to "cm" -> v * 2.54
                "kg" to "lb" -> v * 2.20462
                "lb" to "kg" -> v / 2.20462
                "C" to "F" -> (v * 9.0 / 5.0) + 32.0
                "F" to "C" -> (v - 32.0) * 5.0 / 9.0
                else -> throw IllegalArgumentException("Unsupported conversion $from -> $to")
            }
        }

        private fun formatDouble(value: Double): String {
            if (value.isNaN() || value.isInfinite()) throw IllegalArgumentException("Math overflow")
            val rounded = value.roundToLong()
            return if (kotlin.math.abs(value - rounded) < 1e-9) {
                rounded.toString()
            } else {
                String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
            }
        }
    }

    private class ArithmeticParser(private val expr: String) {
        private var pos = 0

        fun parse(): Double {
            val result = parseExpr()
            skipSpaces()
            if (pos < expr.length) {
                throw IllegalArgumentException("Unexpected '${expr[pos]}'")
            }
            return result
        }

        private fun parseExpr(): Double {
            var x = parseTerm()
            while (true) {
                skipSpaces()
                x = when {
                    match('+') -> x + parseTerm()
                    match('-') -> x - parseTerm()
                    else -> return x
                }
            }
        }

        private fun parseTerm(): Double {
            var x = parsePower()
            while (true) {
                skipSpaces()
                x = when {
                    match('*') || match('x') || match('×') -> x * parsePower()
                    match('/') || match('÷') -> {
                        val d = parsePower()
                        if (d == 0.0) throw IllegalArgumentException("Division by zero")
                        x / d
                    }
                    match('%') -> x % parsePower()
                    else -> return x
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseFactor()
            skipSpaces()
            return if (match('^')) base.pow(parsePower()) else base
        }

        private fun parseFactor(): Double {
            skipSpaces()
            if (match('+')) return parseFactor()
            if (match('-')) return -parseFactor()
            if (match('(')) {
                val x = parseExpr()
                skipSpaces()
                if (!match(')')) throw IllegalArgumentException("Missing ')'")
                return x
            }
            val start = pos
            while (pos < expr.length && (expr[pos].isDigit() || expr[pos] == '.')) {
                pos++
            }
            if (pos == start) throw IllegalArgumentException("Expected number")
            return expr.substring(start, pos).toDouble()
        }

        private fun skipSpaces() {
            while (pos < expr.length && expr[pos].isWhitespace()) pos++
        }

        private fun match(ch: Char): Boolean {
            if (pos < expr.length && expr[pos].lowercaseChar() == ch.lowercaseChar()) {
                pos++
                return true
            }
            return false
        }
    }
}

@Singleton
class DeviceDiagnosticsPlugin @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayPlugin {
    override val pluginId: String = "builtin.device_status"
    override val displayName: String = "Device & Battery Diagnostics"
    override val description: String = "Reads live battery level, charging state, network status, RAM, and storage."
    override val version: String = "1.0.0"
    override val defaultEnabled: Boolean = true

    private val tool = DeviceStatusTool(context)
    override fun tools(): List<FridayTool> = listOf(tool)
}

class DeviceStatusTool(
    private val context: Context
) : FridayTool {
    override val name: String = "plugin_device_status"
    override val description: String = "Read live device battery level, charging state, network connectivity, free RAM, and storage."
    override val jsonSchema: JsonObject = objectSchema(emptyMap())
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.PLUGIN_TOOL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 4_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) } }.getOrNull()
        val network = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> "Connected"
        }

        val am = context.getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val availRamMb = memInfo.availMem / (1024L * 1024L)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val freeStorageGb = statFs.availableBytes / (1024.0 * 1024.0 * 1024.0)

        val summary = buildString {
            if (pct >= 0) {
                append("Battery is $pct%")
                append(if (charging) " and charging. " else ". ")
            }
            append("Network: $network. ")
            append("Available RAM: $availRamMb MB. ")
            append(String.format(Locale.US, "Free storage: %.1f GB.", freeStorageGb))
        }

        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("batteryPercent", pct)
                put("charging", charging)
                put("network", network)
                put("availableRamMb", availRamMb)
                put("freeStorageGb", String.format(Locale.US, "%.1f", freeStorageGb).toDouble())
            }.toString(),
            spokenSummary = summary
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}

@Singleton
class ClipboardPlugin @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FridayPlugin {
    override val pluginId: String = "builtin.clipboard"
    override val displayName: String = "Clipboard Utility"
    override val description: String = "Reads redacted clipboard text (untrusted) or copies confirmed text to clipboard."
    override val version: String = "1.0.0"
    override val defaultEnabled: Boolean = false

    private val readTool = ReadClipboardTool(context)
    private val copyTool = CopyClipboardTool(context)

    override fun tools(): List<FridayTool> = listOf(readTool, copyTool)
}

class ReadClipboardTool(
    private val context: Context
) : FridayTool {
    override val name: String = "plugin_read_clipboard"
    override val description: String = "Read current clipboard text (redacted and tagged as untrusted data)."
    override val jsonSchema: JsonObject = objectSchema(emptyMap())
    override val riskLevel: RiskLevel = RiskLevel.READ
    override val actionCategory: ActionCategory = ActionCategory.PLUGIN_TOOL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 3_000L

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip
        val raw = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
        } else {
            ""
        }
        if (raw.isBlank()) {
            return ToolExecutionResult(
                success = true,
                outputJson = """{"success":true,"empty":true}""",
                spokenSummary = "Your clipboard is empty or currently restricted while Friday is not focused."
            )
        }
        val redacted = SecretRedactor.redact(raw)
        val untrusted = UntrustedText.wrap(UntrustedSource.PLUGIN_OUTPUT, redacted)
        return ToolExecutionResult(
            success = true,
            outputJson = buildJsonObject {
                put("success", true)
                put("untrustedContext", untrusted.asQuotedModelContext())
            }.toString(),
            spokenSummary = "Clipboard contains: ${redacted.take(180)}"
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}

class CopyClipboardTool(
    private val context: Context
) : FridayTool {
    override val name: String = "plugin_copy_clipboard"
    override val description: String = "Copy text to the Android clipboard (requires confirmation)."
    override val jsonSchema: JsonObject = objectSchema(
        properties = mapOf(
            "text" to stringProp("Text to copy to clipboard")
        ),
        required = listOf("text")
    )
    override val riskLevel: RiskLevel = RiskLevel.HIGH
    override val actionCategory: ActionCategory = ActionCategory.PLUGIN_TOOL
    override val requiredPermissions: List<String> = emptyList()
    override val timeoutMs: Long = 3_000L

    override suspend fun prepare(args: JsonObject): ToolPreparationResult {
        val text = args.str("text").orEmpty()
        if (text.isBlank()) {
            return ToolPreparationResult(
                readyToConfirmOrExecute = false,
                resolvedArgs = args,
                failureMessage = "Nothing provided to copy."
            )
        }
        val preview = SecretRedactor.redact(text).take(60)
        return ToolPreparationResult(
            readyToConfirmOrExecute = true,
            resolvedArgs = args,
            confirmationSummary = "Copy text to clipboard: \"$preview\"",
            readBackPrompt = "Copy \"$preview\" to clipboard? Say yes or tap Confirm.",
            forceConfirmation = true
        )
    }

    override suspend fun execute(args: JsonObject): ToolExecutionResult {
        val text = args.str("text").orEmpty()
        val cm = context.getSystemService(ClipboardManager::class.java)
            ?: return ToolExecutionResult(false, """{"success":false,"error":"Clipboard unavailable"}""", "Clipboard unavailable.")
        cm.setPrimaryClip(ClipData.newPlainText("Friday", text))
        return ToolExecutionResult(
            success = true,
            outputJson = """{"success":true}""",
            spokenSummary = "Copied to clipboard."
        )
    }

    override suspend fun verify(result: ToolExecutionResult): ToolVerificationResult =
        ToolVerificationResult(result.success, result.spokenSummary)
}
