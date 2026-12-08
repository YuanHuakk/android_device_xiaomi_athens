// SPDX-License-Identifier: Apache-2.0

#pragma once

#include <system/audio.h>

struct AptxAdaptiveBridge {
    bool (*is_ready)();
    bool (*owns_stream)();
    int (*start)();
    int (*suspend)();
    void (*stop)();
    void* (*get_codec_config)(uint8_t* multicast, uint8_t* device_count, audio_format_t* format);
    uint16_t (*get_latency_ms)();
    int (*get_latency_modes)(size_t* count, size_t max, uint32_t* modes);
    int (*set_latency_mode)(uint32_t mode);
};

extern "C" const AptxAdaptiveBridge* athens_aptx_adaptive_bridge();
