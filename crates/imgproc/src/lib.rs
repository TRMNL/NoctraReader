//! Safe Rust API over the C++ image kernels in `cpp/`.

use std::fmt;

mod ffi {
    #[repr(C)]
    #[derive(Debug, Clone, Copy, Default)]
    pub struct NimgRect {
        pub x: i32,
        pub y: i32,
        pub width: i32,
        pub height: i32,
    }

    pub const OK: i32 = 0;
    pub const EMPTY: i32 = 2;

    unsafe extern "C" {
        pub fn nimg_content_bounds(
            rgba: *const u8,
            width: i32,
            height: i32,
            stride: i32,
            tolerance: i32,
            noise_permille: i32,
            out: *mut NimgRect,
        ) -> i32;
        pub fn nimg_resize(
            src: *const u8,
            src_stride: i32,
            src_rect: NimgRect,
            dst: *mut u8,
            dst_width: i32,
            dst_height: i32,
            dst_stride: i32,
        ) -> i32;
        pub fn nimg_premultiply(rgba: *mut u8, pixel_count: usize);
    }
}

/// A rectangle in pixel coordinates.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Rect {
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
}

/// Borrowed RGBA image.
#[derive(Clone, Copy)]
pub struct ImageView<'a> {
    pixels: &'a [u8],
    width: u32,
    height: u32,
}

/// Owned, tightly packed RGBA image.
#[derive(Clone, PartialEq, Eq)]
pub struct RgbaImage {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

impl fmt::Debug for RgbaImage {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "RgbaImage({}x{})", self.width, self.height)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Error {
    InvalidDimensions,
    Native(i32),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::InvalidDimensions => f.write_str("invalid image dimensions"),
            Error::Native(code) => write!(f, "image kernel failed with status {code}"),
        }
    }
}

impl std::error::Error for Error {}

/// Margin-trimming parameters.
#[derive(Debug, Clone, Copy)]
pub struct TrimOptions {
    /// Per-channel difference from the corner colour that still counts as margin.
    pub tolerance: u8,
    /// Fraction (per mille) of off-colour pixels tolerated in a margin line (scan noise).
    pub noise_permille: u16,
}

impl Default for TrimOptions {
    fn default() -> Self {
        Self { tolerance: 24, noise_permille: 4 }
    }
}

impl<'a> ImageView<'a> {
    pub fn new(pixels: &'a [u8], width: u32, height: u32) -> Result<Self, Error> {
        let needed = (width as usize).checked_mul(height as usize).and_then(|n| n.checked_mul(4));
        if width == 0
            || height == 0
            || width > i32::MAX as u32 / 4
            || height > i32::MAX as u32
            || needed != Some(pixels.len())
        {
            return Err(Error::InvalidDimensions);
        }
        Ok(Self { pixels, width, height })
    }

    pub fn width(&self) -> u32 {
        self.width
    }

    pub fn height(&self) -> u32 {
        self.height
    }

    fn stride(&self) -> i32 {
        (self.width * 4) as i32
    }

    /// Content area inside uniform margins, or `None` if the image is one flat colour.
    pub fn content_bounds(&self, opts: TrimOptions) -> Option<Rect> {
        let mut out = ffi::NimgRect::default();
        let status = unsafe {
            ffi::nimg_content_bounds(
                self.pixels.as_ptr(),
                self.width as i32,
                self.height as i32,
                self.stride(),
                i32::from(opts.tolerance),
                i32::from(opts.noise_permille.min(1000)),
                &mut out,
            )
        };
        match status {
            ffi::OK => {
                Some(Rect { x: out.x as u32, y: out.y as u32, width: out.width as u32, height: out.height as u32 })
            }
            ffi::EMPTY => None,
            _ => None,
        }
    }

    /// Resizes `region` (or the whole image) to `width`x`height`.
    pub fn resize(&self, region: Option<Rect>, width: u32, height: u32) -> Result<RgbaImage, Error> {
        let r = region.unwrap_or(Rect { x: 0, y: 0, width: self.width, height: self.height });
        if r.width == 0 || r.height == 0 || r.x + r.width > self.width || r.y + r.height > self.height {
            return Err(Error::InvalidDimensions);
        }
        if width == 0 || height == 0 || width > i32::MAX as u32 / 4 || height > i32::MAX as u32 {
            return Err(Error::InvalidDimensions);
        }
        let mut pixels = vec![0u8; width as usize * height as usize * 4];
        let rect = ffi::NimgRect { x: r.x as i32, y: r.y as i32, width: r.width as i32, height: r.height as i32 };
        let status = unsafe {
            ffi::nimg_resize(
                self.pixels.as_ptr(),
                self.stride(),
                rect,
                pixels.as_mut_ptr(),
                width as i32,
                height as i32,
                (width * 4) as i32,
            )
        };
        if status != ffi::OK {
            return Err(Error::Native(status));
        }
        Ok(RgbaImage { width, height, pixels })
    }

