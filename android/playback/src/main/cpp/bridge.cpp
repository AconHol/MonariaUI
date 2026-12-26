// The way from NativeLossless.kt to the decoders in qiny/ (MIT, see NOTICE).
#include <jni.h>

#include "qiny/AlacDecoderCore.h"
#include "qiny/ApeDecoderCore.h"
#include "qiny/PcmWriter.h"

using namespace qiny;

namespace {

/** The encoding that keeps every bit; NativeLossless.kt has the same rule. */
PcmEncoding EncodingOf(int32_t bits) {
    return bits <= 16 ? PcmEncoding::kInt16 : bits <= 24 ? PcmEncoding::kInt24 : PcmEncoding::kInt32;
}

/** Room for [bytes] at [position] of a direct buffer, or null. */
uint8_t* Room(JNIEnv* env, jobject buffer, int64_t position, int64_t bytes) {
    auto* start = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (start == nullptr || position < 0 || bytes < 0 || position + bytes > env->GetDirectBufferCapacity(buffer)) return nullptr;
    return start + position;
}

struct Ape {
    explicit Ape(const ApeConfig& config) : core(config), channels(config.channelCount), encoding(EncodingOf(config.bitsPerSample)) {}
    ApeDecoderCore core;
    int32_t channels;
    PcmEncoding encoding;
};

struct Alac {
    explicit Alac(const AlacConfig& config) : core(config) {}
    AlacDecoderCore core;
};

// ALAC keeps the channels in an order of its own (centre first), Android wants left, right, centre, LFE, then the back ones.
constexpr int8_t kAlacOrder[8][8] = {
        {0}, {0, 1}, {1, 2, 0}, {1, 2, 0, 3}, {1, 2, 0, 3, 4}, {1, 2, 0, 5, 3, 4}, {1, 2, 0, 6, 3, 4, 5}, {3, 4, 0, 7, 5, 6, 1, 2}};

}  // namespace

#define NATIVE(type, name) extern "C" JNIEXPORT type JNICALL Java_ink_music_playback_codec_NativeLossless_##name

NATIVE(jlong, apeOpen)(JNIEnv*, jobject, jint version, jint level, jint flags, jint rate, jint channels, jint bits, jint blocks) {
    auto* ape = new Ape({version, level, flags, rate, channels, bits, blocks});
    if (ape->core.isValid()) return reinterpret_cast<jlong>(ape);
    delete ape;
    return 0;
}

NATIVE(jboolean, apeBegin)(JNIEnv*, jobject, jlong handle, jint blocks, jint skip) {
    return reinterpret_cast<Ape*>(handle)->core.begin(blocks, skip);
}

NATIVE(jboolean, apeAppend)(JNIEnv* env, jobject, jlong handle, jobject data, jint position, jint size) {
    const uint8_t* from = Room(env, data, position, size);
    return from != nullptr && reinterpret_cast<Ape*>(handle)->core.append(from, size);
}

NATIVE(jint, apePending)(JNIEnv*, jobject, jlong handle, jint target, jboolean last) {
    return reinterpret_cast<Ape*>(handle)->core.pending(target, last);
}

NATIVE(jint, apeDecode)(JNIEnv* env, jobject, jlong handle, jint target, jboolean last, jobject out) {
    auto* ape = reinterpret_cast<Ape*>(handle);
    const int64_t bytes = static_cast<int64_t>(ape->core.pending(target, last)) * PcmFrameByteCount(1, ape->channels, ape->encoding);
    uint8_t* to = Room(env, out, 0, bytes);
    return to == nullptr ? 0 : ape->core.decode(target, last, ape->encoding, to);
}

NATIVE(void, apeClose)(JNIEnv*, jobject, jlong handle) { delete reinterpret_cast<Ape*>(handle); }

NATIVE(jlong, alacOpen)(JNIEnv*, jobject, jint frameLength, jint bits, jint pb, jint mb, jint kb, jint channels) {
    return reinterpret_cast<jlong>(new Alac({frameLength, bits, pb, mb, kb, channels}));
}

/** The number of samples per channel, or less than 1 when the packet is damaged. */
NATIVE(jint, alacDecode)(JNIEnv* env, jobject, jlong handle, jobject data, jint position, jint size) {
    const uint8_t* from = Room(env, data, position, size);
    return from == nullptr ? 0 : reinterpret_cast<Alac*>(handle)->core.decode(from, size);
}

NATIVE(void, alacWrite)(JNIEnv* env, jobject, jlong handle, jobject out) {
    const auto& core = reinterpret_cast<Alac*>(handle)->core;
    const int32_t channels = core.channelCount();
    const PcmEncoding encoding = EncodingOf(core.bitDepth());
    uint8_t* to = Room(env, out, 0, PcmFrameByteCount(core.sampleCount(), channels, encoding));
    if (to == nullptr) return;
    const int32_t* ordered[8];
    for (int32_t i = 0; i < channels; ++i) ordered[i] = core.channels()[kAlacOrder[channels - 1][i]];
    WritePcm(ordered, core.sampleCount(), channels, core.bitDepth(), encoding, to);
}

NATIVE(void, alacClose)(JNIEnv*, jobject, jlong handle) { delete reinterpret_cast<Alac*>(handle); }
