// The isochronous USB stream against a pretended kernel: a DAC that takes its packets in real time and keeps what it
// was sent. Runs on the computer: bash tools/usb-stream-test.sh
#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <deque>
#include <mutex>
#include <thread>
#include <vector>
#include <fcntl.h>
#include <linux/usb/ch9.h>
#include <linux/usbdevice_fs.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include "UsbIsoStream.h"

namespace {
using Clock = std::chrono::steady_clock;

struct Dac {
    std::mutex lock;
    std::deque<std::pair<Clock::time_point, usbdevfs_urb*>> sent;
    std::vector<uint8_t> heard;
    Clock::time_point free{};
    bool gone = false;
    int lost = 0;   // packets to lose

    int submit(usbdevfs_urb* urb) {
        std::lock_guard<std::mutex> hold(lock);
        if (gone) { errno = ENODEV; return -1; }
        const auto now = Clock::now();
        if (free < now) free = now;
        free += std::chrono::microseconds(urb->number_of_packets * 125);   // high speed, a packet each 125 us
        sent.push_back({free, urb});
        return 0;
    }
    int reap(usbdevfs_urb** out) {
        std::lock_guard<std::mutex> hold(lock);
        if (gone && sent.empty()) { errno = ENODEV; return -1; }
        if (sent.empty() || (!gone && sent.front().first > Clock::now())) { errno = EAGAIN; return -1; }
        usbdevfs_urb* urb = sent.front().second;
        sent.pop_front();
        const uint8_t* at = static_cast<uint8_t*>(urb->buffer);
        for (int i = 0; i < urb->number_of_packets; ++i) {
            auto& packet = urb->iso_frame_desc[i];
            if (lost > 0) --lost; else if (!gone) { packet.actual_length = packet.length; heard.insert(heard.end(), at, at + packet.length); }
            at += packet.length;
        }
        urb->status = gone ? -ENODEV : 0;
        *out = urb;
        return 0;
    }
    std::vector<uint8_t> out() { std::lock_guard<std::mutex> hold(lock); return heard; }
} dac;

int failures = 0;
void check(bool right, const char* what, long long got = 0) {
    if (right) printf("ok    %s\n", what); else { printf("FAIL  %s (%lld)\n", what, got); ++failures; }
}
void nap(int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }

UsbIsoStream* open(int rate, int slot, int bits, float gain) {
    { std::lock_guard<std::mutex> hold(dac.lock); dac.heard.clear(); dac.sent.clear(); dac.gone = false; dac.lost = 0; }
    UsbIsoStream::Config config;
    config.fd = STDIN_FILENO; config.outEndpoint = 1; config.frameBytes = 2 * slot; config.subslotBytes = slot; config.bitResolution = bits;
    config.maxPacketBytes = 1024; config.sampleRate = rate; config.interval = 1; config.packetsPerUrb = 16; config.urbCount = 8;
    config.inFlightTargetMs = 128; config.ringBytes = rate / 2 * 2 * slot; config.gain = gain;
    return UsbIsoStream::create(config);
}

// a frame's number in every sample, so that a hole or a repeat shows (loud enough to survive a fade's end)
std::vector<uint8_t> numbered(int from, int frames, int slot) {
    std::vector<uint8_t> out;
    for (int f = from; f < from + frames; ++f) for (int c = 0; c < 2; ++c) {
        const int32_t v = (f + 1) * (c ? -1 : 1);
        for (int b = 0; b < slot; ++b) out.push_back(uint8_t(v >> (8 * b)));
    }
    return out;
}
int32_t sample(const std::vector<uint8_t>& data, size_t frame, int channel, int slot) {
    uint32_t v = 0;
    for (int b = 0; b < slot; ++b) v |= uint32_t(data[(frame * 2 + channel) * slot + b]) << (8 * (4 - slot + b));
    return int32_t(v) >> (8 * (4 - slot));
}
size_t write(UsbIsoStream* stream, const std::vector<uint8_t>& data) {
    size_t at = 0;
    while (at < data.size()) { const long n = stream->write(data.data() + at, data.size() - at, 8); if (n < 0) break; at += n; }
    return at;
}
bool contains(const std::vector<uint8_t>& all, const uint8_t* part, size_t bytes) {
    return std::search(all.begin(), all.end(), part, part + bytes) != all.end();
}
}  // namespace

extern "C" int __wrap_ioctl(int, unsigned long request, ...) {
    va_list list; va_start(list, request); void* arg = va_arg(list, void*); va_end(list);
    if (request == USBDEVFS_GET_SPEED) return USB_SPEED_HIGH;
    if (request == USBDEVFS_SUBMITURB) return dac.submit(static_cast<usbdevfs_urb*>(arg));
    if (request == USBDEVFS_REAPURBNDELAY) return dac.reap(static_cast<usbdevfs_urb**>(arg));
    errno = EINVAL; return -1;
}
extern "C" int __wrap_poll(pollfd* fds, nfds_t, int) { usleep(300); fds->revents = 0; return 0; }

