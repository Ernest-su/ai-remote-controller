#include "wireless_adb.h"

#include <algorithm>
#include <array>
#include <cerrno>
#include <cstring>
#include <stdexcept>
#include <arpa/inet.h>
#include <fcntl.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>
#include <openssl/aead.h>
#include <openssl/curve25519.h>
#include <openssl/hkdf.h>
#include <openssl/sha.h>
#include <openssl/x509v3.h>

namespace wireless_adb {
namespace {
constexpr uint32_t CNXN = 0x4e584e43;
constexpr uint32_t STLS = 0x534c5453;
constexpr uint32_t MAX_DATA = 256 * 1024;
constexpr size_t PEER_SIZE = 8192;

void require(bool condition, const char* reason) {
    if (!condition) throw std::runtime_error(reason);
}

void append32(Bytes& bytes, uint32_t value) {
    for (unsigned shift = 0; shift < 32; shift += 8) bytes.push_back(value >> shift);
}

uint32_t little32(const Bytes& bytes, size_t offset) {
    uint32_t result = 0;
    for (unsigned i = 0; i < 4; ++i) result |= uint32_t(bytes[offset + i]) << (8 * i);
    return result;
}

Bytes frame(uint32_t command, uint32_t arg0, uint32_t arg1, const Bytes& data = {}) {
    Bytes bytes;
    append32(bytes, command); append32(bytes, arg0); append32(bytes, arg1);
    append32(bytes, data.size());
    uint32_t sum = 0;
    for (auto value : data) sum += value;
    append32(bytes, sum); append32(bytes, ~command);
    bytes.insert(bytes.end(), data.begin(), data.end());
    return bytes;
}

template<class T, void (*Free)(T*)>
using Owned = std::unique_ptr<T, decltype(Free)>;

void credentials(SSL_CTX* tls, const Bytes& der) {
    const uint8_t* input = der.data();
    Owned<EVP_PKEY, EVP_PKEY_free> key(d2i_AutoPrivateKey(nullptr, &input, der.size()), EVP_PKEY_free);
    Owned<X509, X509_free> cert(X509_new(), X509_free);
    require(key && cert, "无法读取 ADB 身份");
    auto* name = X509_get_subject_name(cert.get());
    require(X509_set_version(cert.get(), 2) && ASN1_INTEGER_set(X509_get_serialNumber(cert.get()), 1)
        && X509_gmtime_adj(X509_getm_notBefore(cert.get()), -300)
        && X509_gmtime_adj(X509_getm_notAfter(cert.get()), 315360000L)
        && X509_NAME_add_entry_by_txt(name, "CN", MBSTRING_ASC,
                                    reinterpret_cast<const unsigned char*>("Adb"), -1, -1, 0)
        && X509_set_issuer_name(cert.get(), name) && X509_set_pubkey(cert.get(), key.get()),
        "无法创建 ADB TLS 证书");
    BASIC_CONSTRAINTS constraints{0xff, nullptr};
    Owned<ASN1_BIT_STRING, ASN1_BIT_STRING_free> usage(ASN1_BIT_STRING_new(), ASN1_BIT_STRING_free);
    Owned<ASN1_OCTET_STRING, ASN1_OCTET_STRING_free> identifier(ASN1_OCTET_STRING_new(), ASN1_OCTET_STRING_free);
    const auto* publicBits = X509_get0_pubkey_bitstr(cert.get());
    std::array<uint8_t, SHA_DIGEST_LENGTH> hash{};
    require(usage && identifier && publicBits &&
        ASN1_BIT_STRING_set_bit(usage.get(), 0, 1) && ASN1_BIT_STRING_set_bit(usage.get(), 5, 1)
        && ASN1_BIT_STRING_set_bit(usage.get(), 6, 1)
        && SHA1(ASN1_STRING_get0_data(publicBits), ASN1_STRING_length(publicBits), hash.data())
        && ASN1_OCTET_STRING_set(identifier.get(), hash.data(), hash.size())
        && X509_add1_ext_i2d(cert.get(), NID_basic_constraints, &constraints, 1, 0)
        && X509_add1_ext_i2d(cert.get(), NID_key_usage, usage.get(), 1, 0)
        && X509_add1_ext_i2d(cert.get(), NID_subject_key_identifier, identifier.get(), 0, 0),
        "无法配置 ADB TLS 证书");
    require(X509_sign(cert.get(), key.get(), EVP_sha256()) > 0
        && SSL_CTX_use_certificate(tls, cert.get()) && SSL_CTX_use_PrivateKey(tls, key.get()),
        "无法设置 ADB TLS 身份");
}

void pairWrite(Connection& stream, uint8_t kind, const Bytes& body) {
    const auto size = uint32_t(body.size());
    Bytes header{1, kind, uint8_t(size >> 24), uint8_t(size >> 16), uint8_t(size >> 8), uint8_t(size)};
    header.insert(header.end(), body.begin(), body.end());
    stream.write(header);
}

Bytes pairRead(Connection& stream, uint8_t kind) {
    const auto header = stream.read(6);
    const uint32_t size = (uint32_t(header[2]) << 24) | (uint32_t(header[3]) << 16)
                          | (uint32_t(header[4]) << 8) | header[5];
    require(header[0] == 1 && header[1] == kind && size > 0 && size <= 2 * PEER_SIZE, "无线配对响应无效");
    return stream.read(size);
}

Bytes seal(EVP_AEAD_CTX* ctx, const Bytes& bytes, bool encrypt) {
    // Each direction carries exactly one peer-info frame, using counter zero.
    const std::array<uint8_t, 12> nonce{};
    Bytes output(bytes.size() + 16);
    size_t written = 0;
    const auto cipher = encrypt ? EVP_AEAD_CTX_seal : EVP_AEAD_CTX_open;
    require(cipher(ctx, output.data(), &written, output.size(), nonce.data(), nonce.size(),
        bytes.data(), bytes.size(), nullptr, 0), "无线配对密码无效或已过期");
    output.resize(written);
    return output;
}
}

Connection::Connection(const std::string& host, uint16_t port) {
    sockaddr_in endpoint{};
    endpoint.sin_family = AF_INET;
    endpoint.sin_port = htons(port);
    require(port && inet_pton(AF_INET, host.c_str(), &endpoint.sin_addr) == 1, "无线 ADB 需要 IPv4 地址和有效端口");
    const int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    require(fd >= 0, "无法打开无线 ADB 套接字");
    const int connected = connect(fd, reinterpret_cast<sockaddr*>(&endpoint), sizeof(endpoint));
    pollfd event{fd, POLLOUT, 0};
    int error = 0;
    socklen_t errorSize = sizeof(error);
    const bool ready = connected == 0 || (errno == EINPROGRESS && poll(&event, 1, 8000) == 1
        && getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &errorSize) == 0 && error == 0);
    timeval timeout{15, 0};
    if (!ready || fcntl(fd, F_SETFL, 0) != 0
        || setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) != 0
        || setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout)) != 0) {
        close(fd);
        throw std::runtime_error("无线 ADB 连接失败或超时");
    }
    fd_ = fd;
}

