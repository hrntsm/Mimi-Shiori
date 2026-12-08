package jp.mimishiori.phaseone

import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat

class PhaseOneTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun loadDisplayReportsCoreEquivalentsAndShareOfAllCores() {
        val cores = cpuCores(CpuSample(cpuMs = 1_000, wallMs = 1_000), CpuSample(cpuMs = 4_000, wallMs = 2_000))
        assertEquals(3.0f, cores!!, 0.001f)
        assertEquals(38, cpuPercent(cores, 8))
        assertNull(cpuCores(CpuSample(cpuMs = 1_000, wallMs = 2_000), CpuSample(cpuMs = 2_000, wallMs = 2_000)))
    }

    @Test fun loadDisplayShowsMemoryAndThermalStateInJapanese() {
        assertEquals("800 MB", memoryLabel(800))
        assertEquals("1.5 GB", memoryLabel(1536))
        assertEquals("正常", thermalLabel(PowerManager.THERMAL_STATUS_NONE))
        assertEquals("非常に高い", thermalLabel(PowerManager.THERMAL_STATUS_SEVERE))
    }

    @Test fun recordingDefaultsToSmallSerialAndHonorsExplicitAlternatives() {
        val installed = BenchState(
            available = setOf(Asr.MOONSHINE),
            availableMt = setOf(MtModel.POINT_EIGHT_B, MtModel.TWO_B),
            concurrentInference = true,
        )
        val defaults = installed.runOptions("microphone", paced = false, comparison = false)
        assertEquals(MtModel.POINT_EIGHT_B, defaults.mtModel)
        assertEquals(false, defaults.concurrentInference)

        val alternative = installed.copy(recordingMtModel = MtModel.TWO_B, recordingConcurrent = true)
            .runOptions("microphone", paced = false, comparison = false)
        assertEquals(MtModel.TWO_B, alternative.mtModel)
        assertEquals(true, alternative.concurrentInference)
    }

    @Test fun missingSelectedTranslationModelKeepsEnglishWithoutSwitchingToAnotherModel() {
        val options = BenchState(available = setOf(Asr.MOONSHINE), availableMt = setOf(MtModel.TWO_B))
            .runOptions("microphone", paced = false, comparison = false)
        assertEquals(Asr.MOONSHINE, options.asr)
        assertNull(options.mtModel)
    }

    @Test fun recordingUsesSelectedEnglishModelIndependentlyOfComparisonSettings() {
        val both = BenchState(
            asr = Asr.MOONSHINE, recordingAsr = Asr.WHISPER, silenceMs = 800,
            available = setOf(Asr.MOONSHINE, Asr.WHISPER), availableMt = setOf(MtModel.POINT_EIGHT_B),
        )
        val recording = both.runOptions("microphone", paced = false, comparison = false)
        assertEquals(Asr.WHISPER, recording.asr)
        assertEquals(MtModel.POINT_EIGHT_B, recording.mtModel)
        assertEquals(600, recording.vadSilenceMs)
        assertEquals(Asr.MOONSHINE, both.runOptions("sample", paced = true, comparison = true).asr)

        val missing = both.copy(available = setOf(Asr.MOONSHINE))
            .runOptions("microphone", paced = false, comparison = false)
        assertEquals(Asr.NONE, missing.asr)
        assertNull(missing.mtModel)
    }

    @Test fun playbackFollowsEnglishAndJapaneseIntervalsIndependently() {
        val english = listOf(
            SubtitleRow(1, 1_600, 16_000, "First"),
            SubtitleRow(2, 14_400, 32_000, "Second"),
        )
        val japanese = listOf(SubtitleRow(1, 1_600, 32_000, "1つ目と2つ目"))

        assertEquals(0, english.indexAtSample(1_600))
        assertEquals(0, japanese.indexAtSample(1_600))
        assertEquals(1, english.indexAtSample(14_400))
        assertEquals(0, japanese.indexAtSample(14_400))
        assertEquals(-1, english.indexAtSample(32_000))
        assertEquals(-1, japanese.indexAtSample(32_000))
    }

    @Test fun wavRecordingPreservesPcmAndShortTail() {
        val file = temp.newFile("roundtrip.wav")
        val first = ShortArray(512) { it.toShort() }
        val tail = shortArrayOf(-32768, 0, 32767)
        WavWriter(file).use {
            it.write(PcmFrame(0, first, 0))
            it.write(PcmFrame(512, tail, 0))
        }
        assertEquals(1074L, file.length())
        assertArrayEquals(
            byteArrayOf(82, 73, 70, 70, 42, 4, 0, 0),
            file.readBytes().copyOf(8),
        )
        WavInput(file.inputStream()).use {
            it.start()
            assertArrayEquals(first, it.read())
            assertArrayEquals(tail, it.read())
            assertNull(it.read())
        }
    }

    @Test fun slowReaderGetsAllSavedPcmInOrderEvenAfterRecordingStops() = runBlocking {
        withTimeout(5_000) {
            val file = temp.newFile("growing.wav")
            val recorded = RecordedPcm(file)
            val started = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val received = mutableListOf<PcmFrame>()
            val reader = launch {
                recorded.forEachFrame {
                    received += it
                    if (it.startSample == 0L) {
                        started.complete(Unit)
                        resume.await()
                    }
                }
            }
            val first = ShortArray(512) { 10 }
            val second = ShortArray(512) { -12 }
            val tail = shortArrayOf(21, -23, 25)
            WavWriter(file).use { writer ->
                writer.write(PcmFrame(0, first, 0))
                recorded.published(writer.writtenSamples)
                started.await()
                writer.write(PcmFrame(512, second, 0))
                recorded.published(writer.writtenSamples)
                writer.write(PcmFrame(1024, tail, 0))
                recorded.published(writer.writtenSamples)
            }
            recorded.finish()
            resume.complete(Unit)
            reader.join()
            assertEquals(listOf(0L, 512L, 1024L), received.map { it.startSample })
            assertArrayEquals(first, received[0].samples)
            assertArrayEquals(second, received[1].samples)
            assertArrayEquals(tail, received[2].samples)
        }
    }

    @Test fun bundledSpeechIsAnAcceptedWavAndItsPcmIsSavedUnchanged() {
        val input = File("src/main/assets/jfk.wav")
        val output = temp.newFile("jfk-recording.wav")
        var position = 0L
        WavInput(input.inputStream()).use { source ->
            source.start()
            WavWriter(output).use { writer ->
                while (true) {
                    val samples = source.read() ?: break
                    writer.write(PcmFrame(position, samples, 0))
                    position += samples.size
                }
            }
        }
        assertEquals(176000L, position)
        val pcm = output.readBytes().drop(44).toByteArray()
        assertEquals("a29462b8ebd467318000e683b9117ade46230d3255ed2024e7db894abd9b38c9",
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pcm)))
    }

    @Test fun promptIncludesEnglishJapanesePairAndEndsAtEmptyJapaneseOutput() {
        val prompt = pfml3Prompt("The sample is 42 grams.", listOf(TranslationPair("The sample was weighed.", "試料を計量しました。")))
        assertEquals(
            "<|plamo:tag|>dataset<|plamo:msg|>translation" +
                "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>The sample was weighed." +
                "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>試料を計量しました。" +
                "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>en<|plamo:msg|>The sample is 42 grams." +
                "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>",
            prompt,
        )
    }

    @Test fun hostNativeEnginesTranscribeAndTranslateOffline() {
        val root = System.getenv("MIMI_HOST_MODELS")?.let(::File)
        assumeTrue(root != null && System.getenv("MIMI_HOST_JNI") != null)
        val models = checkNotNull(root)
        val captions = mutableListOf<FinalSegment>()
        WhisperEngine(File(models, WHISPER_FILE), File(models, VAD_FILE), 4, 600).use { whisper ->
            WavInput(File("src/main/assets/jfk.wav").inputStream()).use { wav ->
                wav.start()
                var sample = 0L
                while (true) {
                    val samples = wav.read() ?: break
                    captions += whisper.acceptAudio(PcmFrame(sample, samples, 0))
                    sample += samples.size
                }
                captions += whisper.finish()
            }
        }
        val recognized = captions.joinToString(" ") { it.english }.lowercase()
        val words = Regex("[a-z]+").findAll(recognized).joinToString(" ") { it.value }
        assertEquals(
            "and so my fellow americans ask not what your country can do for you ask what you can do for your country",
            words,
        )
        assertTrue(captions.all { it.startSample >= 0 && it.endSample in (it.startSample + 1)..176000 })
        PlamoEngine(File(models, PLAMO_FILE), 4).use { plamo ->
            val translation = checkNotNull(plamo.translate(
                TranslationRequest("The temperature is 42 degrees Celsius.", emptyList()),
            ))
            assertTrue(translation, translation.contains("42") && translation.any { it in '\u3040'..'\u9fff' })
        }
    }
}
