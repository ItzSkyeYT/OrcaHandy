#pragma once

// Frames: a 4-byte big-endian length followed by that many bytes of UTF-8
// JSON. Frames larger than kMaxFrame are a protocol error.

#include <cstddef>
#include <cstdint>
#include <string>

namespace ph {

constexpr size_t kMaxFrame = 1u << 20;

// Media frames (plugin-host to app only): the length word has bit 31 set,
// then 1 byte kind, 1 byte flags, 8 bytes big-endian presentation time in
// microseconds, then the sample (H.264 Annex-B for video).
constexpr uint32_t kMediaFlag = 0x80000000u;
constexpr size_t kMaxMedia = 8u << 20;
constexpr unsigned char kMediaVideo = 1;
// The printer's file service through Bambu's tunnel (20 Dec): each answer as it came (its JSON, "\n\n", any file bytes).
constexpr unsigned char kMediaFiles = 2;
constexpr unsigned char kMediaKeyFrame = 1;

// Returns false on a clean end of stream before a frame starts. Throws
// std::runtime_error on a truncated or oversized frame or a read error.
bool read_frame(int fd, std::string &payload);

// Writes one whole frame. Throws std::runtime_error on a write error.
void write_frame(int fd, const std::string &payload);

// Writes one media frame (see above). Throws std::runtime_error on a write error.
void write_media_frame(int fd, unsigned char kind, unsigned char flags, uint64_t pts_us, const unsigned char *data, size_t size);

} // namespace ph