    /// Copies `region` out without scaling.
    pub fn crop(&self, r: Rect) -> Result<RgbaImage, Error> {
        if r.width == 0 || r.height == 0 || r.x + r.width > self.width || r.y + r.height > self.height {
            return Err(Error::InvalidDimensions);
        }
        let stride = self.width as usize * 4;
        let row_bytes = r.width as usize * 4;
        let mut pixels = Vec::with_capacity(row_bytes * r.height as usize);
        for y in r.y..r.y + r.height {
            let start = y as usize * stride + r.x as usize * 4;
            pixels.extend_from_slice(&self.pixels[start..start + row_bytes]);
        }
        Ok(RgbaImage { width: r.width, height: r.height, pixels })
    }
}

impl RgbaImage {
    pub fn view(&self) -> ImageView<'_> {
        ImageView { pixels: &self.pixels, width: self.width, height: self.height }
    }

    /// Converts to premultiplied alpha in place.
    pub fn premultiply(&mut self) {
        unsafe { ffi::nimg_premultiply(self.pixels.as_mut_ptr(), self.pixels.len() / 4) }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn canvas(w: u32, h: u32, bg: [u8; 4]) -> RgbaImage {
        RgbaImage { width: w, height: h, pixels: bg.repeat((w * h) as usize) }
    }

    fn paint(img: &mut RgbaImage, r: Rect, c: [u8; 4]) {
        for y in r.y..r.y + r.height {
            for x in r.x..r.x + r.width {
                let i = ((y * img.width + x) * 4) as usize;
                img.pixels[i..i + 4].copy_from_slice(&c);
            }
        }
    }

    #[test]
    fn finds_content_inside_white_margins() {
        let mut img = canvas(100, 80, [255; 4]);
        let content = Rect { x: 10, y: 5, width: 70, height: 60 };
        paint(&mut img, content, [0, 0, 0, 255]);
        assert_eq!(img.view().content_bounds(TrimOptions::default()), Some(content));
    }

    #[test]
    fn tolerates_scan_noise() {
        let mut img = canvas(1000, 100, [255; 4]);
        paint(&mut img, Rect { x: 0, y: 50, width: 1000, height: 50 }, [0, 0, 0, 255]);
        paint(&mut img, Rect { x: 3, y: 2, width: 1, height: 1 }, [0, 0, 0, 255]); // a speck
        let b = img.view().content_bounds(TrimOptions::default()).unwrap();
        assert_eq!(b.y, 50);
    }

    #[test]
    fn flat_image_has_no_content() {
        assert_eq!(canvas(10, 10, [9, 9, 9, 255]).view().content_bounds(TrimOptions::default()), None);
    }

    #[test]
    fn downscale_averages_exactly() {
        // 2x2 checkerboard of black/white averages to mid grey.
        let mut img = canvas(2, 2, [0, 0, 0, 255]);
        paint(&mut img, Rect { x: 1, y: 0, width: 1, height: 1 }, [255; 4]);
        paint(&mut img, Rect { x: 0, y: 1, width: 1, height: 1 }, [255; 4]);
        let out = img.view().resize(None, 1, 1).unwrap();
        assert_eq!(out.pixels, vec![128, 128, 128, 255]);
    }

    #[test]
    fn upscale_and_crop_preserve_flat_colour() {
        let img = canvas(3, 3, [10, 20, 30, 255]);
        let up = img.view().resize(None, 7, 5).unwrap();
        assert!(up.pixels.chunks(4).all(|p| p == [10, 20, 30, 255]));
        let c = img.view().crop(Rect { x: 1, y: 1, width: 2, height: 2 }).unwrap();
        assert_eq!((c.width, c.height, c.pixels.len()), (2, 2, 16));
    }

    #[test]
    fn rejects_bad_input() {
        assert_eq!(ImageView::new(&[0; 3], 1, 1).err(), Some(Error::InvalidDimensions));
        let img = canvas(4, 4, [0; 4]);
        assert!(img.view().resize(Some(Rect { x: 3, y: 0, width: 2, height: 1 }), 1, 1).is_err());
    }

    #[test]
    fn premultiplies() {
        let mut img = RgbaImage { width: 1, height: 1, pixels: vec![200, 100, 50, 128] };
        img.premultiply();
        assert_eq!(img.pixels, vec![100, 50, 25, 128]);
    }
}
