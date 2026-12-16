//! Page rendering: decode (Rust `image`), then trim, scale and tile with the C++ kernels.

use crate::error::{CoreError, Result};
use crate::model::{PageRenderOptions, PageTile, RenderedPage};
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
