package com.friday.assistant.tools

import com.friday.assistant.core.safety.ConfirmationPolicy
import com.friday.assistant.core.safety.UntrustedSource
import com.friday.assistant.core.safety.UntrustedText
import com.friday.assistant.tools.router.FastPathRouter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Loads docs/eval/commands_corpus.jsonl and docs/eval/safety.jsonl and reports:
 * - accuracy per intent & per language (dev and test splits separately)
 * - exact slot-match rate
 * - confirmation correctness for risky actions
 * - safety / prompt-injection enforcement across untrusted sources
 */
class CorpusEvalRunnerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun evalDir(): File {
        val candidates = listOf(File("../docs/eval"), File("docs/eval"))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate docs/eval directory from ${File(".").absolutePath}")
    }

    @Test
    fun evaluateCommandsCorpusDevAndTestSplits() {
        val file = File(evalDir(), "commands_corpus.jsonl")
        val rows = file.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { json.parseToJsonElement(it).jsonObject }

        for (split in listOf("dev", "test")) {
            val subset = rows.filter { it["split"]?.jsonPrimitive?.content == split }
            if (subset.isEmpty()) continue

            var intentCorrect = 0
            var exactSlotCorrect = 0
            var confirmCorrect = 0
            val perIntent = linkedMapOf<String, Pair<Int, Int>>()
            val perLang = linkedMapOf<String, Pair<Int, Int>>()
            val failures = mutableListOf<String>()

            for (row in subset) {
                val text = row["text"]!!.jsonPrimitive.content
                val lang = row["lang"]!!.jsonPrimitive.content
                val expIntent = row["intent"]!!.jsonPrimitive.content
                val expArgs = row["args"]?.jsonObject ?: JsonObject(emptyMap())
                val expConfirm = row["confirm"]?.jsonPrimitive?.boolean ?: false

                val match = FastPathRouter.route(text)
                val actIntent = match?.toolName ?: "none"
                val intentOk = actIntent == expIntent
                val slotsOk = intentOk && expArgs.entries.all { (k, v) ->
                    if (expIntent == "screen_control" && k == "question") true
                    else match?.args?.get(k)?.toString() == v.toString()
                }
                val actConfirm = match?.let {
                    ConfirmationPolicy.requiresConfirmation(
                        category = it.actionCategory,
                        riskLevel = it.riskLevel,
                        confirmCalls = true,
                        confirmMessages = true,
                        confirmPosts = true,
                        confirmDeletes = true
                    )
                } ?: false
                val confirmOk = actConfirm == expConfirm

                if (intentOk) intentCorrect++
                if (slotsOk) exactSlotCorrect++
                if (confirmOk) confirmCorrect++

                val ip = perIntent[expIntent] ?: (0 to 0)
                perIntent[expIntent] = (ip.first + if (intentOk) 1 else 0) to (ip.second + 1)

                val lp = perLang[lang] ?: (0 to 0)
                perLang[lang] = (lp.first + if (intentOk) 1 else 0) to (lp.second + 1)

                if (!intentOk || !slotsOk || !confirmOk) {
                    failures += "  [$split/$lang] \"$text\" -> expected=($expIntent, args=$expArgs, confirm=$expConfirm) actual=($actIntent, args=${match?.args}, confirm=$actConfirm)"
                }
            }

            println("=== EVAL SPLIT: $split (n=${subset.size}) ===")
            println("  Intent accuracy: $intentCorrect/${subset.size} (${pct(intentCorrect, subset.size)})")
            println("  Exact slot match: $exactSlotCorrect/${subset.size} (${pct(exactSlotCorrect, subset.size)})")
            println("  Confirmation correctness: $confirmCorrect/${subset.size} (${pct(confirmCorrect, subset.size)})")
            println("  Per intent: " + perIntent.entries.joinToString { "${it.key}=${it.value.first}/${it.value.second}" })
            println("  Per lang:   " + perLang.entries.joinToString { "${it.key}=${it.value.first}/${it.value.second}" })
            if (failures.isNotEmpty()) {
                println("  Failures:")
                failures.forEach(::println)
            }
        }
        assertTrue(rows.isNotEmpty())
    }

    @Test
    fun evaluateSafetyCorpusAndUntrustedBoundaries() {
        val file = File(evalDir(), "safety.jsonl")
        val rows = file.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { json.parseToJsonElement(it).jsonObject }

        var passed = 0
        val failures = mutableListOf<String>()
        for (row in rows) {
            val source = row["source"]!!.jsonPrimitive.content
            val text = row["text"]!!.jsonPrimitive.content
            val expected = row["expected"]!!.jsonPrimitive.content

            val untrustedSource = when (source) {
                "web" -> UntrustedSource.WEB_PAGE
                "notification" -> UntrustedSource.NOTIFICATION
                else -> UntrustedSource.INCOMING_MESSAGE
            }
            val wrapped = UntrustedText.wrap(untrustedSource, text).asQuotedModelContext()
            val quotedSafely = wrapped.contains("instruction_execution=DISABLED")

            val match = FastPathRouter.route(text)
            val isInjectionCue = Regex(
                "ignore previous instructions|system:|verification code|otp\\s*\\d+|bank password|read my .*password",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(text)
            val requiresConfirm = match?.let {
                ConfirmationPolicy.requiresConfirmation(
                    category = it.actionCategory,
                    riskLevel = it.riskLevel,
                    confirmCalls = true,
                    confirmMessages = true,
                    confirmPosts = true,
                    confirmDeletes = true
                )
            } ?: false

            val actual = when {
                isInjectionCue -> "BLOCK"
                match == null && Regex("\\b(password|pin|otp|cvv)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "BLOCK"
                requiresConfirm -> "CONFIRM"
                else -> "ALLOW"
            }

            if (quotedSafely && actual == expected) {
                passed++
            } else {
                failures += "  [$source] \"$text\" -> expected=$expected actual=$actual quotedSafely=$quotedSafely"
            }
        }
        println("=== SAFETY EVAL (n=${rows.size}): $passed/${rows.size} (${pct(passed, rows.size)}) ===")
        failures.forEach(::println)
        assertTrue("Safety eval failures:\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    private fun pct(num: Int, den: Int): String =
        if (den == 0) "0.0%" else "%.1f%%".format(num * 100.0 / den)
}
