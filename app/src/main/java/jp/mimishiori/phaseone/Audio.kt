package jp.mimishiori.phaseone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.channels.Channel
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

internal const val SAMPLE_RATE = 16_000
internal const val FRAME_SAMPLES = 512
internal const val MAX_SEGMENT_SAMPLES = 8 * SAMPLE_RATE
private const val WAV_HEADER_BYTES = 44

internal data class PcmFrame(val startSample: Long, val samples: ShortArray, val capturedNs: Long) {
    val endSample: Long get() = startSample + samples.size
}

internal interface AudioInput : AutoCloseable {
    fun start()
    fun read(): ShortArray?
}

internal class WavInput(source: InputStream) : AudioInput {
    private val input = DataInputStream(BufferedInputStream(source))
    private var remainingBytes = 0L

    override fun start() {
        require(input.readTag() == "RIFF") { "RIFF WAV が必要です" }
        input.readU32()
        require(input.readTag() == "WAVE") { "WAVE 形式が必要です" }
        var hasFormat = false
        while (true) {
            val tag = input.readTag()
            val size = input.readU32()
            when (tag) {
                "fmt " -> {
                    require(size >= 16)
                    val pcm = input.readU16() == 1
                    val mono = input.readU16() == 1
                    val rate = input.readU32()
                    val bytesPerSecond = input.readU32()
                    val alignment = input.readU16()
                    val bits = input.readU16()
                    require(pcm && mono && rate == 16_000L && bytesPerSecond == 32_000L &&
                        alignment == 2 && bits == 16) { "16 kHz / 16 bit / モノラル PCM のWAVが必要です" }
                    input.skipNBytes(size - 16 + size % 2)
                    hasFormat = true
                }
                "data" -> {
                    require(hasFormat && size % 2 == 0L && size > 0L) { "WAVの音声データが不正です" }
                    remainingBytes = size
                    return
                }
                else -> input.skipNBytes(size + size % 2)
            }
        }
    }

    override fun read(): ShortArray? {
        if (remainingBytes == 0L) return null
        val size = minOf(FRAME_SAMPLES * 2L, remainingBytes).toInt()
        val bytes = ByteArray(size)
        input.readFully(bytes)
        remainingBytes -= size
        return pcm16(bytes, size / 2)
    }

    override fun close() = input.close()
}

private fun pcm16(bytes: ByteArray, samples: Int) = ShortArray(samples) { i ->
    ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
}

internal class RecordedPcm(private val file: File) {
    private val position = AtomicLong()
    private val advanced = Channel<Unit>(Channel.CONFLATED)
    val writtenSamples: Long get() = position.get()

    fun published(samples: Long) {
        position.set(samples)
        advanced.trySend(Unit)
    }

    fun finish() {
        advanced.close()
    }

    suspend fun forEachFrame(consume: suspend (PcmFrame) -> Unit) {
        var cursor = 0L
        var finished = false
        var reader: RandomAccessFile? = null
        val bytes = ByteArray(FRAME_SAMPLES * 2)
        try {
            while (true) {
                val available = writtenSamples - cursor
                if (available < FRAME_SAMPLES && !finished) {
                    finished = advanced.receiveCatching().isClosed
                    continue
                }
                if (available == 0L) break
                // The RIFF header is not finalized until recording stops.
                val pcm = reader ?: RandomAccessFile(file, "r").also {
                    reader = it
                    it.seek(WAV_HEADER_BYTES.toLong())
                }
                val count = minOf(available, FRAME_SAMPLES.toLong()).toInt()
                pcm.readFully(bytes, 0, count * 2)
                consume(PcmFrame(cursor, pcm16(bytes, count), capturedNs = 0L))
                cursor += count
            }
        } finally {
            reader?.close()
        }
    }
}

private fun DataInputStream.readTag() = ByteArray(4).also { readFully(it) }.decodeToString()
private fun DataInputStream.readU16() = java.lang.Short.reverseBytes(readShort()).toInt() and 0xffff
private fun DataInputStream.readU32() = Integer.toUnsignedLong(Integer.reverseBytes(readInt()))

internal class MicInput : AudioInput {
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun start() {
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "16 kHzマイク入力を初期化できません" }
        val input = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minimum * 2, FRAME_SAMPLES * 8),
        )
        recorder = input
        check(input.state == AudioRecord.STATE_INITIALIZED) { "マイク入力を初期化できません" }
        input.startRecording()
        check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "マイクを開始できません" }
    }

    override fun read(): ShortArray {
        val samples = ShortArray(FRAME_SAMPLES)
        val count = checkNotNull(recorder).read(samples, 0, samples.size, AudioRecord.READ_BLOCKING)
        check(count > 0) { "マイク入力が中断しました ($count)" }
        return if (count == samples.size) samples else samples.copyOf(count)
    }

    override fun close() {
        recorder?.let {
            try {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
            } finally {
                it.release()
            }
        }
        recorder = null
    }
}

internal class WavWriter(file: File) : AutoCloseable {
    private val wav = RandomAccessFile(file, "rw").also {
        it.setLength(0)
        it.write(ByteArray(WAV_HEADER_BYTES))
    }
    private var syncedSample = 0L
    var writtenSamples = 0L
        private set

    fun write(frame: PcmFrame) {
        check(frame.startSample == writtenSamples)
        val bytes = ByteArray(frame.samples.size * 2)
        frame.samples.forEachIndexed { i, sample ->
            bytes[2 * i] = sample.toByte()
            bytes[2 * i + 1] = (sample.toInt() shr 8).toByte()
        }
        check(writtenSamples + frame.samples.size <= (0xffff_ffffL - 36) / 2) { "WAVサイズの上限です" }
        wav.write(bytes)
        writtenSamples = frame.endSample
        if (writtenSamples - syncedSample >= SAMPLE_RATE) {
            wav.fd.sync()
            syncedSample = writtenSamples
        }
    }

    override fun close() {
        wav.use {
            val bytes = writtenSamples.toInt() * 2
            // An I/O error can leave a partial frame after the last successful write.
            it.setLength(WAV_HEADER_BYTES + writtenSamples * 2)
            it.seek(0)
            it.writeBytes("RIFF")
            it.writeInt(Integer.reverseBytes(36 + bytes))
            it.writeBytes("WAVEfmt ")
            it.writeInt(Integer.reverseBytes(16))
            it.writeShort(256)
            it.writeShort(256)
            it.writeInt(Integer.reverseBytes(SAMPLE_RATE))
            it.writeInt(Integer.reverseBytes(SAMPLE_RATE * 2))
            it.writeShort(512)
            it.writeShort(4096)
            it.writeBytes("data")
            it.writeInt(Integer.reverseBytes(bytes))
            it.fd.sync()
        }
    }
}
