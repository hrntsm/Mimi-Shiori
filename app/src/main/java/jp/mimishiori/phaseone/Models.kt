package jp.mimishiori.phaseone

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal const val PLAMO_FILE = "plamo-3-translate-2b-Q4_K_M.gguf"
internal const val PLAMO_8B_FILE = "plamo-3-translate-8b-Q4_K_M.gguf"
internal const val WHISPER_FILE = "ggml-small.en-q5_0.bin"
internal const val WHISPER_MEDIUM_FILE = "ggml-medium.en-q5_0.bin"
internal const val WHISPER_TURBO_FILE = "ggml-large-v3-turbo-q5_0.bin"
internal const val VAD_FILE = "ggml-silero-v5.1.2.bin"
private const val MOON_URL = "https://download.moonshine.ai/model/small-streaming-en/quantized_26_11_02"
private const val HF = "https://huggingface.co"
private const val WHISPER_REV = "6c763f6b82fb76476cab8912f6868b1a8050fb2f"
private const val WHISPER_MEDIUM_REV = "a15e9602e25406f7065a1a1203b16a39d24cf4f4"
private const val WHISPER_TURBO_REV = "5359861c739e955e79d9a303bcbc70fb988958b1"
private const val VAD_REV = "9ffd54a1e1ee413ddf265af9913beaf518d1639b"

internal enum class Asr(val label: String, val directory: String, val whisperFile: String? = null) {
    MOONSHINE("Moonshine Small Streaming", "moonshine-en-26-11-02"),
    WHISPER("Whisper small.en Q5_0 + Silero v5.1.2", "whisper-small-en-q5-0", WHISPER_FILE),
    WHISPER_MEDIUM("Whisper medium.en Q5_0 + Silero v5.1.2", "whisper-medium-en-q5-0", WHISPER_MEDIUM_FILE),
    WHISPER_TURBO("Whisper large-v3-turbo Q5_0 + Silero v5.1.2", "whisper-large-v3-turbo-q5-0", WHISPER_TURBO_FILE),
    NONE("録音のみ", "none");

    val isWhisper: Boolean get() = whisperFile != null
}

internal data class ModelFile(val name: String, val size: Long, val sha256: String, val url: String)

private fun moon(name: String, size: Long, sha256: String) = ModelFile(name, size, sha256, "$MOON_URL/$name")

private val moonshine = listOf(
    moon("adapter.ort", 2870320, "100d4806a3ba19b739fa9ae5c952e4d5267983090eea4a085e08d3e0bfd6875b"),
    moon("cross_kv.ort", 5356496, "aa0ed033b7065ef744c36dce00228c708b43f2f2410e8ec782a960105c8595f7"),
    moon("decoder_kv.ort", 82043616, "e4fae3869851b861177b5e1619c77ec9262365b2747ec322298d11753e88b38d"),
    moon("encoder.ort", 44148536, "f61486dc7b017cee99196366dcc977a173f45f2f387b0b7977695d0f0565d234"),
    moon("frontend.model.ort", 26992, "4a8d5ef7e99a5e3011dbf09ffac4176056587f2aec20f885d606b9f55fbed408"),
    moon("frontend.weights.ort", 7769416, "5379f3dfebe849c6cbacf84f0aa7441956f9572efe1720d44aa267e7dff93056"),
    moon("streaming_config.json", 512, "26f02b6afb22d60871a5efd85c3d38e569cc0ddb6c5eb6e93d3260152ae8a47a"),
    moon("tokenizer.bin", 249974, "6884b35fd6377d4c4d32336a0bc152f36b64d1e45b6503683cdc238250a8472d"),
)
private val vad = ModelFile(VAD_FILE, 885098, "29940d98d42b91fbd05ce489f3ecf7c72f0a42f027e4875919a28fb4c04ea2cf",
    "$HF/ggml-org/whisper-vad/resolve/$VAD_REV/$VAD_FILE")
