//! Calm, dark colours taken from the cover of the song that is playing.

use std::time::{Duration, Instant};

use gpui::{Hsla, RenderImage, Rgba, hsla};
use image::{DynamicImage, RgbaImage};

use crate::settings::{Blend, Colours, Ink, Look, Mode};

const BINS: usize = 24;
const FADE: Duration = Duration::from_millis(1100);

/// How bright the background lights may be. Text is checked against this.
const LIGHT_LUMINANCE: f32 = 0.085;
const ACCENT_LUMINANCE: f32 = 0.52;
const GROUND_LUMINANCE: f32 = 0.0065;
/// The same for light looks, where the lights are pastel and text is dark.
const PASTEL_LUMINANCE: f32 = 0.7;
const DEEP_ACCENT_LUMINANCE: f32 = 0.1;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Palette {
    pub ground: Hsla,
    pub lights: [Hsla; 4],
    pub accent: Hsla,
    /// As bright as the accent, for fills that go from one to the other.
    pub second: Hsla,
    /// Whether the background is light and the text dark.
    pub light: bool,
    /// Whether text has a little of the accent in it.
    pub tinted: bool,
}

impl Default for Palette {
    fn default() -> Self {
        Tones::default().palette(&Look::default())
    }
}

/// A colour of a cover without its brightness, in a space where equal steps look
/// equal (OKLCH). In the usual HSL, a blue turns purple as it gets brighter.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Tone {
    /// Around the colour wheel, in turns.
    hue: f32,
    /// From 0 for grey to about 0.3 for the most vivid.
    chroma: f32,
    /// Whether this is the white of the cover, which stays white where it can.
    pale: bool,
}

const WHITE: Tone = Tone {
    hue: 0.72,
    chroma: 0.006,
    pale: true,
};
/// How bright white is on lines and buttons, and behind text.
const WHITE_LUMINANCE: f32 = 0.86;
const MIST: f32 = 1.08;
/// How much of a cover has to be white for it to be one of its colours.
const WHITE_SHARE: f32 = 0.2;

/// The colours found in a cover, before the user's look is applied to them.
#[derive(Clone, Debug, PartialEq)]
pub struct Tones(
    /// The one that leads first, and never empty.
    Vec<Tone>,
);

impl Default for Tones {
    /// Slate, for when nothing is playing.
    fn default() -> Self {
        let slate = |hue| Tone {
            hue,
            chroma: 0.04,
            pale: false,
        };
        Self([0.75, 0.81, 0.69].map(slate).into())
    }
}

/// Where a look's colours come from, ready to be made as bright as needed.
enum Source {
    Cover(Vec<Tone>),
    /// Hues and one saturation, as the user picks them.
    Picked([f32; 3], f32),
}

impl Source {
    /// The `i`th colour with this brightness, and `vivid` times its usual strength.
    fn shade(&self, i: usize, vivid: f32, target: f32) -> Hsla {
        match self {
            Source::Cover(tones) => {
                let tone = tones[i % tones.len()];
                let target = match (tone.pale, target) {
                    (true, t) if t == ACCENT_LUMINANCE => WHITE_LUMINANCE,
                    (true, t) if t <= LIGHT_LUMINANCE => t * MIST,
                    (_, t) => t,
                };
                // A cover with one colour still gets some variety.
                let hue = tone.hue + (i / tones.len()) as f32 * 0.03;
                let (hue, chroma) = settle(hue, tone.chroma * vivid, target);
                shade_of(hue, chroma.min(0.24), target)
            }
            Source::Picked(hues, saturation) => {
                let most = if vivid > 1.0 { 0.8 } else { 0.85 };
                with_luminance(hues[i % 3], (saturation * vivid).clamp(0.0, most), target)
            }
        }
    }
}

