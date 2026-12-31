// UsbIsoNative.kt <-> qiny/UsbIsoStream
#include <jni.h>

#include "qiny/UsbIsoStream.h"

namespace {
UsbIsoStream* of(jlong handle) { return reinterpret_cast<UsbIsoStream*>(handle); }
}

#define NATIVE(type, name) extern "C" JNIEXPORT type JNICALL Java_ink_music_playback_usb_UsbIsoNative_##name

NATIVE(jlong, open)(JNIEnv*, jobject, jint fd, jint endpoint, jint channels, jint slotBytes, jint bits, jint packetBytes, jint interval,
                    jint feedbackEndpoint, jint feedbackBytes, jint rate, jint ringFrames, jfloat gain) {
    UsbIsoStream::Config config;
    config.fd = fd;
    config.outEndpoint = uint8_t(endpoint);
    config.frameBytes = channels * slotBytes;
    config.subslotBytes = slotBytes;
    config.bitResolution = bits;
    config.maxPacketBytes = packetBytes;
    config.interval = interval;
    config.feedbackEndpoint = uint8_t(feedbackEndpoint);
    config.feedbackMaxPacketBytes = feedbackBytes;
    config.sampleRate = rate;
    config.ringBytes = ringFrames * config.frameBytes;
    config.gain = gain;
    // (as Qiny: 16 packets to a request, and as many requests as fill 128 ms)
    config.packetsPerUrb = 16;
    config.urbCount = 8;
    config.inFlightTargetMs = 128;
    return reinterpret_cast<jlong>(UsbIsoStream::create(config));
}

NATIVE(jint, write)(JNIEnv* env, jobject, jlong handle, jobject pcm, jint position, jint bytes) {
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(pcm));
    if (of(handle) == nullptr || data == nullptr || position < 0 || bytes < 0 || position + jlong(bytes) > env->GetDirectBufferCapacity(pcm)) return -1;
    return jint(of(handle)->write(data + position, size_t(bytes), 0));
}

NATIVE(void, setPaused)(JNIEnv*, jobject, jlong handle, jboolean paused) { of(handle)->setPaused(paused); }
NATIVE(void, setGain)(JNIEnv*, jobject, jlong handle, jfloat gain) { of(handle)->setGain(gain); }
NATIVE(void, flush)(JNIEnv*, jobject, jlong handle) { of(handle)->flushRing(); }

NATIVE(void, close)(JNIEnv*, jobject, jlong handle, jboolean settle) {
    if (settle) of(handle)->fadeOutAndSettle(140, 1500);
    of(handle)->stop();
    UsbIsoStream::destroy(of(handle));
}

NATIVE(void, stats)(JNIEnv* env, jobject, jlong handle, jlongArray out) {
    const UsbIsoStream::Stats now = of(handle)->stats();
    const jlong values[3] = {jlong(now.framesPlayed), jlong(now.framesQueued), jlong(now.underruns)};
    env->SetLongArrayRegion(out, 0, 3, values);
}