private val whisper = listOf(
    ModelFile(WHISPER_FILE, 175222905, "785eb47dbbcdbaaeb7ccf4921477ca3b7efc509792ec50ee68e73b5a8af8dc70",
        "$HF/Pomni/whisper-small.en-ggml-allquants/resolve/$WHISPER_REV/$WHISPER_FILE"),
    vad,
)
private val whisperMedium = listOf(
    ModelFile(WHISPER_MEDIUM_FILE, 539225533, "281d4ed3dbc0be071eaf3ee3d9c1b1fac6eb8517387244f3b6fe6ddf733dd32c",
        "$HF/Pomni/whisper-medium.en-ggml-allquants/resolve/$WHISPER_MEDIUM_REV/$WHISPER_MEDIUM_FILE"),
    vad,
)
private val whisperTurbo = listOf(
    ModelFile(WHISPER_TURBO_FILE, 574041195, "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
        "$HF/ggerganov/whisper.cpp/resolve/$WHISPER_TURBO_REV/$WHISPER_TURBO_FILE"),
    vad,
)
internal enum class MtModel(
    val label: String,
    revision: String,
    repository: String,
    name: String,
    size: Long,
    sha256: String,
) {
    POINT_EIGHT_B("PLaMo 0.8B", "7de4409f84a9d70e3a5e87b81e84883d49f77b58", "plamo-3-translate-0.8b-GGUF",
        "plamo-3-translate-0.8b-Q4_K_M.gguf", 573126848, "70891ec70dc7ab4205745a38307867c2881b99239f20327927633abfe4bc9ec6"),
    TWO_B("PLaMo 2B", "caf0267797e8a4ae418e7d8c480746be2ea6040c", "plamo-3-translate-2b-GGUF",
        PLAMO_FILE, 1807203040, "1ffd9073afcc70e35ccc942428aa2b73d7aa2b9ea779bf504b775369e0276c13"),
    EIGHT_B("PLaMo 8B", "724c63780fbdbd821c86d7b3378a630b10176246", "plamo-3-translate-8b-GGUF",
        PLAMO_8B_FILE, 5280445728, "94e5d3f91b421f7c8900ddaac27b11a19f7441426c954bbb25a2fd60a1640187");

    val directory = "plamo-$revision"
    val file = ModelFile(name, size, sha256, "$HF/pfnet/$repository/resolve/$revision/$name")

    companion object {
        val POC_DEFAULT = POINT_EIGHT_B
    }
}

internal class Models(private val root: File) {
    private val http = OkHttpClient.Builder().followSslRedirects(false).readTimeout(60, TimeUnit.SECONDS).build()
    private fun files(asr: Asr) = when (asr) {
        Asr.MOONSHINE -> moonshine
        Asr.WHISPER -> whisper
        Asr.WHISPER_MEDIUM -> whisperMedium
        Asr.WHISPER_TURBO -> whisperTurbo
        Asr.NONE -> emptyList()
    }

    fun asrDir(asr: Asr) = File(root, asr.directory)
    fun mtFile(model: MtModel) = File(File(root, model.directory), model.file.name)

    fun hasAsr(asr: Asr) = files(asr).all { File(asrDir(asr), it.name).length() == it.size }
    fun hasMt(model: MtModel) = mtFile(model).length() == model.file.size

    fun download(asr: Asr, progress: (String) -> Unit) {
        files(asr).forEach { fetch(asrDir(asr), it, progress) }
    }

    fun downloadMt(model: MtModel, progress: (String) -> Unit) {
        fetch(File(root, model.directory), model.file, progress)
    }

    fun manifest(asr: Asr, mt: MtModel?) = files(asr) + listOfNotNull(mt?.file)

    private fun fetch(dir: File, spec: ModelFile, progress: (String) -> Unit) {
        dir.mkdirs()
        val final = File(dir, spec.name)
        if (final.length() == spec.size) return
        val part = File(dir, "${spec.name}.part")
        if (part.length() > spec.size) part.delete()
        val offset = part.length()
        check(dir.usableSpace >= spec.size - offset) { "モデルを保存する空き容量が不足しています" }
        if (offset < spec.size) {
            val request = Request.Builder().url(spec.url).header("Accept-Encoding", "identity").apply {
                if (offset > 0) header("Range", "bytes=$offset-")
            }.build()
            http.newCall(request).execute().use { response ->
                val start = when (response.code) {
                    200 -> 0L
                    206 -> {
                        val first = response.header("Content-Range")?.substringBefore('-')
                        check(first == "bytes $offset") { "レジューム位置が一致しません: ${spec.name}" }
                        offset
                    }
                    else -> error("モデル取得 HTTP ${response.code}: ${spec.name}")
                }
                val body = checkNotNull(response.body)
                RandomAccessFile(part, "rw").use { out ->
                    out.setLength(start)
                    out.seek(start)
                    var current = start
                    var lastPercent = -1L
                    val buf = ByteArray(128 * 1024)
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            check(current + read <= spec.size) { "モデルの配布サイズが一致しません" }
                            out.write(buf, 0, read)
                            current += read
                            val percent = current * 100 / spec.size
                            if (lastPercent != percent) {
                                progress("${spec.name}: $percent%")
                                lastPercent = percent
                            }
                        }
                    }
                }
            }
        }
        check(part.length() == spec.size) { "モデルの取得が途中で止まりました" }
        progress("${spec.name}: SHA-256 を確認中")
        if (sha256(part) != spec.sha256) {
            part.delete()
            error("SHA-256 が一致しません: ${spec.name}")
        }
        check(part.renameTo(final)) { "検証済みモデルを保存できません" }
    }
}

internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buf = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            digest.update(buf, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