/// Dark yellow looks like mud and a little green, so it leans towards amber and
/// gets more colour.
fn settle(hue: f32, chroma: f32, target: f32) -> (f32, f32) {
    const YELLOW: f32 = 0.29;
    let near = (1.0 - (hue.rem_euclid(1.0) - YELLOW).abs() / 0.09).max(0.0);
    let by = near * (1.0 - target / 0.3).clamp(0.0, 1.0);
    (hue - 0.085 * by, chroma * (1.0 + 0.6 * by))
}

impl Tones {
    /// Colours to show themes with before anything has played.
    pub fn sample() -> Self {
        let tone = |hue, chroma| Tone {
            hue,
            chroma,
            pale: false,
        };
        Self(vec![tone(0.52, 0.11), tone(0.8, 0.12), tone(0.68, 0.1)])
    }

    /// These colours as the user wants to see them, or the user's own instead.
    pub fn palette(&self, look: &Look) -> Palette {
        let strength = f32::from(look.strength) / 100.0;
        let glow = f32::from(look.glow) / 100.0;
        let source = match look.colours {
            Colours::Song => {
                let mut tones = self.arranged(look.blend);
                for tone in &mut tones {
                    tone.chroma *= strength;
                }
                Source::Cover(tones)
            }
            Colours::Own => {
                let (own, spread) = (f32::from(look.hue) / 360.0, f32::from(look.spread) / 360.0);
                let hues = [own, own + spread, own + 1.0 - spread].map(f32::fract);
                Source::Picked(hues, 0.52 * strength)
            }
        };
        let palette = match look.mode {
            Mode::Dark => Palette::dark(&source, glow),
            Mode::Light => Palette::pastel(&source, glow),
        };
        Palette {
            tinted: look.ink == Ink::Tinted,
            ..palette
        }
    }

    #[cfg(test)]
    pub fn white() -> Self {
        Self(vec![WHITE])
    }

    #[cfg(test)]
    pub fn one(hue: f32, chroma: f32) -> Self {
        Self(vec![Tone {
            hue,
            chroma,
            pale: false,
        }])
    }

    /// The cover's colours, or others that go with its strongest one.
    fn arranged(&self, blend: Blend) -> Vec<Tone> {
        let first = self.0[0];
        let turned = |by: &[f32]| {
            let tone = |by: &f32| Tone {
                hue: (first.hue + by).rem_euclid(1.0),
                ..first
            };
            by.iter().map(tone).collect()
        };
        match blend {
            Blend::Cover => self.0.clone(),
            Blend::Single => turned(&[0.0, 0.02, -0.02]),
            Blend::Contrast => turned(&[0.0, 0.5, 0.06]),
            Blend::Prism => turned(&[0.0, 0.33, 0.67, 0.17]),
        }
    }
}

/// From OKLab to light, without the curve that screens use.
fn linear_of(l: f32, a: f32, b: f32) -> [f32; 3] {
    let x = (l + 0.396_337_78 * a + 0.215_803_76 * b).powi(3);
    let y = (l - 0.105_561_346 * a - 0.063_854_17 * b).powi(3);
    let z = (l - 0.089_484_18 * a - 1.291_485_5 * b).powi(3);
    [
        4.076_741_7 * x - 3.307_711_6 * y + 0.230_969_94 * z,
        -1.268_438 * x + 2.609_757_4 * y - 0.341_319_4 * z,
        -0.004_196_086_3 * x - 0.703_418_6 * y + 1.707_614_7 * z,
    ]
}

/// Lightness and the two colour directions of a pixel.
fn oklab_of(rgb: [f32; 3]) -> [f32; 3] {
    let [r, g, b] = rgb.map(straight);
    let x = (0.412_221_46 * r + 0.536_332_55 * g + 0.051_445_995 * b).cbrt();
    let y = (0.211_903_5 * r + 0.680_699_5 * g + 0.107_396_96 * b).cbrt();
    let z = (0.088_302_46 * r + 0.281_718_85 * g + 0.629_978_7 * b).cbrt();
    [
        0.210_454_26 * x + 0.793_617_8 * y - 0.004_072_047 * z,
        1.977_998_5 * x - 2.428_592_2 * y + 0.450_593_7 * z,
        0.025_904_037 * x + 0.782_771_77 * y - 0.808_675_77 * z,
    ]
}