Connection::~Connection() { if (fd_ >= 0) close(fd_); }
void Connection::cancel() { shutdown(fd_, SHUT_RDWR); }

void Connection::upgrade(const Bytes& key) {
    Owned<SSL_CTX, SSL_CTX_free> context(SSL_CTX_new(TLS_method()), SSL_CTX_free);
    require(context && SSL_CTX_set_min_proto_version(context.get(), TLS1_3_VERSION), "无法创建 TLS 1.3 连接");
    credentials(context.get(), key);
    ssl_.reset(SSL_new(context.get()));
    require(ssl_ && SSL_set_fd(ssl_.get(), fd_) && SSL_connect(ssl_.get()) == 1, "无线 ADB TLS 握手失败");
}

Bytes Connection::read(size_t size) {
    Bytes output(size);
    for (size_t offset = 0; offset < size;) {
        const auto result = ssl_ ? SSL_read(ssl_.get(), output.data() + offset, size - offset)
                                 : recv(fd_, output.data() + offset, size - offset, 0);
        require(result > 0, "无线 ADB 已断开或读取超时");
        offset += result;
    }
    return output;
}

void Connection::setReadTimeout(uint32_t timeoutMs) {
    const timeval timeout{static_cast<time_t>(timeoutMs / 1000),
                          static_cast<suseconds_t>((timeoutMs % 1000) * 1000)};
    require(setsockopt(fd_, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout)) == 0,
            "无法设置无线 ADB 读取超时");
}

