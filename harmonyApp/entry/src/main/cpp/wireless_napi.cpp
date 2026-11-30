#include "wireless_adb.h"

#include <array>
#include <cstring>
#include <map>
#include <stdexcept>
#include <pthread.h>
#include <signal.h>
#include <napi/native_api.h>

namespace {
using namespace wireless_adb;
enum class Kind { Pair, Connect, Read, Write };
std::map<uint32_t, std::shared_ptr<Connection>> streams;
uint32_t nextId = 0;

// The worker owns TLS I/O; cancellation only shuts down the underlying socket.
struct Pairing {
    std::mutex mutex;
    std::shared_ptr<Connection> connection;
    bool cancelled = false;

    void attach(const std::shared_ptr<Connection>& socket) {
        std::lock_guard<std::mutex> lock(mutex);
        if (cancelled) throw std::runtime_error("已取消无线配对");
        connection = socket;
    }

    void cancel() {
        std::lock_guard<std::mutex> lock(mutex);
        cancelled = true;
        if (connection) connection->cancel();
    }
};

std::map<uint32_t, std::shared_ptr<Pairing>> pairings;

struct Work {
    Kind kind;
    napi_async_work task = nullptr;
    napi_deferred promise = nullptr;
    std::shared_ptr<Connection> connection;
    std::shared_ptr<Pairing> pairing;
    std::string host, password, guid, error;
    Bytes input, identity, output;
    uint32_t id = 0, size = 0;
    uint32_t port = 0;
    uint32_t readTimeoutMs = 15000;
};

// The TLS socket BIO uses write(2). Keep a broken peer socket from terminating the app.
class BlockSigPipe {
public:
    BlockSigPipe() {
        sigemptyset(&signals_);
        sigaddset(&signals_, SIGPIPE);
        sigset_t pending{};
        sigpending(&pending);
        wasPending_ = sigismember(&pending, SIGPIPE) == 1;
        active_ = pthread_sigmask(SIG_BLOCK, &signals_, &previous_) == 0;
    }
    ~BlockSigPipe() {
        if (!active_) return;
        if (!wasPending_ && sigismember(&previous_, SIGPIPE) != 1) {
            timespec now{};
            sigtimedwait(&signals_, nullptr, &now);
        }
        pthread_sigmask(SIG_SETMASK, &previous_, nullptr);
    }
private:
    sigset_t signals_{}, previous_{};
    bool wasPending_ = false, active_ = false;
};

bool stringArg(napi_env env, napi_value value, std::string& text, size_t limit) {
    size_t size = 0;
    if (napi_get_value_string_utf8(env, value, nullptr, 0, &size) != napi_ok || size > limit) return false;
    text.resize(size + 1);
    if (napi_get_value_string_utf8(env, value, text.data(), text.size(), &size) != napi_ok) return false;
    text.resize(size);
    return true;
}

bool bufferArg(napi_env env, napi_value value, Bytes& bytes, size_t limit) {
    void* data = nullptr;
    size_t size = 0;
    if (napi_get_arraybuffer_info(env, value, &data, &size) != napi_ok || !size || size > limit) return false;
    const auto* first = static_cast<uint8_t*>(data);
    bytes.assign(first, first + size);
    return true;
}

void execute(napi_env, void* value) {
    auto& work = *static_cast<Work*>(value);
    BlockSigPipe guard;
    try {
        switch (work.kind) {
            case Kind::Pair: {
                auto connection = std::make_shared<Connection>(work.host, work.port);
                work.pairing->attach(connection);
                work.guid = pair(*connection, work.identity, work.input, work.password);
                break;
            }
            case Kind::Connect:
                work.connection = std::make_shared<Connection>(work.host, work.port);
                work.size = work.connection->startAdb(work.identity);
                break;
            case Kind::Read: {
                std::lock_guard<std::mutex> lock(work.connection->io);
                work.connection->setReadTimeout(work.readTimeoutMs);
                work.output = work.connection->read(work.size);
                break;
            }
            case Kind::Write: {
                std::lock_guard<std::mutex> lock(work.connection->io);
                work.connection->write(work.input);
                break;
            }
        }
    } catch (const std::exception& error) {
        work.error = error.what();
    }
    OPENSSL_cleanse(work.identity.data(), work.identity.size());
    OPENSSL_cleanse(work.password.data(), work.password.size());
}

void complete(napi_env env, napi_status status, void* value) {
    std::unique_ptr<Work> work(static_cast<Work*>(value));
    if (work->kind == Kind::Pair) pairings.erase(work->id);
    napi_value result = nullptr;
    if (status != napi_ok || !work->error.empty()) {
        napi_value message;
        const auto* error = work->error.empty() ? "无线 ADB 操作已取消" : work->error.c_str();
        napi_create_string_utf8(env, error, NAPI_AUTO_LENGTH, &message);
        napi_create_error(env, nullptr, message, &result);
        napi_reject_deferred(env, work->promise, result);
    } else {
        switch (work->kind) {
            case Kind::Pair:
                napi_create_string_utf8(env, work->guid.c_str(), work->guid.size(), &result);
                break;
            case Kind::Connect: {
                uint32_t id = ++nextId;
                streams.emplace(id, std::move(work->connection));
                napi_value handle, maxData;
                napi_create_object(env, &result);
                napi_create_uint32(env, id, &handle);
                napi_create_uint32(env, work->size, &maxData);
                napi_set_named_property(env, result, "handle", handle);
                napi_set_named_property(env, result, "maxData", maxData);
                break;
            }
            case Kind::Read: {
                void* data = nullptr;
                napi_create_arraybuffer(env, work->output.size(), &data, &result);
                if (data && !work->output.empty()) std::memcpy(data, work->output.data(), work->output.size());
                break;
            }
            case Kind::Write:
                napi_get_undefined(env, &result);
                break;
        }
        napi_resolve_deferred(env, work->promise, result);
    }
    napi_delete_async_work(env, work->task);
}

template<Kind Operation>
napi_value start(napi_env env, napi_callback_info info) {
    auto work = std::make_unique<Work>();
    work->kind = Operation;
    std::array<napi_value, 5> args;
    size_t count = args.size();
    bool valid = napi_get_cb_info(env, info, &count, args.data(), nullptr, nullptr) == napi_ok;
    if constexpr (Operation == Kind::Pair || Operation == Kind::Connect) {
        valid = valid && count == (Operation == Kind::Pair ? 5 : 3)
            && stringArg(env, args[0], work->host, 15)
            && napi_get_value_uint32(env, args[1], &work->port) == napi_ok && work->port > 0 && work->port <= 65535
            && bufferArg(env, args[2], work->identity, 4096);
        if constexpr (Operation == Kind::Pair) {
            valid = valid && bufferArg(env, args[3], work->input, 2048)
                && stringArg(env, args[4], work->password, 64) && !work->password.empty();
        }
    } else {
        valid = valid && (count == 2 || (Operation == Kind::Read && count == 3))
            && napi_get_value_uint32(env, args[0], &work->id) == napi_ok;
        if (valid) {
            const auto found = streams.find(work->id);
            valid = found != streams.end();
            if (valid) work->connection = found->second;
        }
        if constexpr (Operation == Kind::Read) {
            valid = valid && napi_get_value_uint32(env, args[1], &work->size) == napi_ok && work->size <= 262144;
            if (count == 3) {
                valid = valid && napi_get_value_uint32(env, args[2], &work->readTimeoutMs) == napi_ok
                    && work->readTimeoutMs > 0 && work->readTimeoutMs <= 86400000;
            }
        } else valid = valid && bufferArg(env, args[1], work->input, 262168);
    }
    if (!valid) {
        napi_throw_type_error(env, nullptr, "无线 ADB 参数或连接无效");
        return nullptr;
    }
    if constexpr (Operation == Kind::Pair) {
        work->id = ++nextId;
        work->pairing = std::make_shared<Pairing>();
    }
    napi_value name, promise;
    napi_create_string_utf8(env, "AircWirelessAdb", NAPI_AUTO_LENGTH, &name);
    if (napi_create_promise(env, &work->promise, &promise) != napi_ok ||
        napi_create_async_work(env, nullptr, name, execute, complete, work.get(), &work->task) != napi_ok ||
        napi_queue_async_work(env, work->task) != napi_ok) {
        if (work->task) napi_delete_async_work(env, work->task);
        napi_throw_error(env, nullptr, "无法提交无线 ADB 操作");
        return nullptr;
    }
    if constexpr (Operation == Kind::Pair) {
        napi_value operation, handle;
        napi_create_object(env, &operation);
        napi_create_uint32(env, work->id, &handle);
        napi_set_named_property(env, operation, "handle", handle);
        napi_set_named_property(env, operation, "result", promise);
        pairings.emplace(work->id, work->pairing);
        work.release();
        return operation;
    }
    work.release();
    return promise;
}

napi_value cancelPairing(napi_env env, napi_callback_info info) {
    napi_value value;
    size_t count = 1;
    uint32_t id = 0;
    if (napi_get_cb_info(env, info, &count, &value, nullptr, nullptr) == napi_ok && count == 1
        && napi_get_value_uint32(env, value, &id) == napi_ok) {
        const auto found = pairings.find(id);
        if (found != pairings.end()) found->second->cancel();
    }
    return nullptr;
}

napi_value closeStream(napi_env env, napi_callback_info info) {
    napi_value value;
    size_t count = 1;
    uint32_t id = 0;
    if (napi_get_cb_info(env, info, &count, &value, nullptr, nullptr) == napi_ok && count == 1
        && napi_get_value_uint32(env, value, &id) == napi_ok) {
        const auto found = streams.find(id);
        if (found != streams.end()) {
            found->second->cancel();
            streams.erase(found);
        }
    }
    return nullptr;
}
}

void registerWirelessAdb(napi_env env, napi_value exports) {
    napi_property_descriptor methods[] = {
        {"pairWireless", nullptr, start<Kind::Pair>, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"cancelWirelessPairing", nullptr, cancelPairing, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"connectWireless", nullptr, start<Kind::Connect>, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"readWireless", nullptr, start<Kind::Read>, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"writeWireless", nullptr, start<Kind::Write>, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"closeWireless", nullptr, closeStream, nullptr, nullptr, nullptr, napi_default, nullptr},
    };
    napi_define_properties(env, exports, sizeof(methods) / sizeof(methods[0]), methods);
}