/// Takes the curve out of one part of a screen colour.
fn straight(v: f32) -> f32 {
    if v <= 0.04045 {
        v / 12.92
    } else {
        ((v + 0.055) / 1.055).powf(2.4)
    }
}

/// A hue as bright as `target`, and as vivid as asked for or as screens can.
fn shade_of(hue: f32, chroma: f32, target: f32) -> Hsla {
    let (sin, cos) = (hue * std::f32::consts::TAU).sin_cos();
    let at = |l: f32| {
        let mut chroma = chroma;
        loop {
            let c = linear_of(l, chroma * cos, chroma * sin);
            if chroma < 0.002 || c.iter().all(|v| (-0.0005..=1.0005).contains(v)) {
                return c.map(|v| v.clamp(0.0, 1.0));
            }
            chroma *= 0.94;
        }
    };
    let (mut low, mut high) = (0.0, 1.0);
    for _ in 0..14 {
        let middle = (low + high) / 2.0;
        let [r, g, b] = at(middle);
        if 0.2126 * r + 0.7152 * g + 0.0722 * b < target {
            low = middle;
        } else {
            high = middle;
        }
    }
    let [r, g, b] = at((low + high) / 2.0).map(|v| match v <= 0.003_130_8 {
        true => v * 12.92,
        false => 1.055 * v.powf(1.0 / 2.4) - 0.055,
    });
    Hsla::from(Rgba { r, g, b, a: 1.0 })
}

pub fn luminance(color: Hsla) -> f32 {
    let c = Rgba::from(color);
    0.2126 * straight(c.r) + 0.7152 * straight(c.g) + 0.0722 * straight(c.b)
}

fn blend(a: Hsla, b: Hsla, amount: f32) -> Hsla {
    let (a, b) = (Rgba::from(a), Rgba::from(b));
    let part = |x: f32, y: f32| x + (y - x) * amount;
    Hsla::from(Rgba {
        r: part(a.r, b.r),
        g: part(a.g, b.g),
        b: part(a.b, b.b),
        a: 1.0,
    })
}

/// Equal lightness looks far brighter in yellow than in blue, so the lightness
/// is chosen by how bright the result really is.
pub fn with_luminance(hue: f32, saturation: f32, target: f32) -> Hsla {
    let (mut low, mut high) = (0.0, 1.0);
    for _ in 0..16 {
        let middle = (low + high) / 2.0;
        if luminance(hsla(hue, saturation, middle, 1.0)) < target {
            low = middle;
        } else {
            high = middle;
        }
    }
    hsla(hue, saturation, low, 1.0)
}

impl Palette {
    /// A `glow` of 0 leaves plain black, and 1 is as bright as text allows.
    fn dark(source: &Source, glow: f32) -> Self {
        let light = |i: usize| source.shade(i, 1.0, LIGHT_LUMINANCE * glow);
        Self {
            ground: source.shade(0, 0.6, GROUND_LUMINANCE * glow),
            lights: [light(0), light(1), light(2), light(3)],
            accent: source.shade(0, 1.4, ACCENT_LUMINANCE),
            second: source.shade(1, 1.4, ACCENT_LUMINANCE),
            light: false,
            tinted: false,
        }
    }

    /// The same colours on paper. A `glow` of 0 leaves the paper plain.
    fn pastel(source: &Source, glow: f32) -> Self {
        let paper = hsla(0.11, 0.32, 0.95, 1.0);
        let light = |i: usize| blend(paper, source.shade(i, 1.2, PASTEL_LUMINANCE), glow);
        Self {
            ground: paper,
            lights: [light(0), light(1), light(2), light(3)],
            accent: source.shade(0, 1.5, DEEP_ACCENT_LUMINANCE),
            second: source.shade(1, 1.5, DEEP_ACCENT_LUMINANCE),
            light: true,
            tinted: false,
        }
    }
}

