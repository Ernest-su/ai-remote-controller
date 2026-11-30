#pragma once

#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include <openssl/ssl.h>

namespace wireless_adb {
using Bytes = std::vector<uint8_t>;

class Connection {
public:
    Connection(const std::string& host, uint16_t port);
    ~Connection();
    void upgrade(const Bytes& privateKey);
    Bytes read(size_t size);
    void setReadTimeout(uint32_t timeoutMs);
    void write(const Bytes& bytes);
    void cancel();
    uint32_t startAdb(const Bytes& privateKey);
    SSL* tls() const { return ssl_.get(); }
    std::mutex io;
private:
    int fd_ = -1;
    std::unique_ptr<SSL, decltype(&SSL_free)> ssl_{nullptr, SSL_free};
};

std::string pair(Connection& stream, const Bytes& privateKey,
                 const Bytes& publicKey, const std::string& password);
}
