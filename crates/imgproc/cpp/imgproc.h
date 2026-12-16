// Noctra image processing: C ABI consumed by the Rust wrapper in src/lib.rs.
//
// All buffers are tightly or loosely packed 8-bit RGBA. `stride` is the
// distance in bytes between rows. Functions never throw, and the library has
// no dependency on the C++ runtime (only header-only templates and libc).
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct nimg_rect {
    int32_t x;
    int32_t y;
    int32_t width;
    int32_t height;
} nimg_rect;

enum nimg_status {
    NIMG_OK = 0,
    NIMG_INVALID_ARGUMENT = 1,
    NIMG_EMPTY = 2,  // the image is a single flat colour
    NIMG_OUT_OF_MEMORY = 3,
};

// Finds the content area inside uniform margins (white or black bars around
// a scanned page). A row/column counts as margin when at most
// `noise_permille`/1000 of its pixels differ from the corner colour by more
// than `tolerance` (0-255, per channel).
int32_t nimg_content_bounds(const uint8_t* rgba, int32_t width, int32_t height, int32_t stride,
                            int32_t tolerance, int32_t noise_permille, nimg_rect* out);

// Resizes `src` (a sub-rectangle given by `src_rect`) into `dst`.
// Downscaling uses an exact area-average (box) filter, which keeps screentone
// and line art free of moire; upscaling uses bilinear interpolation.
int32_t nimg_resize(const uint8_t* src, int32_t src_stride, nimg_rect src_rect,
                    uint8_t* dst, int32_t dst_width, int32_t dst_height, int32_t dst_stride);

// Converts straight alpha to premultiplied alpha in place (what Android's
// ARGB_8888 bitmaps expect).
void nimg_premultiply(uint8_t* rgba, size_t pixel_count);

#ifdef __cplusplus
}
#endif