/// What a cover has around one hue.
#[derive(Clone, Copy, Default)]
struct Bin {
    /// How much it catches the eye.
    weight: f32,
    /// The colour directions of its pixels, added up by weight.
    a: f32,
    b: f32,
    /// The same for how vivid they are.
    chroma: f32,
}

impl Tones {
    /// Finds up to three separate colours, the one that leads first. This goes
    /// through the whole picture, so keep it off the window's thread.
    pub fn from_cover(cover: &RenderImage) -> Option<Self> {
        let size = cover.size(0);
        let pixels = cover.as_bytes(0)?.to_vec();
        let pixels = RgbaImage::from_raw(size.width.into(), size.height.into(), pixels)?;
        let small = DynamicImage::from(pixels).thumbnail(48, 48).to_rgb8();
        let mut bins = [Bin::default(); BINS];
        let mut white = 0;
        for (x, y, pixel) in small.enumerate_pixels() {
            // Pictures are kept with blue first.
            let [b, g, r] = pixel.0.map(|v| f32::from(v) / 255.0);
            let [l, a, b] = oklab_of([r, g, b]);
            let chroma = a.hypot(b);
            if l > 0.88 && chroma < 0.04 {
                white += 1;
            }
            // Nearly black and nearly white have a hue, but nobody sees it.
            let seen = ((l - 0.12) / 0.2).clamp(0.0, 1.0) * ((0.99 - l) / 0.06).clamp(0.0, 1.0);
            let hue = b.atan2(a) / std::f32::consts::TAU;
            let hue = hue.rem_euclid(1.0);
            // Skin, wood and old paper are on most covers and in few people's
            // minds when they think of one.
            let plain = (0.08..0.24).contains(&hue) && chroma < 0.11;
            // The edges are background more often than not.
            let middle = |v: u32, of: u32| 1.0 - (v as f32 / of as f32 - 0.5).abs() * 0.5;
            let place = middle(x, small.width()).min(middle(y, small.height()));
            let weight =
                (chroma - 0.02).max(0.0).powf(1.1) * seen * place * if plain { 0.45 } else { 1.0 };
            let bin = &mut bins[(hue * BINS as f32) as usize % BINS];
            bin.weight += weight;
            bin.a += a * weight;
            bin.b += b * weight;
            bin.chroma += chroma * weight;
        }
        let white = white as f32 >= small.pixels().len() as f32 * WHITE_SHARE;
        let total: f32 = bins.iter().map(|b| b.weight).sum();
        if total < small.pixels().len() as f32 * 0.000_7 {
            // Black and white stays that, with a breath of blue. It is never without
            // white, because everything else would be grey on grey.
            let silver = Tone {
                chroma: 0.008,
                pale: false,
                ..WHITE
            };
            return Some(Self(vec![WHITE, silver]));
        }
        let mut tones = Vec::new();
        while tones.len() < 3 {
            let near = |i: usize, by: usize| bins[(i + BINS + by - 1) % BINS];
            let score = |i: usize| near(i, 0).weight + near(i, 1).weight + near(i, 2).weight;
            let best = (0..BINS)
                .max_by(|a, b| score(*a).total_cmp(&score(*b)))
                .unwrap_or(0);
            let found = score(best);
            if found < total * 0.06 {
                break;
            }
            let sum = |part: fn(Bin) -> f32| (0..3).map(|by| part(near(best, by))).sum::<f32>();
            let hue = sum(|b| b.b).atan2(sum(|b| b.a)) / std::f32::consts::TAU;
            // As vivid as the cover is, within what is calm behind text.
            let chroma = (sum(|b| b.chroma) / found * 0.95).clamp(0.03, 0.165);
            tones.push(Tone {
                hue: hue.rem_euclid(1.0),
                chroma,
                pale: false,
            });
            for by in 0..5 {
                bins[(best + BINS + by - 2) % BINS] = Bin::default();
            }
        }
        // White comes second, so that it is what the leading colour flows into.
        if white {
            tones.insert(1, WHITE);
        }
        Some(Self(tones))
    }
}

