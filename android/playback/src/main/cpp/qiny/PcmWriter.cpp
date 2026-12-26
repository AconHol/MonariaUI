#include "PcmWriter.h"

#include <utility>

namespace qiny {

namespace {

int32_t BytesPerSample(PcmEncoding encoding) {
    switch (encoding) {
        case PcmEncoding::kInt16:
            return 2;
        case PcmEncoding::kInt24:
            return 3;
        case PcmEncoding::kFloat:
        case PcmEncoding::kInt32:
            return 4;
    }
    // 枚举已穷举；C++23 的 unreachable 让编译器直接按此优化，不留静默的兜底值
    std::unreachable();
}

/**
 * 把位深缩放到目标字长的循环体。
 * 移位量在循环外算好：逐样本比较两个位深会让内层多一条分支与移位计算。
 */
template <typename kWrite>
inline void ForEachSample(const int32_t* const* samples, int32_t sampleCount,
                          int32_t channelCount, int32_t shift, kWrite write) {
    if (shift == 0) {
        for (int32_t index = 0; index < sampleCount; ++index) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                write(samples[channel][index]);
            }
        }
    } else if (shift > 0) {
        for (int32_t index = 0; index < sampleCount; ++index) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                write(samples[channel][index] >> shift);
            }
        }
    } else {
        const int32_t left = -shift;
        for (int32_t index = 0; index < sampleCount; ++index) {
            for (int32_t channel = 0; channel < channelCount; ++channel) {
                write(samples[channel][index] << left);
            }
        }
    }
}

inline void PutInt24(uint8_t* dst, int32_t value) {
    dst[0] = static_cast<uint8_t>(value & 0xFF);
    dst[1] = static_cast<uint8_t>((value >> 8) & 0xFF);
    dst[2] = static_cast<uint8_t>((value >> 16) & 0xFF);
}

}  // namespace

int32_t PcmFrameByteCount(int32_t sampleCount, int32_t channelCount, PcmEncoding encoding) {
    return sampleCount * channelCount * BytesPerSample(encoding);
}

void WritePcm(const int32_t* const* samples, int32_t sampleCount, int32_t channelCount,
              int32_t bitDepth, PcmEncoding encoding, uint8_t* dst) {
    switch (encoding) {
        case PcmEncoding::kFloat: {
            const float scale = static_cast<float>(1LL << (bitDepth - 1));
            auto* out = reinterpret_cast<float*>(dst);
            for (int32_t index = 0; index < sampleCount; ++index) {
                for (int32_t channel = 0; channel < channelCount; ++channel) {
                    *out++ = static_cast<float>(samples[channel][index]) / scale;
                }
            }
            return;
        }
        case PcmEncoding::kInt16: {
            int16_t* out = reinterpret_cast<int16_t*>(dst);
            ForEachSample(samples, sampleCount, channelCount, bitDepth - 16,
                          [out](int32_t value) mutable { *out++ = static_cast<int16_t>(value); });
            return;
        }
        case PcmEncoding::kInt24: {
            uint8_t* cursor = dst;
            ForEachSample(samples, sampleCount, channelCount, bitDepth - 24,
                          [&cursor](int32_t value) {
                              PutInt24(cursor, value);
                              cursor += 3;
                          });
            return;
        }
        case PcmEncoding::kInt32: {
            int32_t* out = reinterpret_cast<int32_t*>(dst);
            ForEachSample(samples, sampleCount, channelCount, bitDepth - 32,
                          [out](int32_t value) mutable { *out++ = value; });
            return;
        }
    }
}

}  // namespace qiny
