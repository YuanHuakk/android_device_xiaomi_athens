// SPDX-License-Identifier: Apache-2.0

#include <BluetoothAudioSessionControl_V6.h>
#include <android-base/logging.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <optional>

#include "AptxAdaptiveBridge.h"
#include "bt_aptx.h"

namespace {

namespace bt = aidl::android::hardware::bluetooth::audio;
using Session = bt::BluetoothAudioSessionControl_V6;
constexpr auto kSession = bt::SessionType::A2DP_HARDWARE_OFFLOAD_ENCODING_DATAPATH;
// These are the C API values in the SM8850 PAL Bluetooth.h.
constexpr int kSuccess = 0;
constexpr int kUnsupported = 1;
constexpr int kFailure = 2;
constexpr int kDisconnected = 6;
constexpr int kReconfiguration = 8;
constexpr auto kControlTimeout = std::chrono::milliseconds(4500);
static_assert(sizeof(audio_aptx_ad_encoder_config_t) == 72);
static_assert(offsetof(audio_aptx_ad_encoder_config_t, sink_cap) == 60);

std::optional<bt::CodecConfiguration> GetAdaptiveConfig() {
    const auto config = Session::GetAudioConfig(kSession);
    if (config.getTag() != bt::AudioConfiguration::a2dpConfig) return std::nullopt;
    const auto& codec = config.get<bt::AudioConfiguration::a2dpConfig>();
    if (codec.codecType != bt::CodecType::APTX_ADAPTIVE ||
        codec.config.getTag() != bt::CodecConfiguration::CodecSpecific::aptxAdaptiveConfig) {
        return std::nullopt;
    }
    return codec;
}

int ToPalStatus(bt::BluetoothAudioStatus status) {
    switch (status) {
        case bt::BluetoothAudioStatus::SUCCESS:
            return kSuccess;
        case bt::BluetoothAudioStatus::UNSUPPORTED_CODEC_CONFIGURATION:
            return kUnsupported;
        case bt::BluetoothAudioStatus::RECONFIGURATION:
            return kReconfiguration;
        default:
            return kFailure;
    }
}

class AdaptiveStream {
  public:
    bool OwnsStream() const { return owns_stream_; }

    int Start() { return Control(true); }
    int Suspend() { return Control(false); }

    // A2DP StopStream does not return a control ACK to PAL. Wait for the
    // acknowledged suspend before allowing another start on this session.
    void Stop() { Control(false, true); }

    void SetLowLatency(bool enabled) { low_latency_ = enabled; }

  private:
    int Control(bool start, bool release_stream = false) {
        std::lock_guard command_lock(command_mutex_);
        const bool owns_stream = release_stream ? owns_stream_.exchange(false) : owns_stream_.load();
        if (!GetAdaptiveConfig().has_value()) return kDisconnected;
        if (!start && !owns_stream) return kSuccess;

        if (cookie_ == bt::kObserversCookieUndefined) {
            cookie_ = Session::RegisterControlResultCback(
                    kSession,
                    {.control_result_cb_ =
                             [this](uint16_t, bool start_reply, bt::BluetoothAudioStatus status) {
                                 std::lock_guard lock(event_mutex_);
                                 if (pending_ == start_reply) {
                                     reply_ = ToPalStatus(status);
                                     event_.notify_one();
                                 }
                             },
                     .session_changed_cb_ =
                             [this](uint16_t) {
                                 std::lock_guard lock(event_mutex_);
                                 owns_stream_ = false;
                                 timed_out_ = false;
                                 if (pending_.has_value()) {
                                     reply_ = kDisconnected;
                                     event_.notify_one();
                                 }
                             },
                     .audio_configuration_changed_cb_ = {},
                     .low_latency_mode_allowed_cb_ = {}});
            if (cookie_ == bt::kObserversCookieUndefined) return kFailure;
        }

        std::unique_lock event_lock(event_mutex_);
        // A late ACK cannot be distinguished from a fresh command until the
        // provider starts or ends the session.
        if (timed_out_) return kFailure;
        pending_ = start;
        reply_.reset();
        event_lock.unlock();
        const bool sent = start ? Session::StartStream(kSession, low_latency_)
                                : Session::SuspendStream(kSession);
        event_lock.lock();
        if (sent &&
            !event_.wait_for(event_lock, kControlTimeout, [this] { return reply_.has_value(); })) {
            timed_out_ = true;
            LOG(WARNING) << "aptX Adaptive: timed out waiting for Bluetooth stream control";
        }
        pending_.reset();
        int result = sent ? reply_.value_or(kFailure) : kDisconnected;
        if (start && result == kSuccess) owns_stream_ = true;
        return result;
    }

