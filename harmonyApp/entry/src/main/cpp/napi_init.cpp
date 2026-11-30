#include <array>
#include <cerrno>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <charconv>
#include <string>
#include <napi/native_api.h>
#include "mirror_decoder.h"

void registerWirelessAdb(napi_env env, napi_value exports);
extern "C" napi_value AircComposeController(napi_env env);
extern "C" void AircReceive(const char* id, const char* kind, const char* data);
extern "C" bool AircBack();
extern "C" int32_t AircScrcpyHeader(const int8_t*, int32_t, int64_t*);
extern "C" void AircSetDispatch(bool (*dispatch)(const char*, const char*, const char*));
extern "C" void androidx_compose_ui_arkui_init(void* env, void* exports);

namespace {
napi_env uiEnv = nullptr;
napi_ref transport = nullptr;
airc::MirrorSurface mirrorSurface;

bool Dispatch(const char* id, const char* kind, const char* data) {
    if (!transport) return false;
    napi_handle_scope scope;
    if (napi_open_handle_scope(uiEnv, &scope) != napi_ok) return false;
    napi_value receiver, callback, result;
    std::array<napi_value, 3> args;
    const bool dispatched = napi_get_global(uiEnv, &receiver) == napi_ok &&
        napi_get_reference_value(uiEnv, transport, &callback) == napi_ok &&
        napi_create_string_utf8(uiEnv, id, NAPI_AUTO_LENGTH, &args[0]) == napi_ok &&
        napi_create_string_utf8(uiEnv, kind, NAPI_AUTO_LENGTH, &args[1]) == napi_ok &&
        napi_create_string_utf8(uiEnv, data, NAPI_AUTO_LENGTH, &args[2]) == napi_ok &&
        napi_call_function(uiEnv, receiver, callback, args.size(), args.data(), &result) == napi_ok;
    napi_close_handle_scope(uiEnv, scope);
    return dispatched;
}

void ClearTransport() {
    mirrorSurface.Reset();
    AircSetDispatch(nullptr);
    if (transport) napi_delete_reference(uiEnv, transport);
    transport = nullptr;
    uiEnv = nullptr;
}

napi_value Create(napi_env env, napi_callback_info info) {
    napi_value callback;
    size_t count = 1;
    napi_valuetype type;
    if (napi_get_cb_info(env, info, &count, &callback, nullptr, nullptr) != napi_ok ||
        count != 1 || napi_typeof(env, callback, &type) != napi_ok || type != napi_function) {
        napi_throw_type_error(env, nullptr, "AIRC requires a network callback");
        return nullptr;
    }
    ClearTransport();
    if (napi_create_reference(env, callback, 1, &transport) != napi_ok) return nullptr;
    uiEnv = env;
    AircSetDispatch(Dispatch);
    return AircComposeController(env);
}

bool ReadString(napi_env env, napi_value value, std::string& text) {
    size_t length;
    if (napi_get_value_string_utf8(env, value, nullptr, 0, &length) != napi_ok) return false;
    text.resize(length + 1);
    if (napi_get_value_string_utf8(env, value, text.data(), text.size(), &length) != napi_ok) return false;
    text.resize(length);
    return true;
}

bool ReadSurfaceId(napi_env env, napi_callback_info info, uint64_t &surfaceId) {
    napi_value arg;
    size_t count = 1;
    std::string text;
    if (napi_get_cb_info(env, info, &count, &arg, nullptr, nullptr) != napi_ok ||
        count != 1 || !ReadString(env, arg, text)) {
        return false;
    }
    const char *end = text.data() + text.size();
    const auto parsed = std::from_chars(text.data(), end, surfaceId);
    return parsed.ec == std::errc() && parsed.ptr == end && surfaceId != 0;
}

napi_value AttachMirrorSurface(napi_env env, napi_callback_info info) {
    uint64_t surfaceId = 0;
    const bool attached = env == uiEnv && ReadSurfaceId(env, info, surfaceId) && mirrorSurface.Attach(surfaceId);
    napi_value result;
    napi_get_boolean(env, attached, &result);
    return result;
}

napi_value DetachMirrorSurface(napi_env env, napi_callback_info info) {
    uint64_t surfaceId = 0;
    if (env == uiEnv && ReadSurfaceId(env, info, surfaceId)) {
        mirrorSurface.Detach(surfaceId);
    }
    return nullptr;
}

napi_value MirrorDecodeStart(napi_env env, napi_callback_info info) {
    std::array<napi_value, 2> args;
    size_t count = args.size();
    int32_t width, height;
    int32_t status = AV_ERR_INVALID_VAL;
    if (env == uiEnv && napi_get_cb_info(env, info, &count, args.data(), nullptr, nullptr) == napi_ok &&
        count == args.size() && napi_get_value_int32(env, args[0], &width) == napi_ok &&
        napi_get_value_int32(env, args[1], &height) == napi_ok) {
        status = mirrorSurface.Start(width, height);
    }
    napi_value result;
    napi_create_int32(env, status, &result);
    return result;
}

napi_value MirrorDecodePush(napi_env env, napi_callback_info info) {
    std::array<napi_value, 4> args;
    size_t count = args.size();
    size_t length;
    void *data;
    int64_t pts;
    bool config, keyFrame;
    int32_t status = AV_ERR_INVALID_VAL;
    if (env == uiEnv && napi_get_cb_info(env, info, &count, args.data(), nullptr, nullptr) == napi_ok &&
        count == args.size() && napi_get_arraybuffer_info(env, args[0], &data, &length) == napi_ok &&
        napi_get_value_int64(env, args[1], &pts) == napi_ok &&
        napi_get_value_bool(env, args[2], &config) == napi_ok &&
        napi_get_value_bool(env, args[3], &keyFrame) == napi_ok && length <= 16 * 1024 * 1024) {
        status = mirrorSurface.Push(static_cast<const uint8_t *>(data), length, pts, config, keyFrame);
    }
    napi_value result;
    napi_create_int32(env, status, &result);
    return result;
}

napi_value MirrorRenderedFrames(napi_env env, napi_callback_info) {
    napi_value result;
    napi_create_uint32(env, env == uiEnv ? mirrorSurface.RenderedFrames() : 0, &result);
    return result;
}

napi_value MirrorReadHeader(napi_env env, napi_callback_info info) {
    napi_value arg;
    size_t count = 1;
    void *data;
    size_t length;
    std::array<int64_t, 4> fields {};
    int32_t kind = 0;
    if (env == uiEnv && napi_get_cb_info(env, info, &count, &arg, nullptr, nullptr) == napi_ok && count == 1 &&
        napi_get_arraybuffer_info(env, arg, &data, &length) == napi_ok && (length == 4 || length == 12)) {
        kind = AircScrcpyHeader(static_cast<const int8_t *>(data), static_cast<int32_t>(length), fields.data());
    }
    napi_value result, value;
    napi_create_array_with_length(env, fields.size() + 1, &result);
    napi_create_int32(env, kind, &value);
    napi_set_element(env, result, 0, value);
    for (uint32_t i = 0; i < fields.size(); ++i) {
        napi_create_int64(env, fields[i], &value);
        napi_set_element(env, result, i + 1, value);
    }
    return result;
}

napi_value Receive(napi_env env, napi_callback_info info) {
    std::array<napi_value, 3> args;
    size_t count = args.size();
    std::string id, kind, data;
    if (napi_get_cb_info(env, info, &count, args.data(), nullptr, nullptr) == napi_ok &&
        count == args.size() && ReadString(env, args[0], id) &&
        ReadString(env, args[1], kind) && ReadString(env, args[2], data)) {
        AircReceive(id.c_str(), kind.c_str(), data.c_str());
    }
    return nullptr;
}

napi_value Back(napi_env env, napi_callback_info) {
    napi_value result;
    napi_get_boolean(env, AircBack(), &result);
    return result;
}

napi_value Release(napi_env, napi_callback_info) {
    ClearTransport();
    return nullptr;
}

napi_value CreateExportFile(napi_env env, napi_callback_info info) {
    std::array<napi_value, 2> args;
    size_t argc = args.size(), size = 0;
    int32_t directory;
    char name[256];
    int32_t result = -2;
    if (napi_get_cb_info(env, info, &argc, args.data(), nullptr, nullptr) == napi_ok &&
        argc == args.size() && napi_get_value_int32(env, args[0], &directory) == napi_ok &&
        napi_get_value_string_utf8(env, args[1], nullptr, 0, &size) == napi_ok && size > 0 && size < sizeof(name) &&
        napi_get_value_string_utf8(env, args[1], name, sizeof(name), nullptr) == napi_ok) {
        const std::string component(name, size);
        if (component != "." && component != ".." && component.find('/') == std::string::npos &&
            component.find('\0') == std::string::npos) {
            const int fd = openat(directory, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0660);
            result = fd >= 0 ? fd : (errno == EEXIST ? -1 : -2);
        }
    }
    napi_value value;
    return napi_create_int32(env, result, &value) == napi_ok ? value : nullptr;
}

napi_value DiscardExportFile(napi_env env, napi_callback_info info) {
    std::array<napi_value, 3> args;
    size_t argc = args.size(), size = 0;
    int32_t directory, fd;
    char name[256];
    struct stat opened{}, current{};
    if (napi_get_cb_info(env, info, &argc, args.data(), nullptr, nullptr) == napi_ok &&
        argc == args.size() && napi_get_value_int32(env, args[0], &directory) == napi_ok &&
        napi_get_value_string_utf8(env, args[1], name, sizeof(name), &size) == napi_ok &&
        size > 0 && size < sizeof(name) && std::string(name, size).find('/') == std::string::npos &&
        napi_get_value_int32(env, args[2], &fd) == napi_ok && fstat(fd, &opened) == 0 &&
        fstatat(directory, name, &current, AT_SYMLINK_NOFOLLOW) == 0 &&
        S_ISREG(current.st_mode) && opened.st_dev == current.st_dev && opened.st_ino == current.st_ino) {
        unlinkat(directory, name, 0);
    }
    return nullptr;
}

napi_value Init(napi_env env, napi_value exports) {
    androidx_compose_ui_arkui_init(env, exports);
    registerWirelessAdb(env, exports);
    napi_property_descriptor methods[] = {
        {"createController", nullptr, Create, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"discardExportFile", nullptr, DiscardExportFile, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"createExportFile", nullptr, CreateExportFile, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"receive", nullptr, Receive, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"back", nullptr, Back, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"releaseTransport", nullptr, Release, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"attachMirrorSurface", nullptr, AttachMirrorSurface, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"detachMirrorSurface", nullptr, DetachMirrorSurface, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"mirrorDecodeStart", nullptr, MirrorDecodeStart, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"mirrorDecodePush", nullptr, MirrorDecodePush, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"mirrorRenderedFrames", nullptr, MirrorRenderedFrames, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"mirrorReadHeader", nullptr, MirrorReadHeader, nullptr, nullptr, nullptr, napi_default, nullptr},
    };
    napi_define_properties(env, exports, sizeof(methods) / sizeof(methods[0]), methods);
    return exports;
}

napi_module module = {1, 0, nullptr, Init, "entry", nullptr, {0}};
}

extern "C" __attribute__((constructor)) void RegisterEntryModule() {
    napi_module_register(&module);
}
