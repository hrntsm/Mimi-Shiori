#include <android/log.h>
#include <dlfcn.h>

struct OrtApiBase;
struct OrtStatus;
struct OrtSessionOptions;

namespace {
using GetApiBase = const OrtApiBase * (*)();
using AppendCpu = OrtStatus * (*)(OrtSessionOptions *, int);

struct Backend {
    GetApiBase get_api_base;
    AppendCpu append_cpu;
};

const Backend & backend() {
    // Moonshine's prebuilt ELF requires VERS_1.23.2. A direct ORT upgrade
    // cannot satisfy that link, although the newer ORT still serves C API 23.
    static const Backend instance = [] {
        auto * handle = dlopen("libmimi_ort_backend.so", RTLD_NOW | RTLD_LOCAL);
        if (!handle) __android_log_assert("handle", "MimiOrt", "%s", dlerror());
        const Backend api{
            reinterpret_cast<GetApiBase>(dlsym(handle, "OrtGetApiBase")),
            reinterpret_cast<AppendCpu>(dlsym(handle, "OrtSessionOptionsAppendExecutionProvider_CPU")),
        };
        if (!api.get_api_base || !api.append_cpu) {
            __android_log_assert("api", "MimiOrt", "Missing ONNX Runtime C API exports");
        }
        return api;
    }();
    return instance;
}
}

extern "C" const OrtApiBase * OrtGetApiBase() {
    return backend().get_api_base();
}

extern "C" OrtStatus * OrtSessionOptionsAppendExecutionProvider_CPU(
        OrtSessionOptions * options, int use_arena) {
    return backend().append_cpu(options, use_arena);
}
