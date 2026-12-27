//! Colour roles for the interface, built from the current palette.

use gpui::{Background, Hsla, hsla, linear_color_stop, linear_gradient};

use crate::palette::{Palette, with_luminance};

#[derive(Clone, Copy)]
pub struct Theme {
    /// The colour behind everything, and of text on the accent's opposite.
    pub ink: Hsla,
    /// A solid surface for menus and tips.
    pub sheet: Hsla,
    pub raised: Hsla,
    pub rule: Hsla,
    pub text: Hsla,
    pub muted: Hsla,
    pub signal: Hsla,
    /// What the accent flows into along lines and sliders.
    pub second: Hsla,
    /// The two strongest lights behind the panels.
    pub lights: [Hsla; 2],
    pub on_signal: Hsla,
    /// The ring around whatever the keyboard is on.
    pub ring: Hsla,
    pub fault: Hsla,
    /// Whether this is dark text on a light background.
    pub light: bool,
}

impl Theme {
    /// From the second accent to the first, at this angle: 90 is left to right and
    /// 0 is upwards.
    pub fn flow(&self, angle: f32) -> Background {
        linear_gradient(
            angle,
            linear_color_stop(self.second, 0.0),
            linear_color_stop(self.signal, 1.0),
        )
    }

    /// The accent under the pointer, a step brighter.
    pub fn lit(&self) -> Hsla {
        let l = self.signal.l;
        Hsla {
            l: l + (1.0 - l) * 0.3,
            ..self.signal
        }
    }

    /// A see-through layer that stands out from the background: white on dark
    /// looks and black on light ones.
    pub fn wash(&self, strength: f32) -> Hsla {
        if self.light {
            hsla(0.08, 0.3, 0.12, strength * 0.8)
        } else {
            hsla(0.0, 0.0, 1.0, strength)
        }
    }

    /// A see-through layer that sinks into the background.
    pub fn well(&self, strength: f32) -> Hsla {
        if self.light {
            hsla(0.08, 0.3, 0.12, strength * 0.35)
        } else {
            hsla(0.0, 0.0, 0.0, strength)
        }
    }
}

impl From<Palette> for Theme {
    fn from(p: Palette) -> Self {
        if p.light {
            let dark = |alpha| hsla(0.08, 0.3, 0.12, alpha);
            return Self {
                ink: p.ground,
                sheet: hsla(p.ground.h, p.ground.s, p.ground.l + 0.03, 1.0),
                raised: dark(0.09),
                rule: dark(0.2),
                text: match p.tinted {
                    true => with_luminance(p.accent.h, 0.6, 0.02),
                    false => hsla(0.08, 0.25, 0.1, 1.0),
                },
                muted: match p.tinted {
                    true => with_luminance(p.accent.h, 0.4, 0.055),
                    false => hsla(0.08, 0.14, 0.25, 1.0),
                },
                signal: p.accent,
                second: p.second,
                lights: [p.lights[0], p.lights[1]],
                on_signal: hsla(p.accent.h, 0.4, 0.97, 1.0),
                ring: dark(0.9),
                fault: hsla(0.98, 0.9, 0.28, 1.0),
                light: true,
            };
        }
        let white = |alpha| hsla(0.0, 0.0, 1.0, alpha);
        Self {
            ink: p.ground,
            sheet: hsla(p.ground.h, p.ground.s, p.ground.l + 0.07, 1.0),
            raised: white(0.11),
            rule: white(0.14),
            // Vivid enough to be a colour, and bright enough to read in all of them.
            text: match p.tinted {
                true => with_luminance(p.accent.h, 0.75, 0.78),
                false => hsla(0.11, 0.3, 0.95, 1.0),
            },
            muted: match p.tinted {
                true => with_luminance(p.accent.h, 0.35, 0.6),
                false => hsla(0.73, 0.16, 0.82, 1.0),
            },
            signal: p.accent,
            second: p.second,
            lights: [p.lights[0], p.lights[1]],
            on_signal: hsla(p.accent.h, 0.4, 0.07, 1.0),
            ring: white(0.85),
            fault: hsla(0.97, 1.0, 0.88, 1.0),
            light: false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        palette::{Tones, luminance},
        settings::{Colours, Ink, Look, Mode},
    };

    fn contrast(a: Hsla, b: Hsla) -> f32 {
        let (a, b) = (luminance(a), luminance(b));
        (a.max(b) + 0.05) / (a.min(b) + 0.05)
    }

    /// Every colour, strength and glow the settings offer has to stay readable.
    #[test]
    fn text_is_readable_in_every_look() {
        for (mode, ink) in [
            (Mode::Dark, Ink::Plain),
            (Mode::Dark, Ink::Tinted),
            (Mode::Light, Ink::Plain),
            (Mode::Light, Ink::Tinted),
        ] {
            // Colours the user picked, then those of faded and vivid covers.
            for (hue, chroma) in (0..36).flat_map(|i| {
                [None, Some(0.0), Some(0.03), Some(0.165)].map(|chroma| (i * 10, chroma))
            }) {
                for strength in [0, 100, 160] {
                    for glow in [0, 40, 100] {
                        let look = Look {
                            mode,
                            ink,
                            colours: match chroma {
                                None => Colours::Own,
                                Some(_) => Colours::Song,
                            },
                            hue,
                            strength,
                            glow,
                            ..Look::default()
                        };
                        let song = match chroma {
                            Some(0.0) => Tones::white(),
                            _ => Tones::one(f32::from(hue) / 360.0, chroma.unwrap_or(0.0)),
                        };
                        let p = song.palette(&look);
                        let t = Theme::from(p);
                        let at = format!(
                            "{mode:?} {ink:?}, hue {hue}, {chroma:?}, strength {strength}, glow {glow}"
                        );
                        for back in p.lights.into_iter().chain([p.ground]) {
                            for text in [t.text, t.muted, t.fault] {
                                let ratio = contrast(text, back);
                                assert!(ratio >= 4.5, "{ratio:.2} at {at}");
                            }
                        }
                        for text in [t.text, t.muted] {
                            assert!(contrast(text, t.sheet) >= 7.0, "tips at {at}");
                        }
                        let button = contrast(t.on_signal, t.signal);
                        assert!(button >= 4.5, "{button:.2} on buttons at {at}");
                        // Icons that are on, and the marks of sliders.
                        for lit in [t.signal, t.second] {
                            let lit = contrast(lit, p.ground);
                            assert!(lit >= 3.0, "{lit:.2} for the accent at {at}");
                        }
                    }
                }
            }
        }
    }
}