int main() {
    {   // every bit as it was written, in order, nothing twice
        auto* s = open(96000, 3, 24, 1.0f);
        const auto data = numbered(0, 96000, 3);
        write(s, data); s->drain(); nap(170);
        const size_t from = size_t(96000 * 0.2) * 6;   // after the fade at the start
        check(contains(dac.out(), data.data() + from, data.size() - from), "24 bits at 96 kHz arrive unchanged");
        check(s->stats().framesPlayed == 96000, "every frame counted as played");
        check(s->stats().framesQueued == 0, "nothing left in the buffer");
        UsbIsoStream::destroy(s);
    }
    {   // the pace, and a frame count that is not a whole number per packet
        auto* s = open(44100, 2, 16, 1.0f);
        const auto data = numbered(0, 44100, 2);
        const auto begin = Clock::now();
        write(s, data); s->drain(); nap(170);
        const double took = std::chrono::duration<double>(Clock::now() - begin).count();
        check(s->stats().framesPlayed == 44100 && took > 1.0 && took < 1.6, "44.1 kHz plays at its own pace");
        UsbIsoStream::destroy(s);
    }
    {   // volume
        auto* s = open(48000, 3, 24, 0.5f);
        std::vector<uint8_t> loud;
        for (int f = 0; f < 72000 * 2; ++f) for (int b = 0; b < 3; ++b) loud.push_back(uint8_t(0x400000 >> (8 * b)));
        std::thread player([&] { write(s, loud); });
        nap(700);
        auto heard = dac.out(); size_t frames = heard.size() / 6;
        check(sample(heard, frames - 1, 0, 3) == 0x200000, "half the volume");
        s->setGain(0.25f); nap(200);
        heard = dac.out(); frames = heard.size() / 6;
        check(sample(heard, frames - 1, 1, 3) == 0x100000, "a volume key is heard within 200 ms");
        int most = 0;
        for (size_t f = 20000; f + 1 < frames; ++f) most = std::max(most, std::abs(sample(heard, f, 0, 3) - sample(heard, f + 1, 0, 3)));
        check(most < 0x400000 / 900, "without a step");
        player.join(); UsbIsoStream::destroy(s);
    }
    {   // pause: the sound fades, the stream goes on in silence, then goes on where it stood
        auto* s = open(48000, 4, 32, 1.0f);
        const auto data = numbered(1 << 20, 48000, 4);
        std::thread player([&] { write(s, data); });
        nap(400); s->setPaused(true); nap(200);
        const uint64_t stood = s->stats().framesPlayed;
        const auto heard = dac.out(); const size_t frames = heard.size() / 8;
        check(sample(heard, frames - 1, 0, 4) == 0, "a pause is silent");
        nap(1300);
        check(s->stats().framesPlayed == stood, "and stands still");
        s->setPaused(false); player.join(); s->drain(); nap(170);
        check(s->stats().framesPlayed == 48000, "then goes on without losing a frame", s->stats().framesPlayed);
        UsbIsoStream::destroy(s);
    }
    {   // a jump: what was still on its way does not count
        auto* s = open(48000, 2, 16, 1.0f);
        write(s, numbered(0, 24000, 2)); nap(300);
        s->setPaused(true); s->flushRing(); s->setPaused(false);
        check(s->stats().framesPlayed == 0, "a jump starts at zero");
        nap(200);
        check(s->stats().framesPlayed == 0, "the rest of the old place is not counted");
        write(s, numbered(0, 4800, 2)); s->drain(); nap(170);
        check(s->stats().framesPlayed == 4800, "the new place is");
        UsbIsoStream::destroy(s);
    }
    {   // packets the DAC did not take must not keep a song from ending
        auto* s = open(48000, 2, 16, 1.0f);
        write(s, numbered(0, 9600, 2)); nap(200);
        { std::lock_guard<std::mutex> hold(dac.lock); dac.lost = 40; }
        s->drain(); nap(200);
        check(s->stats().framesPlayed < 9600 && s->stats().framesQueued == 0, "lost packets: the buffer still runs empty");
        UsbIsoStream::destroy(s);
    }
    {   // unplugged
        auto* s = open(48000, 2, 16, 1.0f);
        write(s, numbered(0, 24000, 2)); nap(100);
        { std::lock_guard<std::mutex> hold(dac.lock); dac.gone = true; }
        nap(50);
        const auto more = numbered(0, 480, 2);
        check(s->write(more.data(), more.size(), 0) == -1, "unplugged: the writer is told");
        const auto begin = Clock::now();
        UsbIsoStream::destroy(s);
        check(Clock::now() - begin < std::chrono::milliseconds(400), "and closing does not hang");
    }
    {   // the way out: silence first
        auto* s = open(48000, 3, 24, 1.0f);
        std::vector<uint8_t> loud;
        for (int f = 0; f < 20000 * 2; ++f) for (int b = 0; b < 3; ++b) loud.push_back(uint8_t(0x600000 >> (8 * b)));
        write(s, loud); nap(250);
        s->fadeOutAndSettle(140, 1500); s->stop();
        const auto heard = dac.out(); const size_t frames = heard.size() / 6;
        int most = 0; bool silent = true;
        for (size_t f = 12000; f + 1 < frames; ++f) most = std::max(most, std::abs(sample(heard, f, 0, 3) - sample(heard, f + 1, 0, 3)));
        for (size_t f = frames - 4800; f < frames; ++f) silent &= sample(heard, f, 0, 3) == 0;
        check(silent, "closing ends in silence", frames);
        check(most < 0x600000 / 100, "and fades out", most);
        UsbIsoStream::destroy(s);
    }
    printf(failures ? "%d FAILED\n" : "all right\n", failures);
    return failures ? 1 : 0;
}