void Connection::write(const Bytes& bytes) {
    for (size_t offset = 0; offset < bytes.size();) {
        const auto size = bytes.size() - offset;
        const auto result = ssl_ ? SSL_write(ssl_.get(), bytes.data() + offset, size)
                                 : send(fd_, bytes.data() + offset, size, MSG_NOSIGNAL);
        require(result > 0, "无线 ADB 发送失败");
        offset += result;
    }
}

uint32_t Connection::startAdb(const Bytes& key) {
    write(frame(CNXN, 0x01000001, MAX_DATA, {'h','o','s','t',':',':',0}));
    const auto upgradeHeader = read(24);
    require(little32(upgradeHeader, 0) == STLS && little32(upgradeHeader, 4) == 0x01000000
        && little32(upgradeHeader, 12) == 0 && little32(upgradeHeader, 20) == ~STLS,
        "目标端口未提供无线 ADB TLS");
    write(frame(STLS, 0x01000000, 0));
    upgrade(key);
    const auto header = read(24);
    const auto size = little32(header, 12);
    const auto maxData = little32(header, 8);
    require(little32(header, 0) == CNXN && little32(header, 20) == ~CNXN && size <= MAX_DATA
        && maxData >= 4096, "目标未接受无线 ADB 身份");
    read(size);
    return std::min(maxData, MAX_DATA);
}

std::string pair(Connection& stream, const Bytes& privateKey,
                 const Bytes& publicKey, const std::string& password) {
    stream.upgrade(privateKey);
    std::array<uint8_t, 64> material{};
    constexpr char label[] = "adb-label";
    require(SSL_export_keying_material(stream.tls(), material.data(), material.size(),
        label, sizeof(label), nullptr, 0, 0), "无法绑定无线配对 TLS 会话");
    Bytes secret(password.begin(), password.end());
    secret.insert(secret.end(), material.begin(), material.end());
    constexpr uint8_t client[] = "adb pair client";
    constexpr uint8_t server[] = "adb pair server";
    Owned<SPAKE2_CTX, SPAKE2_CTX_free> spake(
        SPAKE2_CTX_new(spake2_role_alice, client, sizeof(client), server, sizeof(server)), SPAKE2_CTX_free);
    Bytes message(SPAKE2_MAX_MSG_SIZE);
    size_t length = 0;
    const bool generated = spake && SPAKE2_generate_msg(spake.get(), message.data(), &length,
        message.size(), secret.data(), secret.size());
    OPENSSL_cleanse(secret.data(), secret.size());
    require(generated, "无法生成无线配对消息");
    message.resize(length);
    pairWrite(stream, 0, message);
    const auto peer = pairRead(stream, 0);
    std::array<uint8_t, SPAKE2_MAX_KEY_SIZE> shared{};
    require(SPAKE2_process_msg(spake.get(), shared.data(), &length, shared.size(), peer.data(), peer.size()),
        "无线配对协商失败");
    std::array<uint8_t, 16> key{};
    constexpr uint8_t info[] = "adb pairing_auth aes-128-gcm key";
    const bool derived = HKDF(key.data(), key.size(), EVP_sha256(), shared.data(), length,
        nullptr, 0, info, sizeof(info) - 1);
    OPENSSL_cleanse(shared.data(), shared.size());
    require(derived, "无线配对密钥派生失败");
    Owned<EVP_AEAD_CTX, EVP_AEAD_CTX_free> cipher(
        EVP_AEAD_CTX_new(EVP_aead_aes_128_gcm(), key.data(), key.size(), 16), EVP_AEAD_CTX_free);
    OPENSSL_cleanse(key.data(), key.size());
    require(cipher && publicKey.size() < PEER_SIZE, "无线配对公钥无效");
    Bytes details(PEER_SIZE);
    std::copy(publicKey.begin(), publicKey.end(), details.begin() + 1);
    pairWrite(stream, 1, seal(cipher.get(), details, true));
    const auto reply = seal(cipher.get(), pairRead(stream, 1), false);
    require(reply.size() == PEER_SIZE && reply.front() == 1 && reply[1] != 0, "无线配对设备标识无效");
    return std::string(reply.begin() + 1, std::find(reply.begin() + 1, reply.end(), 0));
}
}
