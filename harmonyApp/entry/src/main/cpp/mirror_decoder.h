#pragma once

#include <cstddef>
#include <atomic>
#include <deque>
#include <mutex>
#include <multimedia/player_framework/native_avcodec_videodecoder.h>

namespace airc {

class MirrorDecoder {
public:
    MirrorDecoder() = default;
    ~MirrorDecoder();
    MirrorDecoder(const MirrorDecoder &) = delete;
    MirrorDecoder &operator=(const MirrorDecoder &) = delete;

    OH_AVErrCode Start(OHNativeWindow *window, int32_t width, int32_t height);
    void Stop();
    int32_t Push(const uint8_t *bytes, size_t size, int64_t presentationTimeUs, bool config, bool keyFrame);
    uint32_t RenderedFrames() const { return renderedFrames_.load(); }

private:
    struct InputBuffer { uint32_t index; OH_AVBuffer *buffer; };
    static void OnError(OH_AVCodec *, int32_t error, void *context);
    static void OnStreamChanged(OH_AVCodec *, OH_AVFormat *, void *);
    static void OnInput(OH_AVCodec *, uint32_t index, OH_AVBuffer *buffer, void *context);
    static void OnOutput(OH_AVCodec *codec, uint32_t index, OH_AVBuffer *, void *context);

    OH_AVCodec *codec_ = nullptr;
    bool running_ = false;
    std::mutex inputMutex_;
    std::deque<InputBuffer> inputs_;
    std::atomic<int32_t> error_ {AV_ERR_OK};
    std::atomic<uint32_t> renderedFrames_ {0};
};

class MirrorSurface {
public:
    MirrorSurface() = default;
    ~MirrorSurface();
    MirrorSurface(const MirrorSurface &) = delete;
    MirrorSurface &operator=(const MirrorSurface &) = delete;

    bool Attach(uint64_t surfaceId);
    void Detach(uint64_t surfaceId);
    void Reset();
    OH_AVErrCode Start(int32_t width, int32_t height);
    int32_t Push(const uint8_t *bytes, size_t size, int64_t pts, bool config, bool keyFrame)
    {
        return decoder_.Push(bytes, size, pts, config, keyFrame);
    }
    uint32_t RenderedFrames() const { return decoder_.RenderedFrames(); }

private:
    uint64_t surfaceId_ = 0;
    OHNativeWindow *window_ = nullptr;
    MirrorDecoder decoder_;
};

} // namespace airc