impl Palette {
    fn mix(&self, to: &Self, amount: f32) -> Self {
        let blend = |a: Hsla, b: Hsla| blend(a, b, amount);
        Self {
            ground: blend(self.ground, to.ground),
            lights: std::array::from_fn(|i| blend(self.lights[i], to.lights[i])),
            accent: blend(self.accent, to.accent),
            second: blend(self.second, to.second),
            light: to.light,
            tinted: to.tinted,
        }
    }
}

/// Moves from one song's colours to the next without a jump.
pub struct Fade {
    from: Palette,
    to: Palette,
    started: Instant,
}

impl Fade {
    pub fn new(palette: Palette) -> Self {
        Self {
            from: palette,
            to: palette,
            started: Instant::now(),
        }
    }

    pub fn go_to(&mut self, palette: Palette, now: Instant) {
        if palette != self.to {
            // Starts from what is on screen, even in the middle of a fade.
            self.from = self.at(now).0;
            self.to = palette;
            self.started = now;
        }
    }

    /// Changes at once, for a colour the user is dragging.
    pub fn jump_to(&mut self, palette: Palette) {
        self.from = palette;
        self.to = palette;
    }

    /// The colours to draw, and whether they are still changing.
    pub fn at(&self, now: Instant) -> (Palette, bool) {
        let passed = now.saturating_duration_since(self.started);
        if self.from == self.to || passed >= FADE {
            return (self.to, false);
        }
        let part = passed.as_secs_f32() / FADE.as_secs_f32();
        let eased = part * part * (3.0 - 2.0 * part);
        (self.from.mix(&self.to, eased), true)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    fn cover(color: impl Fn(u32, u32) -> [u8; 3]) -> std::sync::Arc<gpui::RenderImage> {
        let mut out = Cursor::new(Vec::new());
        image::RgbImage::from_fn(60, 60, |x, y| image::Rgb(color(x, y)))
            .write_to(&mut out, image::ImageFormat::Png)
            .unwrap();
        crate::pictures::open(out.get_ref(), crate::pictures::Size::Usual).unwrap()
    }

    fn close(a: f32, b: f32) -> bool {
        let d = (a - b).abs();
        d.min(1.0 - d) < 0.04
    }

    fn found(color: impl Fn(u32, u32) -> [u8; 3]) -> Tones {
        Tones::from_cover(&cover(color)).unwrap()
    }

    /// The hue of a screen colour, as tones have it.
    fn hue_of(rgb: [u8; 3]) -> f32 {
        let [_, a, b] = oklab_of(rgb.map(|v| f32::from(v) / 255.0));
        (b.atan2(a) / std::f32::consts::TAU).rem_euclid(1.0)
    }

    const RED: [u8; 3] = [230, 30, 30];
    const BLUE: [u8; 3] = [30, 60, 230];

    #[test]
    fn the_strongest_colours_lead_in_order() {
        let tones = found(|x, _| if x < 40 { RED } else { BLUE });
        assert_eq!(tones.0.len(), 2);
        assert!(close(tones.0[0].hue, hue_of(RED)), "{:?}", tones.0);
        assert!(close(tones.0[1].hue, hue_of(BLUE)), "{:?}", tones.0);
        let p = tones.palette(&Look::default());
        assert!(close(p.accent.h, 0.0), "{:?}", p.accent);
    }

    #[test]
    fn a_blue_cover_doesnt_turn_purple() {
        let tones = found(|_, _| BLUE);
        let accent = Rgba::from(tones.palette(&Look::default()).accent);
        assert!(accent.g > accent.r + 0.05, "{accent:?}");
    }

    #[test]
    fn something_vivid_leads_before_a_face_or_a_wall() {
        // A third of the cover is teal, and the rest is the colour of skin.
        let tones = found(|x, _| {
            if x < 20 {
                [20, 150, 140]
            } else {
                [196, 160, 136]
            }
        });
        assert!(
            close(tones.0[0].hue, hue_of([20, 150, 140])),
            "{:?}",
            tones.0
        );
    }

    #[test]
    fn a_faded_cover_gives_faded_colours() {
        let (faded, vivid) = (found(|_, _| [120, 134, 140]), found(|_, _| [0, 150, 220]));
        assert!(faded.0[0].chroma * 2.5 < vivid.0[0].chroma);
    }

    #[test]
    fn black_and_white_covers_stay_grey() {
        let p = found(|x, _| [(x * 4) as u8; 3]).palette(&Look::default());
        let c = Rgba::from(p.lights[0]);
        assert!((c.r - c.b).abs() < 0.05, "{c:?}");
        // White is white, also in the dark.
        assert!(luminance(p.accent) > 0.8, "{:?}", p.accent);
    }

    #[test]
    fn a_white_cover_with_a_red_name_is_red_and_white() {
        let tones = found(|x, _| if x < 18 { RED } else { [250; 3] });
        let p = tones.palette(&Look::default());
        assert!(close(p.accent.h, 0.0) && p.accent.s > 0.4, "{:?}", p.accent);
        assert!(
            luminance(p.second) > 0.8 && p.second.s < 0.4,
            "{:?}",
            p.second
        );
        // A little white in a corner doesn't count.
        let tones = found(|x, y| if x < 15 && y < 15 { [250; 3] } else { RED });
        assert!(!tones.0.iter().any(|t| t.pale));
    }

    #[test]
    fn every_colour_is_equally_bright() {
        for (i, chroma) in (0..36).flat_map(|i| [(i, 0.03), (i, 0.165)]) {
            let hue = i as f32 / 36.0;
            let look = Look {
                strength: 160,
                ..Look::default()
            };
            let p = Tones::one(hue, chroma).palette(&look);
            for light in p.lights {
                assert!((luminance(light) - LIGHT_LUMINANCE).abs() < 0.01);
            }
            assert!((luminance(p.accent) - ACCENT_LUMINANCE).abs() < 0.015);
        }
    }

    #[test]
    fn a_look_can_replace_dim_and_drain_the_colours() {
        let song = Tones::one(hue_of(RED), 0.12);
        let own = Look {
            colours: Colours::Own,
            hue: 180,
            ..Look::default()
        };
        assert!(close(song.palette(&own).lights[0].h, 0.5));
        let dark = Look {
            glow: 0,
            ..Look::default()
        };
        assert!(luminance(song.palette(&dark).lights[0]) < 0.001);
        assert!(luminance(song.palette(&dark).ground) < 0.001);
        let grey = Look {
            strength: 0,
            ..Look::default()
        };
        assert!(song.palette(&grey).lights[0].s < 0.02);
    }

    #[test]
    fn a_look_can_put_other_colours_beside_the_strongest() {
        let mut song = Tones::one(0.1, 0.1);
        song.0.extend(Tones::one(0.2, 0.05).0);
        let hues = |blend| {
            song.arranged(blend)
                .iter()
                .map(|t| t.hue)
                .collect::<Vec<_>>()
        };
        assert_eq!(hues(Blend::Cover), [0.1, 0.2]);
        assert!(hues(Blend::Single).iter().all(|h| close(*h, 0.1)));
        assert!(close(hues(Blend::Contrast)[1], 0.6));
        assert_eq!(hues(Blend::Prism).len(), 4);
    }

    #[test]
    fn fading_starts_from_the_screen_and_then_stops() {
        let (a, b) = (
            Palette::dark(&Source::Picked([0.0; 3], 0.5), 1.0),
            Palette::dark(&Source::Picked([0.5; 3], 0.5), 1.0),
        );
        let start = Instant::now();
        let mut fade = Fade::new(a);
        assert!(!fade.at(start).1);
        fade.go_to(b, start);
        let (halfway, moving) = fade.at(start + FADE / 2);
        assert!(moving && halfway != a && halfway != b);
        fade.go_to(a, start + FADE / 2);
        assert_eq!(fade.from, halfway);
        assert_eq!(fade.at(start + FADE * 2), (a, false));
    }
}
