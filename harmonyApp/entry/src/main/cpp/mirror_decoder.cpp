#include "mirror_decoder.h"

#include <cstring>
#include <multimedia/player_framework/native_avbuffer.h>
#include <multimedia/player_framework/native_avformat.h>
#include <native_window/external_window.h>

namespace airc {

MirrorDecoder::~MirrorDecoder()
{
    Stop();
}

OH_AVErrCode MirrorDecoder::Start(OHNativeWindow *window, int32_t width, int32_t height)
{
    if (window == nullptr || width <= 0 || height <= 0 || width > 4096 || height > 4096 ||
        static_cast<int64_t>(width) * height > 4096LL * 2160) {
        return AV_ERR_INVALID_VAL;
    }

    Stop();
    codec_ = OH_VideoDecoder_CreateByMime("video/avc");
    if (codec_ == nullptr) {
        return AV_ERR_UNKNOWN;
    }

    OH_AVFormat *format = OH_AVFormat_CreateVideoFormat("video/avc", width, height);
    if (format == nullptr) {
        Stop();
        return AV_ERR_NO_MEMORY;
    }
    const OH_AVCodecCallback callbacks {OnError, OnStreamChanged, OnInput, OnOutput};
    auto result = OH_VideoDecoder_RegisterCallback(codec_, callbacks, this);
    if (result == AV_ERR_OK) {
        result = OH_VideoDecoder_Configure(codec_, format);
    }
    OH_AVFormat_Destroy(format);
    if (result == AV_ERR_OK) {
        result = OH_VideoDecoder_SetSurface(codec_, window);
    }
    if (result == AV_ERR_OK) {
        result = OH_VideoDecoder_Prepare(codec_);
    }
    if (result == AV_ERR_OK) {
        result = OH_VideoDecoder_Start(codec_);
    }
    if (result != AV_ERR_OK) {
        Stop();
        return result;
    }
    running_ = true;
    return AV_ERR_OK;
}

void MirrorDecoder::Stop()
{
    if (codec_ == nullptr) {
        return;
    }
    if (running_) {
        OH_VideoDecoder_Stop(codec_);
    }
    OH_VideoDecoder_Destroy(codec_);
    running_ = false;
    codec_ = nullptr;
    std::lock_guard<std::mutex> lock(inputMutex_);
    inputs_.clear();
    error_.store(AV_ERR_OK);
    renderedFrames_.store(0);
}

int32_t MirrorDecoder::Push(const uint8_t *bytes, size_t size, int64_t presentationTimeUs,
                            bool config, bool keyFrame)
{
    if (!running_) {
        return AV_ERR_INVALID_STATE;
    }
    if (const auto error = error_.load(); error != AV_ERR_OK) {
        return error;
    }
    if (bytes == nullptr || size == 0 || presentationTimeUs < 0) {
        return AV_ERR_INVALID_VAL;
    }
    InputBuffer input;
    {
        std::lock_guard<std::mutex> lock(inputMutex_);
        if (inputs_.empty()) {
            return AV_ERR_TRY_AGAIN_LATER;
        }
        input = inputs_.front();
        inputs_.pop_front();
    }
    OH_AVBuffer *buffer = input.buffer;
    const int32_t capacity = OH_AVBuffer_GetCapacity(buffer);
    uint8_t *destination = OH_AVBuffer_GetAddr(buffer);
    if (destination == nullptr || capacity <= 0 || size > static_cast<size_t>(capacity)) {
        return AV_ERR_INVALID_VAL;
    }
    OH_AVCodecBufferAttr attr {};
    attr.pts = config ? 0 : presentationTimeUs;
    attr.size = static_cast<int32_t>(size);
    attr.flags = config ? AVCODEC_BUFFER_FLAGS_CODEC_DATA :
        (keyFrame ? AVCODEC_BUFFER_FLAGS_SYNC_FRAME : AVCODEC_BUFFER_FLAGS_NONE);
    std::memcpy(destination, bytes, size);
    const auto result = OH_AVBuffer_SetBufferAttr(buffer, &attr);
    return result == AV_ERR_OK ? OH_VideoDecoder_PushInputBuffer(codec_, input.index) : result;
}

void MirrorDecoder::OnError(OH_AVCodec *, int32_t error, void *context)
{
    static_cast<MirrorDecoder *>(context)->error_.store(error);
}

void MirrorDecoder::OnStreamChanged(OH_AVCodec *, OH_AVFormat *, void *) {}

void MirrorDecoder::OnInput(OH_AVCodec *, uint32_t index, OH_AVBuffer *buffer, void *context)
{
    auto &decoder = *static_cast<MirrorDecoder *>(context);
    if (buffer == nullptr) {
        decoder.error_.store(AV_ERR_INVALID_VAL);
        return;
    }
    std::lock_guard<std::mutex> lock(decoder.inputMutex_);
    decoder.inputs_.push_back({index, buffer});
}

void MirrorDecoder::OnOutput(OH_AVCodec *codec, uint32_t index, OH_AVBuffer *, void *context)
{
    auto &decoder = *static_cast<MirrorDecoder *>(context);
    const auto result = OH_VideoDecoder_RenderOutputBuffer(codec, index);
    if (result == AV_ERR_OK) {
        decoder.renderedFrames_.fetch_add(1);
    } else {
        decoder.error_.store(result);
    }
}

MirrorSurface::~MirrorSurface()
{
    Reset();
}

bool MirrorSurface::Attach(uint64_t surfaceId)
{
    if (surfaceId == 0) {
        return false;
    }
    if (surfaceId_ == surfaceId && window_ != nullptr) {
        return true;
    }
    OHNativeWindow *window = nullptr;
    if (OH_NativeWindow_CreateNativeWindowFromSurfaceId(surfaceId, &window) != 0 || window == nullptr) {
        return false;
    }
    Reset();
    window_ = window;
    surfaceId_ = surfaceId;
    return true;
}

void MirrorSurface::Detach(uint64_t surfaceId)
{
    if (surfaceId_ == surfaceId) {
        Reset();
    }
}

void MirrorSurface::Reset()
{
    decoder_.Stop();
    if (window_ != nullptr) {
        OH_NativeWindow_DestroyNativeWindow(window_);
        window_ = nullptr;
    }
    surfaceId_ = 0;
}

OH_AVErrCode MirrorSurface::Start(int32_t width, int32_t height)
{
    return decoder_.Start(window_, width, height);
}

} // namespace airc
