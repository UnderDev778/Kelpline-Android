//! The few things that the shared colour files take from GPUI, which doesn't run on
//! Android. The conversions give the same colours as GPUI's own.

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Hsla {
    pub h: f32,
    pub s: f32,
    pub l: f32,
    pub a: f32,
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Rgba {
    pub r: f32,
    pub g: f32,
    pub b: f32,
    pub a: f32,
}

pub fn hsla(h: f32, s: f32, l: f32, a: f32) -> Hsla {
    let part = |v: f32| v.clamp(0.0, 1.0);
    Hsla {
        h: part(h),
        s: part(s),
        l: part(l),
        a: part(a),
    }
}

impl From<Rgba> for Hsla {
    fn from(Rgba { r, g, b, a }: Rgba) -> Self {
        let (max, min) = (r.max(g).max(b), r.min(g).min(b));
        let delta = max - min;
        let l = (max + min) / 2.0;
        let s = match l {
            0.0 | 1.0 => 0.0,
            l if l < 0.5 => delta / (2.0 * l),
            l => delta / (2.0 - 2.0 * l),
        };
        let h = if delta == 0.0 {
            0.0
        } else if max == r {
            ((g - b) / delta).rem_euclid(6.0) / 6.0
        } else if max == g {
            ((b - r) / delta + 2.0) / 6.0
        } else {
            ((r - g) / delta + 4.0) / 6.0
        };
        Self { h, s, l, a }
    }
}

impl From<Hsla> for Rgba {
    fn from(Hsla { h, s, l, a }: Hsla) -> Self {
        let c = (1.0 - (2.0 * l - 1.0).abs()) * s;
        let x = c * (1.0 - ((h * 6.0) % 2.0 - 1.0).abs());
        let m = l - c / 2.0;
        let (c, x) = (c + m, x + m);
        let (r, g, b) = match (h * 6.0).floor() as i32 {
            0 | 6 => (c, x, m),
            1 => (x, c, m),
            2 => (m, c, x),
            3 => (m, x, c),
            4 => (x, m, c),
            _ => (c, m, x),
        };
        let part = |v: f32| v.clamp(0.0, 1.0);
        Self {
            r: part(r),
            g: part(g),
            b: part(b),
            a,
        }
    }
}

/// Colours from one end to the other. The phone draws these itself.
#[derive(Clone, Copy)]
pub struct Background;

#[derive(Clone, Copy)]
pub struct Stop;

pub fn linear_color_stop(_: Hsla, _: f32) -> Stop {
    Stop
}

pub fn linear_gradient(_: f32, _: Stop, _: Stop) -> Background {
    Background
}

/// GPUI has a type of its own for this.
#[derive(Clone, Copy)]
pub struct DevicePixels(u32);

impl From<DevicePixels> for u32 {
    fn from(pixels: DevicePixels) -> Self {
        pixels.0
    }
}

pub struct Size {
    pub width: DevicePixels,
    pub height: DevicePixels,
}

/// A picture with blue first, as GPUI keeps them.
pub struct RenderImage {
    size: Size,
    pixels: Vec<u8>,
}

impl RenderImage {
    pub fn new(picture: &image::RgbaImage) -> Self {
        let mut pixels = picture.as_raw().clone();
        for pixel in pixels.as_chunks_mut::<4>().0 {
            pixel.swap(0, 2);
        }
        let [width, height] = [picture.width(), picture.height()].map(DevicePixels);
        Self {
            size: Size { width, height },
            pixels,
        }
    }

    pub fn size(&self, _: usize) -> &Size {
        &self.size
    }

    pub fn as_bytes(&self, _: usize) -> Option<&[u8]> {
        Some(&self.pixels)
    }
}
