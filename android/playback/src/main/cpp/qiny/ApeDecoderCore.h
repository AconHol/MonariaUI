// APE（Monkey's Audio 3.99+）帧解码：范围编码熵解码 → 自适应预测 → NN 滤波 → 立体声/声道还原。
//
// 帧间无状态（文件头字段由调用方传入），实例由单个解码线程独占。
//
// Changed for Monaria: a frame lasts up to 27 seconds, so it is taken in pieces (append) and given out in pieces
// (decode), instead of as a whole. Damaged frames continue as silence. The compatibility mode for 24-bit files of
// Monkey's Audio before 8.50 also covers the last stage of the predictor, as in the official decoder.
#ifndef QINY_APE_DECODER_CORE_H_
#define QINY_APE_DECODER_CORE_H_

#include <cstdint>

#include "PcmWriter.h"

namespace qiny {

/** APE 描述符/头里与解码有关的字段 */
struct ApeConfig {
    int32_t fileVersion;
    int32_t compressionLevel;
    int32_t formatFlags;
    int32_t sampleRate;
    int32_t channelCount;
    int32_t bitsPerSample;
    /** 普通帧样本数（blocksPerFrame），用于预置缓冲 */
    int32_t maxBlockSize;
};

class ApeDecoderCore {
public:
    explicit ApeDecoderCore(const ApeConfig& config);
    ~ApeDecoderCore();

    ApeDecoderCore(const ApeDecoderCore&) = delete;
    ApeDecoderCore& operator=(const ApeDecoderCore&) = delete;

    /** Starts a frame of [frameBlocks] samples per channel. Its data starts [skipBytes] (0..3) before the frame, on a word. */
    bool begin(int32_t frameBlocks, int32_t skipBytes);
    /** Adds the next bytes of the frame. */
    bool append(const uint8_t* data, int32_t length);
    /** The most samples per channel that decode() may give now, 0 when it waits for more of the frame. */
    int32_t pending(int32_t target, bool last) const;
    /**
     * Decodes on, up to sample [target] of the frame, as far as the data goes ([last]: all of it is there).
     * Writes interleaved samples to [out], which holds pending() of them, and returns how many.
     */
    int32_t decode(int32_t target, bool last, PcmEncoding encoding, uint8_t* out);

    bool isValid() const;
    /** Whether the last frame was damaged. */
    bool damaged() const;

private:
    struct Impl;
    Impl* impl_;
};

}  // namespace qiny

#endif  // QINY_APE_DECODER_CORE_H_