    std::mutex command_mutex_;
    uint16_t cookie_ = bt::kObserversCookieUndefined;
    std::atomic<bool> owns_stream_{false};
    std::atomic<bool> low_latency_{false};
    std::mutex event_mutex_;
    std::condition_variable event_;
    std::optional<bool> pending_;
    std::optional<int> reply_;
    bool timed_out_ = false;
};

AdaptiveStream& GetAdaptiveStream() {
    // The registered observer shares the audio HAL process lifetime.
    static auto* const stream = new AdaptiveStream;
    return *stream;
}

std::optional<audio_aptx_ad_encoder_config_t> ToPalConfig(const bt::CodecConfiguration& config) {
    const auto& aptx =
            config.config.get<bt::CodecConfiguration::CodecSpecific::aptxAdaptiveConfig>();
    unsigned rate;
    switch (aptx.sampleRateHz) {
        case 48000:
            rate = APTX_AD_48;
            break;
        case 96000:
            rate = APTX_AD_96;
            break;
        default:
            return std::nullopt;
    }
    audio_aptx_ad_encoder_config_t pal{};
    if (aptx.aptxAdaptiveConfigStream.size() != sizeof(pal.sink_cap)) return std::nullopt;
    pal.sampling_rate = rate;
    pal.mtu = config.peerMtu;
    pal.channel_mode = static_cast<int32_t>(aptx.channelMode);
    pal.min_sink_modeA = aptx.sinkBufferingMs.minLowLatency;
    pal.max_sink_modeA = aptx.sinkBufferingMs.maxLowLatency;
    pal.min_sink_modeB = aptx.sinkBufferingMs.minHighQuality;
    pal.max_sink_modeB = aptx.sinkBufferingMs.maxHighQuality;
    pal.min_sink_modeC = aptx.sinkBufferingMs.minTws;
    pal.max_sink_modeC = aptx.sinkBufferingMs.maxTws;
    pal.encoder_mode = static_cast<uint32_t>(aptx.aptxMode);
    pal.TTP_modeA_low = static_cast<uint8_t>(aptx.ttp.lowLowLatency);
    pal.TTP_modeA_high = static_cast<uint8_t>(aptx.ttp.highLowLatency);
    pal.TTP_modeB_low = static_cast<uint8_t>(aptx.ttp.lowHighQuality);
    pal.TTP_modeB_high = static_cast<uint8_t>(aptx.ttp.highHighQuality);
    pal.TTP_TWS_low = static_cast<uint8_t>(aptx.ttp.lowTws);
    pal.TTP_TWS_high = static_cast<uint8_t>(aptx.ttp.highTws);
    pal.bits_per_sample = aptx.bitsPerSample;
    pal.input_mode = static_cast<uint32_t>(aptx.inputMode);
    pal.fade_duration = aptx.inputFadeDurationMs;
    std::copy(aptx.aptxAdaptiveConfigStream.begin(), aptx.aptxAdaptiveConfigStream.end(),
              pal.sink_cap);
    return pal;
}

void* GetCodecConfig(uint8_t* multicast, uint8_t* device_count, audio_format_t* format) {
    if (!GetAdaptiveStream().OwnsStream() || format == nullptr) return nullptr;
    const auto config = GetAdaptiveConfig();
    if (!config.has_value()) return nullptr;
    const auto converted = ToPalConfig(*config);
    if (!converted.has_value()) return nullptr;

    // PAL retains this pointer and serializes configuration and consumption for
    // its one Classic A2DP source device.
    static audio_aptx_ad_encoder_config_t payload;
    payload = *converted;
    if (multicast != nullptr) *multicast = 0;
    if (device_count != nullptr) *device_count = 1;
    *format = static_cast<audio_format_t>(CODEC_TYPE_APTX_AD);
    LOG(INFO) << "PAL aptX Adaptive encoder configuration ready";
    return &payload;
}

uint16_t GetLatencyMs() {
    bt::PresentationPosition position;
    if (!Session::GetPresentationPosition(kSession, position)) return 0;
    const auto latency_ms = position.remoteDeviceAudioDelayNanos / 1000000;
    return static_cast<uint16_t>(std::clamp<int64_t>(latency_ms, 0, UINT16_MAX));
}

int GetLatencyModes(size_t* count, size_t max, uint32_t* modes) {
    if (count == nullptr || (max != 0 && modes == nullptr)) return -EINVAL;
    *count = 0;
    for (const auto mode : Session::GetSupportedLatencyModes(kSession)) {
        if (*count == max) break;
        if (mode == bt::LatencyMode::LOW_LATENCY) modes[(*count)++] = AUDIO_LATENCY_MODE_LOW;
        if (mode == bt::LatencyMode::FREE) modes[(*count)++] = AUDIO_LATENCY_MODE_FREE;
    }
    return 0;
}

int SetLatencyMode(uint32_t mode) {
    if (mode != AUDIO_LATENCY_MODE_FREE && mode != AUDIO_LATENCY_MODE_LOW) return -EINVAL;
    const bool low_latency = mode == AUDIO_LATENCY_MODE_LOW;
    GetAdaptiveStream().SetLowLatency(low_latency);
    Session::SetLatencyMode(kSession,
                            low_latency ? bt::LatencyMode::LOW_LATENCY : bt::LatencyMode::FREE);
    return 0;
}

}  // namespace

extern "C" const AptxAdaptiveBridge* athens_aptx_adaptive_bridge() {
    static const AptxAdaptiveBridge bridge = {
            .is_ready = [] { return GetAdaptiveConfig().has_value(); },
            .owns_stream = [] { return GetAdaptiveStream().OwnsStream(); },
            .start = [] { return GetAdaptiveStream().Start(); },
            .suspend = [] { return GetAdaptiveStream().Suspend(); },
            .stop = [] { GetAdaptiveStream().Stop(); },
            .get_codec_config = GetCodecConfig,
            .get_latency_ms = GetLatencyMs,
            .get_latency_modes = GetLatencyModes,
            .set_latency_mode = SetLatencyMode};
    return &bridge;
}
