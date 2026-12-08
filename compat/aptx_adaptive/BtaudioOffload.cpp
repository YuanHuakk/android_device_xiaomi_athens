// SPDX-License-Identifier: Apache-2.0

#include <android-base/logging.h>
#include <android-base/properties.h>
#include <dlfcn.h>

#include <cerrno>

#include "AptxAdaptiveBridge.h"

// The SM8850 PAL declares this enum in its C++ Bluetooth.h. Keep the same
// type name on the C entry points for cross-DSO indirect-call checks.
enum tSESSION_TYPE : unsigned int { A2DP_HARDWARE_OFFLOAD_DATAPATH = 2 };

namespace {

constexpr int kFailure = 2;

void* GetStockHandle() {
    static void* const handle = [] {
        auto* library = dlopen("btaudio_offload_if_stock.so", RTLD_NOW | RTLD_LOCAL);
        if (library == nullptr) {
            LOG(ERROR) << "Failed to load stock Bluetooth offload interface: " << dlerror();
        }
        return library;
    }();
    return handle;
}

template <typename Function>
Function GetStockFunction(const char* name) {
    auto* handle = GetStockHandle();
    if (handle == nullptr) return nullptr;
    auto fn = reinterpret_cast<Function>(dlsym(handle, name));
    if (fn == nullptr) LOG(ERROR) << "Stock Bluetooth offload entry point missing: " << name;
    return fn;
}

template <typename Result, typename... Args>
Result CallStock(const char* name, Result failure, Args... args) {
    auto fn = GetStockFunction<Result (*)(Args...)>(name);
    return fn == nullptr ? failure : fn(args...);
}

template <typename... Args>
void CallStockVoid(const char* name, Args... args) {
    if (auto fn = GetStockFunction<void (*)(Args...)>(name); fn != nullptr) fn(args...);
}

const AptxAdaptiveBridge* GetBridge(tSESSION_TYPE session_type) {
    static const bool enabled = android::base::GetBoolProperty(
            "ro.bluetooth.a2dp_aptx_adaptive_offload.supported", false);
    if (session_type != A2DP_HARDWARE_OFFLOAD_DATAPATH || !enabled) return nullptr;
    // Load in a separate local dependency group to keep the stock QTI V5
    // session symbols out of the source V6 bridge's lookup scope.
    static const AptxAdaptiveBridge* const bridge = [] {
        auto* handle = dlopen("libathens_aptx_adaptive_v6.so", RTLD_NOW | RTLD_LOCAL);
        if (handle == nullptr) {
            LOG(ERROR) << "Failed to load the Athens aptX Adaptive bridge: " << dlerror();
            return static_cast<const AptxAdaptiveBridge*>(nullptr);
        }
        auto entry = reinterpret_cast<decltype(&athens_aptx_adaptive_bridge)>(
                dlsym(handle, "athens_aptx_adaptive_bridge"));
        if (entry == nullptr)
            LOG(ERROR) << "Athens aptX Adaptive bridge API missing: " << dlerror();
        return entry != nullptr ? entry() : nullptr;
    }();
    return bridge;
}

}  // namespace

extern "C" int audio_stream_open_api(tSESSION_TYPE type) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->is_ready()) return 0;
    return CallStock(__func__, kFailure, type);
}

extern "C" int audio_stream_close_api(tSESSION_TYPE type) {
    const auto* bridge = GetBridge(type);
    const bool adaptive = bridge != nullptr && (bridge->owns_stream() || bridge->is_ready());
    if (adaptive) bridge->stop();
    const int stock_result = CallStock(__func__, 0, type);
    return adaptive ? 1 : stock_result;
}

extern "C" int audio_start_stream_api(tSESSION_TYPE type) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->is_ready()) {
        return bridge->start();
    }
    return CallStock(__func__, kFailure, type);
}

extern "C" int audio_stop_stream_api(tSESSION_TYPE type) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->owns_stream()) {
        bridge->stop();
        return 0;
    }
    return CallStock(__func__, -ENOSYS, type);
}

extern "C" int audio_suspend_stream_api(tSESSION_TYPE type) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->owns_stream()) {
        return bridge->suspend();
    }
    return CallStock(__func__, kFailure, type);
}

extern "C" int audio_check_a2dp_ready_api(tSESSION_TYPE type) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->is_ready()) return 1;
    return CallStock(__func__, 0, type);
}

extern "C" void* audio_get_codec_config_api(tSESSION_TYPE type, uint8_t* multicast,
                                            uint8_t* device_count, audio_format_t* format) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->owns_stream()) {
        return bridge->get_codec_config(multicast, device_count, format);
    }
    return CallStock(__func__, static_cast<void*>(nullptr), type, multicast, device_count, format);
}

extern "C" uint16_t audio_sink_get_a2dp_latency_api(tSESSION_TYPE type) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->owns_stream()) {
        return bridge->get_latency_ms();
    }
    return CallStock(__func__, uint16_t{0}, type);
}

extern "C" int audio_stream_get_supported_latency_modes_api(tSESSION_TYPE type, size_t* count,
                                                            size_t max, uint32_t* modes) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->is_ready()) {
        return bridge->get_latency_modes(count, max, modes);
    }
    return CallStock(__func__, -ENOSYS, type, count, max, modes);
}

extern "C" int audio_stream_set_latency_mode_api(tSESSION_TYPE type, uint32_t mode) {
    if (const auto* bridge = GetBridge(type); bridge != nullptr && bridge->is_ready()) {
        return bridge->set_latency_mode(mode);
    }
    return CallStock(__func__, -ENOSYS, type, mode);
}

// These are the remaining stock entry points resolved by Athens PAL. Keep
// forwarding them so its non-Adaptive and pre-session paths retain their
// existing behavior.
extern "C" void bt_audio_pre_init() {
    CallStockVoid(__func__);
}

extern "C" int audio_stream_open() {
    return CallStock(__func__, kFailure);
}

extern "C" int audio_stream_close() {
    return CallStock(__func__, 0);
}

extern "C" int audio_start_stream() {
    return CallStock(__func__, kFailure);
}

extern "C" int audio_stop_stream() {
    return CallStock(__func__, -ENOSYS);
}

extern "C" int audio_suspend_stream() {
    return CallStock(__func__, kFailure);
}

extern "C" int audio_check_a2dp_ready() {
    return CallStock(__func__, 0);
}

extern "C" uint16_t audio_sink_get_a2dp_latency() {
    return CallStock(__func__, uint16_t{0});
}

extern "C" void* audio_get_codec_config(uint8_t* multicast, uint8_t* device_count,
                                        audio_format_t* format) {
    return CallStock(__func__, static_cast<void*>(nullptr), multicast, device_count, format);
}

extern "C" bool audio_is_scrambling_enabled() {
    return CallStock(__func__, false);
}

extern "C" void audio_handoff_triggered() {
    CallStockVoid(__func__);
}

extern "C" void clear_a2dpsuspend_flag() {
    CallStockVoid(__func__);
}

extern "C" void update_metadata(tSESSION_TYPE type, void* metadata) {
    CallStockVoid(__func__, type, metadata);
}
