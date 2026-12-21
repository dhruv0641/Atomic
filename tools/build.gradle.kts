import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.friday.assistant.tools"
    compileSdk = 37

    defaultConfig {
        minSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

apply(from = "ocr-models.gradle.kts")

abstract class PrepareOcrModels : DefaultTask() {
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @get:Input abstract val expectedHashes: MapProperty<String, String>
    @TaskAction fun prepare() {
        val directory = outputDirectory.get().dir("tessdata").asFile.apply { mkdirs() }
        for (name in listOf("eng.traineddata", "hin.traineddata", "guj.traineddata", "LICENSE")) {
            val destination = File(directory, name)
            if (!destination.exists()) {
                val temporary = File(directory, name + ".download")
                try {
                    val connection = URI("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/" + name).toURL().openConnection()
                    connection.connectTimeout = 30_000
                    connection.readTimeout = 30_000
                    connection.getInputStream().use { input ->
                        temporary.outputStream().use { output -> input.copyTo(output) }
                    }
                    check(temporary.length() > 0 && temporary.length() < 20 * 1024 * 1024)
                    Files.move(temporary.toPath(), destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    temporary.delete()
                }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            destination.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            check(actual == expectedHashes.get()[name]) { "OCR asset checksum mismatch: $name" }
        }
    }
}

val prepareOcrModels = tasks.register<PrepareOcrModels>("prepareOcrModels") {
    outputDirectory.set(layout.buildDirectory.dir("generated/ocrAssets"))
    inputs.property("tessdataRelease", "4.1.0")
    @Suppress("UNCHECKED_CAST")
    val hashes = project.extra["ocrModelHashes"] as Map<String, String>
    expectedHashes.set(hashes)
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareOcrModels, PrepareOcrModels::outputDirectory)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":settings"))
    implementation(project(":automation"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    implementation(libs.zxing.core)
    implementation(libs.androidx.exifinterface)
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.datastore.preferences)
}
