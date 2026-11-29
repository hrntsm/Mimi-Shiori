#include <jni.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <vector>
#include <llama.h>
#include <whisper.h>

using Clock = std::chrono::steady_clock;

namespace {
struct Deadline {
    std::atomic<bool> cancelled{false};
    Clock::time_point until = Clock::time_point::max();

    static bool expired(void * ptr) {
        const auto & d = *static_cast<Deadline *>(ptr);
        return d.cancelled.load() || Clock::now() >= d.until;
    }
};

struct Whisper {
    whisper_context * stt = nullptr;
    whisper_vad_context * vad = nullptr;
    Deadline deadline;
    ~Whisper() {
        if (vad) whisper_vad_free(vad);
        if (stt) whisper_free(stt);
    }
};

struct Plamo {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    Deadline deadline;
    ~Plamo() {
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

std::string string_arg(JNIEnv * env, jstring arg) {
    const char * p = env->GetStringUTFChars(arg, nullptr);
    if (!p) return {};
    std::string result(p);
    env->ReleaseStringUTFChars(arg, p);
    return result;
}

std::string byte_arg(JNIEnv * env, jbyteArray arg) {
    std::string result(env->GetArrayLength(arg), '\0');
    env->GetByteArrayRegion(arg, 0, result.size(),
                            reinterpret_cast<jbyte *>(result.data()));
    return result;
}

jbyteArray bytes(JNIEnv * env, const std::string & value) {
    auto result = env->NewByteArray(value.size());
    if (result) env->SetByteArrayRegion(result, 0, value.size(),
                                        reinterpret_cast<const jbyte *>(value.data()));
    return result;
}

std::vector<float> audio_arg(JNIEnv * env, jshortArray arg) {
    std::vector<jshort> pcm(env->GetArrayLength(arg));
    env->GetShortArrayRegion(arg, 0, pcm.size(), pcm.data());
    std::vector<float> result;
    result.reserve(pcm.size());
    for (auto sample : pcm) result.push_back(sample / 32768.0f);
    return result;
}

void quiet_whisper(ggml_log_level, const char *, void *) {}
}

#define JNI_ENGINE(name) Java_jp_mimishiori_phaseone_Native_##name

extern "C" JNIEXPORT jlong JNICALL JNI_ENGINE(openWhisper)(
        JNIEnv * env, jobject, jstring model, jstring vad_path) {
    whisper_log_set(quiet_whisper, nullptr);
    auto w = new Whisper;
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    auto vad_params = whisper_vad_default_context_params();
    vad_params.use_gpu = false;
    vad_params.n_threads = 1;
    w->stt = whisper_init_from_file_with_params(string_arg(env, model).c_str(), params);
    if (w->stt) {
        w->vad = whisper_vad_init_from_file_with_params(string_arg(env, vad_path).c_str(), vad_params);
    }
    if (w->stt && w->vad) {
        // The streaming VAD API preserves LSTM state, which allocation does not initialize.
        whisper_vad_reset_state(w->vad);
        return reinterpret_cast<jlong>(w);
    }
    delete w;
    return 0;
}

extern "C" JNIEXPORT jfloat JNICALL JNI_ENGINE(vad)(
        JNIEnv * env, jobject, jlong handle, jshortArray pcm) {
    auto w = reinterpret_cast<Whisper *>(handle);
    auto audio = audio_arg(env, pcm);
    if (!whisper_vad_detect_speech_no_reset(w->vad, audio.data(), audio.size())) return -1;
    return whisper_vad_n_probs(w->vad) == 1 ? whisper_vad_probs(w->vad)[0] : -1;
}

extern "C" JNIEXPORT void JNICALL JNI_ENGINE(resetVad)(JNIEnv *, jobject, jlong handle) {
    whisper_vad_reset_state(reinterpret_cast<Whisper *>(handle)->vad);
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_ENGINE(transcribe)(
        JNIEnv * env, jobject, jlong handle, jshortArray pcm, jint threads) {
    auto w = reinterpret_cast<Whisper *>(handle);
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.language = "en";
    params.n_threads = threads;
    params.translate = false;
    params.no_context = true;
    params.no_timestamps = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.temperature_inc = 0;
    params.abort_callback = Deadline::expired;
    params.abort_callback_user_data = &w->deadline;
    auto audio = audio_arg(env, pcm);
    if (audio.size() < WHISPER_SAMPLE_RATE) audio.resize(WHISPER_SAMPLE_RATE, 0);

    constexpr int samples_per_encoder_frame = 2 * WHISPER_HOP_LENGTH;
    constexpr int trailing_context_samples = 2 * WHISPER_SAMPLE_RATE;
    constexpr int min_audio_context_frames = 384;
    // Using just the clip and a short tail caused Whisper to repeat words on the fixture.
    const auto requested_frames = (audio.size() + trailing_context_samples +
        samples_per_encoder_frame - 1) / samples_per_encoder_frame;
    params.audio_ctx = std::min(
        whisper_n_audio_ctx(w->stt),
        std::max(min_audio_context_frames, static_cast<int>(requested_frames)));

    if (whisper_full(w->stt, params, audio.data(), audio.size()) != 0 ||
        Deadline::expired(&w->deadline)) return nullptr;
    std::string text;
    for (int i = 0; i < whisper_full_n_segments(w->stt); ++i) {
        text += whisper_full_get_segment_text(w->stt, i);
    }
    return bytes(env, text);
}

extern "C" JNIEXPORT void JNICALL JNI_ENGINE(abortWhisper)(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Whisper *>(handle)->deadline.cancelled = true;
}

extern "C" JNIEXPORT void JNICALL JNI_ENGINE(closeWhisper)(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Whisper *>(handle);
}

extern "C" JNIEXPORT jlong JNICALL JNI_ENGINE(openPlamo)(
        JNIEnv * env, jobject, jstring path, jint threads) {
    static std::once_flag backend;
    std::call_once(backend, llama_backend_init);
    auto p = new Plamo;
    auto model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    p->model = llama_model_load_from_file(string_arg(env, path).c_str(), model_params);
    if (p->model) {
        auto params = llama_context_default_params();
        params.n_ctx = 2048;
        params.n_batch = 512;
        params.n_threads = threads;
        params.n_threads_batch = threads;
        p->ctx = llama_init_from_model(p->model, params);
    }
    if (p->ctx) {
        llama_set_abort_callback(p->ctx, Deadline::expired, &p->deadline);
        return reinterpret_cast<jlong>(p);
    }
    delete p;
    return 0;
}

extern "C" JNIEXPORT jint JNICALL JNI_ENGINE(tokenCount)(
        JNIEnv * env, jobject, jlong handle, jbyteArray text) {
    auto p = reinterpret_cast<Plamo *>(handle);
    const auto data = byte_arg(env, text);
    const auto count = llama_tokenize(llama_model_get_vocab(p->model), data.data(), data.size(),
                                      nullptr, 0, false, true);
    return count < 0 ? -count : count;
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_ENGINE(translate)(
        JNIEnv * env, jobject, jlong handle, jbyteArray input, jlong budget_ms) {
    auto p = reinterpret_cast<Plamo *>(handle);
    p->deadline.until = budget_ms > 0
        ? Clock::now() + std::chrono::milliseconds(budget_ms)
        : Clock::time_point::max();
    auto prompt = byte_arg(env, input);
    const auto vocab = llama_model_get_vocab(p->model);
    std::vector<llama_token> tokens(2048);
    const int count = llama_tokenize(vocab, prompt.data(), prompt.size(),
                                     tokens.data(), tokens.size(), true, true);
    if (count <= 0 || count >= 2048) return nullptr;
    llama_memory_clear(llama_get_memory(p->ctx), true);
    for (int i = 0; i < count; i += 512) {
        if (Deadline::expired(&p->deadline) ||
            llama_decode(p->ctx, llama_batch_get_one(tokens.data() + i, std::min(512, count - i)))) {
            return nullptr;
        }
    }
    const auto tag = llama_vocab_bos(vocab);
    llama_token tag_token = -1;
    constexpr char tag_literal[] = "<|plamo:tag|>";
    llama_tokenize(vocab, tag_literal, sizeof(tag_literal) - 1, &tag_token, 1, false, true);
    const auto sampler = llama_sampler_init_greedy();
    std::string result;
    bool complete = false;
    for (int generated = 0; generated < std::min(512, 2048 - count); ++generated) {
        if (Deadline::expired(&p->deadline)) break;
        auto token = llama_sampler_sample(sampler, p->ctx, -1);
        if (llama_vocab_is_eog(vocab, token) || token == tag || token == tag_token) {
            complete = true;
            break;
        }
        char piece[256];
        const int n = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, true);
        if (n < 0) break;
        result.append(piece, n);
        if (llama_decode(p->ctx, llama_batch_get_one(&token, 1))) break;
    }
    llama_sampler_free(sampler);
    return complete && !Deadline::expired(&p->deadline) ? bytes(env, result) : nullptr;
}

extern "C" JNIEXPORT void JNICALL JNI_ENGINE(abortPlamo)(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Plamo *>(handle)->deadline.cancelled = true;
}

extern "C" JNIEXPORT void JNICALL JNI_ENGINE(closePlamo)(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Plamo *>(handle);
}
