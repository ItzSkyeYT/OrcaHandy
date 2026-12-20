#include "frames.hpp"

#include <cerrno>
#include <cstdint>
#include <cstring>
#include <stdexcept>
#include <unistd.h>

namespace ph {

namespace {

// Returns the number of bytes read; less than size only at end of stream.
size_t read_fully(int fd, char *buf, size_t size)
{
    size_t done = 0;
    while (done < size) {
        ssize_t n = ::read(fd, buf + done, size - done);
        if (n == 0)
            break;
        if (n < 0) {
            if (errno == EINTR)
                continue;
            throw std::runtime_error(std::string("read: ") + std::strerror(errno));
        }
        done += size_t(n);
    }
    return done;
}

void write_fully(int fd, const char *buf, size_t size)
{
    size_t done = 0;
    while (done < size) {
        ssize_t n = ::write(fd, buf + done, size - done);
        if (n < 0) {
            if (errno == EINTR)
                continue;
            throw std::runtime_error(std::string("write: ") + std::strerror(errno));
        }
        done += size_t(n);
    }
}

} // namespace

bool read_frame(int fd, std::string &payload)
{
    unsigned char header[4];
    size_t got = read_fully(fd, reinterpret_cast<char *>(header), sizeof header);
    if (got == 0)
        return false;
    if (got < sizeof header)
        throw std::runtime_error("truncated frame header");
    uint32_t size = (uint32_t(header[0]) << 24) | (uint32_t(header[1]) << 16)
                    | (uint32_t(header[2]) << 8) | uint32_t(header[3]);
    if (size > kMaxFrame)
        throw std::runtime_error("frame too large");
    payload.assign(size, '\0');
    if (read_fully(fd, payload.data(), size) < size)
        throw std::runtime_error("truncated frame");
    return true;
}

void write_frame(int fd, const std::string &payload)
{
    if (payload.size() > kMaxFrame)
        throw std::runtime_error("frame too large");
    uint32_t size = uint32_t(payload.size());
    std::string frame;
    frame.reserve(4 + payload.size());
    frame += char((size >> 24) & 0xFF);
    frame += char((size >> 16) & 0xFF);
    frame += char((size >> 8) & 0xFF);
    frame += char(size & 0xFF);
    frame += payload;
    write_fully(fd, frame.data(), frame.size());
}

void write_media_frame(int fd, unsigned char kind, unsigned char flags, uint64_t pts_us, const unsigned char *data, size_t size)
{
    if (size > kMaxMedia)
        throw std::runtime_error("media frame too large");
    uint32_t length = uint32_t(size + 10) | kMediaFlag;
    std::string frame;
    frame.reserve(4 + 10 + size);
    for (int shift = 24; shift >= 0; shift -= 8)
        frame += char((length >> shift) & 0xFF);
    frame += char(kind);
    frame += char(flags);
    for (int shift = 56; shift >= 0; shift -= 8)
        frame += char((pts_us >> shift) & 0xFF);
    frame.append(reinterpret_cast<const char *>(data), size);
    write_fully(fd, frame.data(), frame.size());
}

} // namespace ph
