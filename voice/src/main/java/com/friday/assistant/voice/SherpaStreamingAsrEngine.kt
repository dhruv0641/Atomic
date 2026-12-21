package com.friday.assistant.voice

import android.content.Context
import com.friday.assistant.core.logging.SafeLog
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

enum class SherpaAsrModelType {
    ONLINE_ZIPFORMER_TRANSDUCER,
    OFFLINE_WHISPER,
    OFFLINE_TRANSDUCER
}

data class InstalledAsrModelPack(
    val id: String,
    val directory: File,
    val modelType: SherpaAsrModelType,
    val supportedLanguages: Set<String>
)

/**
 * Optional local Sherpa-ONNX streaming/offline ASR engine backed by user-installed model packs
 * in `<filesDir>/models/asr/<packId>/` so multilingual offline models (e.g., streaming zipformer
 * or Whisper) can run locally without bloating APK size.
 */
@Singleton
class SherpaStreamingAsrEngine @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val modelsRootDir: File get() = File(context.filesDir, "models/asr")

    fun discoverInstalledPacks(): List<InstalledAsrModelPack> {
        val root = modelsRootDir
        if (!root.exists() || !root.isDirectory) return emptyList()
        return root.listFiles()?.mapNotNull { dir ->
            if (!dir.isDirectory) return@mapNotNull null
            val tokens = File(dir, "tokens.txt")
            if (!tokens.exists()) return@mapNotNull null
            val files = dir.list().orEmpty().toSet()
            val langsFile = File(dir, "languages.txt")
            val languages = if (langsFile.exists()) {
                langsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            } else {
                setOf("en-IN", "en-US")
            }
            val modelType = when {
                files.any { it.contains("whisper", ignoreCase = true) || it.startsWith("tiny-") || it.startsWith("base-") || it.startsWith("small-") } ->
                    SherpaAsrModelType.OFFLINE_WHISPER
                File(dir, "streaming.flag").exists() || files.any { it.contains("chunk", ignoreCase = true) } ->
                    SherpaAsrModelType.ONLINE_ZIPFORMER_TRANSDUCER
                else -> SherpaAsrModelType.OFFLINE_TRANSDUCER
            }
            InstalledAsrModelPack(
                id = dir.name,
                directory = dir,
                modelType = modelType,
                supportedLanguages = languages
            )
        }?.sortedBy { it.id } ?: emptyList()
    }

    fun findPackForLocale(localeBcp47: String): InstalledAsrModelPack? {
        val langPrefix = localeBcp47.substringBefore('-').lowercase()
        return discoverInstalledPacks().firstOrNull { pack ->
            pack.supportedLanguages.any {
                it.equals(localeBcp47, ignoreCase = true) ||
                    it.substringBefore('-').equals(langPrefix, ignoreCase = true) ||
                    it == "*"
            }
        }
    }

    fun recognizePcm16kHz(
        pack: InstalledAsrModelPack,
        samples: FloatArray,
        numThreads: Int = 2
    ): String? {
        if (samples.isEmpty()) return null
        return runCatching {
            when (pack.modelType) {
                SherpaAsrModelType.ONLINE_ZIPFORMER_TRANSDUCER -> runOnlineTransducer(pack, samples, numThreads)
                SherpaAsrModelType.OFFLINE_WHISPER -> runOfflineWhisper(pack, samples, numThreads)
                SherpaAsrModelType.OFFLINE_TRANSDUCER -> runOfflineTransducer(pack, samples, numThreads)
            }
        }.onFailure { err ->
            SafeLog.w(TAG, "Sherpa ASR inference failed for ${pack.id}: ${err.message}")
        }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun runOnlineTransducer(
        pack: InstalledAsrModelPack,
        samples: FloatArray,
        numThreads: Int
    ): String {
        val dir = pack.directory
        val encoder = findOnnx(dir, "encoder") ?: error("Missing encoder in ${dir.name}")
        val decoder = findOnnx(dir, "decoder") ?: error("Missing decoder in ${dir.name}")
        val joiner = findOnnx(dir, "joiner") ?: error("Missing joiner in ${dir.name}")
        val config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    joiner = joiner.absolutePath
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = numThreads.coerceIn(1, 4),
                modelType = "zipformer2"
            ),
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 1.2f, 0f),
                rule3 = EndpointRule(false, 0f, 20f)
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search"
        )
        val recognizer = OnlineRecognizer(assetManager = null, config = config)
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            stream.acceptWaveform(FloatArray(8_000), 16_000)
            stream.inputFinished()
            while (recognizer.isReady(stream)) {
                recognizer.decode(stream)
            }
            recognizer.getResult(stream).text
        } finally {
            stream.release()
            recognizer.release()
        }
    }

    private fun runOfflineWhisper(
        pack: InstalledAsrModelPack,
        samples: FloatArray,
        numThreads: Int
    ): String {
        val dir = pack.directory
        val encoder = findOnnx(dir, "encoder") ?: error("Missing whisper encoder in ${dir.name}")
        val decoder = findOnnx(dir, "decoder") ?: error("Missing whisper decoder in ${dir.name}")
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    language = "",
                    task = "transcribe"
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = numThreads.coerceIn(1, 4),
                modelType = "whisper"
            )
        )
        val recognizer = OfflineRecognizer(assetManager = null, config = config)
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            recognizer.decode(stream)
            recognizer.getResult(stream).text
        } finally {
            stream.release()
            recognizer.release()
        }
    }

    private fun runOfflineTransducer(
        pack: InstalledAsrModelPack,
        samples: FloatArray,
        numThreads: Int
    ): String {
        val dir = pack.directory
        val encoder = findOnnx(dir, "encoder") ?: error("Missing transducer encoder in ${dir.name}")
        val decoder = findOnnx(dir, "decoder") ?: error("Missing transducer decoder in ${dir.name}")
        val joiner = findOnnx(dir, "joiner") ?: error("Missing transducer joiner in ${dir.name}")
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = encoder.absolutePath,
                    decoder = decoder.absolutePath,
                    joiner = joiner.absolutePath
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = numThreads.coerceIn(1, 4),
                modelType = "transducer"
            )
        )
        val recognizer = OfflineRecognizer(assetManager = null, config = config)
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            recognizer.decode(stream)
            recognizer.getResult(stream).text
        } finally {
            stream.release()
            recognizer.release()
        }
    }

    private fun findOnnx(dir: File, prefixOrToken: String): File? =
        dir.listFiles()?.firstOrNull {
            it.isFile && it.name.endsWith(".onnx", ignoreCase = true) &&
                it.name.contains(prefixOrToken, ignoreCase = true)
        }

    companion object {
        private const val TAG = "SherpaStreamingAsr"
    }
}
