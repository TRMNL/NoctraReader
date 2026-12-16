#include "imgproc.h"

// Only C library functions are used here (malloc, memset, ceil). Standard
// library templates such as std::min or std::clamp are avoided on purpose:
// with hardening enabled (Ubuntu's GCC, Android's libc++) they call assertion
// handlers that live in the C++ runtime, which this library does not link.
#include <cmath>
#include <cstdlib>
#include <cstring>

namespace noctra {
namespace {

template <typename T>
inline T min_of(T a, T b) { return b < a ? b : a; }

template <typename T>
inline T max_of(T a, T b) { return a < b ? b : a; }

inline int abs_of(int v) { return v < 0 ? -v : v; }

/// Rounds to the nearest byte value, saturating at 0 and 255.
inline uint8_t to_byte(double v) {
    v += 0.5;
    return static_cast<uint8_t>(v <= 0.0 ? 0.0 : (v >= 255.0 ? 255.0 : v));
}

struct Pixel {
    int r, g, b;
};

inline Pixel pixel_at(const uint8_t* rgba, int32_t stride, int32_t x, int32_t y) {
    const uint8_t* p = rgba + static_cast<size_t>(y) * stride + static_cast<size_t>(x) * 4;
    return {p[0], p[1], p[2]};
}

inline bool differs(const uint8_t* p, Pixel bg, int tolerance) {
    return abs_of(p[0] - bg.r) > tolerance || abs_of(p[1] - bg.g) > tolerance || abs_of(p[2] - bg.b) > tolerance;
}

class MarginScanner {
public:
    MarginScanner(const uint8_t* rgba, int32_t width, int32_t height, int32_t stride, int tolerance,
                  int noise_permille)
        : rgba_(rgba), width_(width), height_(height), stride_(stride), tolerance_(tolerance),
          noise_permille_(noise_permille), bg_(pixel_at(rgba, stride, 0, 0)) {}

    bool row_is_margin(int32_t y, int32_t x0, int32_t x1) const {
        const uint8_t* row = rgba_ + static_cast<size_t>(y) * stride_;
        int32_t limit = allowed_noise(x1 - x0);
        int32_t noisy = 0;
        for (int32_t x = x0; x < x1; ++x) {
            if (differs(row + static_cast<size_t>(x) * 4, bg_, tolerance_) && ++noisy > limit) return false;
        }
        return true;
    }

    bool column_is_margin(int32_t x, int32_t y0, int32_t y1) const {
        int32_t limit = allowed_noise(y1 - y0);
        int32_t noisy = 0;
        for (int32_t y = y0; y < y1; ++y) {
            const uint8_t* p = rgba_ + static_cast<size_t>(y) * stride_ + static_cast<size_t>(x) * 4;
            if (differs(p, bg_, tolerance_) && ++noisy > limit) return false;
        }
        return true;
    }

    int32_t width() const { return width_; }
    int32_t height() const { return height_; }

private:
    int32_t allowed_noise(int32_t span) const {
        return static_cast<int32_t>(static_cast<int64_t>(span) * noise_permille_ / 1000);
    }

