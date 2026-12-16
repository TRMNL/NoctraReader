//! Page rendering: decode (Rust `image`), then trim, scale and tile with the C++ kernels.

use crate::error::{CoreError, Result};
use crate::model::{PageRenderOptions, PageTile, PixelRect, RenderedPage};
use noctra_imgproc::{ImageView, Rect, RgbaImage, TrimOptions};

/// Never trim away more than this fraction of either dimension; beyond it the
/// "margin" is almost certainly artwork.
const MAX_TRIM_FRACTION: f64 = 0.35;
/// Fallback tile height when the app does not specify one. Safe for every GPU.
const DEFAULT_TILE_HEIGHT: u32 = 2048;

pub fn render_page(encoded: &[u8], opts: PageRenderOptions) -> Result<RenderedPage> {
    let decoded = image::load_from_memory(encoded)?.to_rgba8();
    let (width, height) = decoded.dimensions();
    let source = RgbaImage { width, height, pixels: decoded.into_raw() };
    let view = source.view();

    let region = if opts.trim_borders { trim_region(&view) } else { None };
    let (rw, rh) = region.map_or((width, height), |r| (r.width, r.height));

    // Only ever downscale: upscaling costs memory and the GPU does it for free.
    let processed = if opts.target_width > 0 && opts.target_width < rw {
        let th = ((rh as f64) * (opts.target_width as f64) / (rw as f64)).round().max(1.0) as u32;
        view.resize(region, opts.target_width, th)?
    } else if let Some(r) = region {
        view.crop(r)?
    } else {
        source.clone()
    };
    drop(source);

    let max_tile = if opts.max_tile_height == 0 { DEFAULT_TILE_HEIGHT } else { opts.max_tile_height };
    Ok(RenderedPage { width: processed.width, height: processed.height, tiles: tile(processed, max_tile)? })
}

/// The part of an RGBA image worth showing once uniform margins are trimmed,
/// or None when there is nothing (safe) to trim. Apps call this on a small
/// preview and scale the result, so the full page never crosses the FFI.
pub fn content_bounds(pixels: &[u8], width: u32, height: u32) -> Result<Option<PixelRect>> {
    let view = ImageView::new(pixels, width, height).map_err(|e| CoreError::Image { reason: e.to_string() })?;
    Ok(trim_region(&view).map(|r| PixelRect { x: r.x, y: r.y, width: r.width, height: r.height }))
}

fn trim_region(view: &ImageView<'_>) -> Option<Rect> {
    let r = view.content_bounds(TrimOptions::default())?;
    let kept_w = r.width as f64 / view.width() as f64;
    let kept_h = r.height as f64 / view.height() as f64;
    let trimmed_anything = r.width != view.width() || r.height != view.height();
    (trimmed_anything && kept_w >= 1.0 - MAX_TRIM_FRACTION && kept_h >= 1.0 - MAX_TRIM_FRACTION).then_some(r)
}

/// Splits a tall image into stacked tiles and premultiplies alpha.
fn tile(mut img: RgbaImage, max_height: u32) -> Result<Vec<PageTile>> {
    if img.height <= max_height {
        img.premultiply();
        return Ok(vec![PageTile { width: img.width, height: img.height, pixels: img.pixels }]);
    }
    let view = img.view();
    let mut tiles = Vec::with_capacity(img.height.div_ceil(max_height) as usize);
    let mut y = 0;
    while y < img.height {
        let h = max_height.min(img.height - y);
        let mut part = view.crop(Rect { x: 0, y, width: img.width, height: h })?;
        part.premultiply();
        tiles.push(PageTile { width: part.width, height: part.height, pixels: part.pixels });
        y += h;
    }
    Ok(tiles)
}

/// Rejects responses that are not images before they reach the decoder (for
/// example an HTML error page served with status 200).
pub fn sniff_image(bytes: &[u8]) -> Result<()> {
    image::guess_format(bytes)
        .map(|_| ())
        .map_err(|_| CoreError::Image { reason: "the server did not return an image".into() })
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{ImageFormat, Rgba};
    use std::io::Cursor;

    fn png(w: u32, h: u32, f: impl Fn(u32, u32) -> Rgba<u8>) -> Vec<u8> {
        let img = image::RgbaImage::from_fn(w, h, f);
        let mut out = Cursor::new(Vec::new());
        img.write_to(&mut out, ImageFormat::Png).unwrap();
        out.into_inner()
    }

    #[test]
    fn trims_scales_and_tiles() {
        // 200x1000 page: 20px white margins around black content.
        let bytes = png(200, 1000, |x, y| {
            if (20..180).contains(&x) && (20..980).contains(&y) { Rgba([0, 0, 0, 255]) } else { Rgba([255; 4]) }
        });
        let opts = PageRenderOptions { target_width: 80, trim_borders: true, max_tile_height: 200 };
        let page = render_page(&bytes, opts).unwrap();
        assert_eq!(page.width, 80);
        assert_eq!(page.height, 480, "160x960 content scaled to width 80");
        assert_eq!(page.tiles.len(), 3);
        assert_eq!(page.tiles.iter().map(|t| t.height).sum::<u32>(), 480);
        assert!(page.tiles[0].pixels.chunks(4).all(|p| p == [0, 0, 0, 255]), "margins gone");
    }

    #[test]
    fn content_bounds_of_a_preview() {
        // 50x100 preview: 5px white margins around black content.
        let img = image::RgbaImage::from_fn(50, 100, |x, y| {
            if (5..45).contains(&x) && (5..95).contains(&y) { Rgba([0, 0, 0, 255]) } else { Rgba([255; 4]) }
        });
        let r = content_bounds(img.as_raw(), 50, 100).unwrap();
        assert_eq!(r, Some(PixelRect { x: 5, y: 5, width: 40, height: 90 }));
        let plain = image::RgbaImage::from_pixel(10, 10, Rgba([0, 0, 0, 255]));
        assert_eq!(content_bounds(plain.as_raw(), 10, 10).unwrap(), None, "nothing to trim");
        assert!(content_bounds(&[0; 7], 2, 2).is_err(), "buffer size is checked");
    }

    #[test]
    fn never_upscales_or_overtrims() {
        // A small mark in a mostly white panel: the "content" is 10% of the width,
        // so trimming to it would cut artwork. Nothing is cut and nothing is upscaled.
        let bytes = png(50, 40, |x, _| if (20..25).contains(&x) { Rgba([0, 0, 0, 255]) } else { Rgba([255; 4]) });
        let opts = PageRenderOptions { target_width: 400, trim_borders: true, max_tile_height: 0 };
        let page = render_page(&bytes, opts).unwrap();
        assert_eq!((page.width, page.height), (50, 40));
    }

    #[test]
    fn rejects_non_images() {
        assert!(sniff_image(b"<html>").is_err());
        assert!(sniff_image(&png(1, 1, |_, _| Rgba([0; 4]))).is_ok());
    }
}