    const uint8_t* rgba_;
    int32_t width_, height_, stride_;
    int tolerance_, noise_permille_;
    Pixel bg_;
};

// Area-average downscale along both axes. Each destination pixel integrates
// the exact fractional footprint of the source pixels it covers.
// Returns false if the row accumulator cannot be allocated.
bool box_resize(const uint8_t* src, int32_t src_stride, nimg_rect r, uint8_t* dst, int32_t dw, int32_t dh,
                int32_t dst_stride) {
    const double sx = static_cast<double>(r.width) / dw;
    const double sy = static_cast<double>(r.height) / dh;
    const size_t acc_len = static_cast<size_t>(dw) * 4;
    // malloc keeps this file free of the C++ runtime library (no libc++ to link on Android).
    double* acc = static_cast<double*>(std::malloc(acc_len * sizeof(double)));
    if (!acc) return false;

    for (int32_t dy = 0; dy < dh; ++dy) {
        std::memset(acc, 0, acc_len * sizeof(double));
        const double y0 = dy * sy, y1 = y0 + sy;
        for (int32_t y = static_cast<int32_t>(y0); y < static_cast<int32_t>(std::ceil(y1)) && y < r.height; ++y) {
            const double wy = min_of<double>(y + 1, y1) - max_of<double>(y, y0);
            if (wy <= 0) continue;
            const uint8_t* row = src + static_cast<size_t>(r.y + y) * src_stride + static_cast<size_t>(r.x) * 4;
            for (int32_t dx = 0; dx < dw; ++dx) {
                const double x0 = dx * sx, x1 = x0 + sx;
                double* a = &acc[static_cast<size_t>(dx) * 4];
                for (int32_t x = static_cast<int32_t>(x0); x < static_cast<int32_t>(std::ceil(x1)) && x < r.width; ++x) {
                    const double w = wy * (min_of<double>(x + 1, x1) - max_of<double>(x, x0));
                    if (w <= 0) continue;
                    const uint8_t* p = row + static_cast<size_t>(x) * 4;
                    a[0] += p[0] * w;
                    a[1] += p[1] * w;
                    a[2] += p[2] * w;
                    a[3] += p[3] * w;
                }
            }
        }
        const double inv = 1.0 / (sx * sy);
        uint8_t* out = dst + static_cast<size_t>(dy) * dst_stride;
        for (size_t i = 0; i < acc_len; ++i) {
            out[i] = to_byte(acc[i] * inv);
        }
    }
    std::free(acc);
    return true;
}

void bilinear_resize(const uint8_t* src, int32_t src_stride, nimg_rect r, uint8_t* dst, int32_t dw, int32_t dh,
                     int32_t dst_stride) {
    const double sx = dw > 1 ? static_cast<double>(r.width - 1) / (dw - 1) : 0.0;
    const double sy = dh > 1 ? static_cast<double>(r.height - 1) / (dh - 1) : 0.0;
    for (int32_t dy = 0; dy < dh; ++dy) {
        const double fy = dy * sy;
        const int32_t y0 = static_cast<int32_t>(fy);
        const int32_t y1 = min_of(y0 + 1, r.height - 1);
        const double ty = fy - y0;
        const uint8_t* row0 = src + static_cast<size_t>(r.y + y0) * src_stride + static_cast<size_t>(r.x) * 4;
        const uint8_t* row1 = src + static_cast<size_t>(r.y + y1) * src_stride + static_cast<size_t>(r.x) * 4;
        uint8_t* out = dst + static_cast<size_t>(dy) * dst_stride;
        for (int32_t dx = 0; dx < dw; ++dx) {
            const double fx = dx * sx;
            const int32_t x0 = static_cast<int32_t>(fx);
            const int32_t x1 = min_of(x0 + 1, r.width - 1);
            const double tx = fx - x0;
            for (int c = 0; c < 4; ++c) {
                const double top = row0[x0 * 4 + c] * (1 - tx) + row0[x1 * 4 + c] * tx;
                const double bottom = row1[x0 * 4 + c] * (1 - tx) + row1[x1 * 4 + c] * tx;
                out[dx * 4 + c] = to_byte(top * (1 - ty) + bottom * ty);
            }
        }
    }
}

}  // namespace
}  // namespace noctra

extern "C" {

int32_t nimg_content_bounds(const uint8_t* rgba, int32_t width, int32_t height, int32_t stride,
                            int32_t tolerance, int32_t noise_permille, nimg_rect* out) {
    if (!rgba || !out || width <= 0 || height <= 0 || stride < width * 4 || tolerance < 0 ||
        noise_permille < 0 || noise_permille > 1000) {
        return NIMG_INVALID_ARGUMENT;
    }
    noctra::MarginScanner scan(rgba, width, height, stride, tolerance, noise_permille);

    int32_t top = 0;
    while (top < height && scan.row_is_margin(top, 0, width)) ++top;
    if (top == height) {
        *out = {0, 0, width, height};
        return NIMG_EMPTY;
    }
    int32_t bottom = height;
    while (bottom > top && scan.row_is_margin(bottom - 1, 0, width)) --bottom;
    int32_t left = 0;
    while (left < width && scan.column_is_margin(left, top, bottom)) ++left;
    int32_t right = width;
    while (right > left && scan.column_is_margin(right - 1, top, bottom)) --right;

    *out = {left, top, right - left, bottom - top};
    return NIMG_OK;
}

int32_t nimg_resize(const uint8_t* src, int32_t src_stride, nimg_rect r, uint8_t* dst, int32_t dst_width,
                    int32_t dst_height, int32_t dst_stride) {
    if (!src || !dst || r.x < 0 || r.y < 0 || r.width <= 0 || r.height <= 0 || dst_width <= 0 ||
        dst_height <= 0 || dst_stride < dst_width * 4 || src_stride < (r.x + r.width) * 4) {
        return NIMG_INVALID_ARGUMENT;
    }
    if (dst_width <= r.width && dst_height <= r.height) {
        if (!noctra::box_resize(src, src_stride, r, dst, dst_width, dst_height, dst_stride)) return NIMG_OUT_OF_MEMORY;
    } else {
        noctra::bilinear_resize(src, src_stride, r, dst, dst_width, dst_height, dst_stride);
    }
    return NIMG_OK;
}

void nimg_premultiply(uint8_t* rgba, size_t pixel_count) {
    if (!rgba) return;
    for (size_t i = 0; i < pixel_count; ++i) {
        uint8_t* p = rgba + i * 4;
        const uint32_t a = p[3];
        if (a == 255) continue;
        p[0] = static_cast<uint8_t>((p[0] * a + 127) / 255);
        p[1] = static_cast<uint8_t>((p[1] * a + 127) / 255);
        p[2] = static_cast<uint8_t>((p[2] * a + 127) / 255);
    }
}

}  // extern "C"
