//! Preferences kept between runs. Never put tokens or keys here.

use std::{
    fs,
    io::{self, Write},
    path::{Path, PathBuf},
    time::{SystemTime, UNIX_EPOCH},
};

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Whether the welcome was seen to its end.
    pub welcomed: bool,
    pub soloist: Option<PathBuf>,
    /// Where the user's own music is.
    pub music: Vec<PathBuf>,
    /// Whether Spotify's own app does the playing, as for accounts without Premium.
    pub through_app: bool,
    /// Whether Spotify's own small web player does it.
    pub small_player: bool,
    /// Whether the user has signed in to Spotify for that player.
    pub signed_in: bool,
    /// Whether Soloist was signed in before. It then does so again by itself.
    pub linked: bool,
    pub look: Look,
    pub saved_looks: Vec<SavedLook>,
    pub sound: Sound,
    pub habits: Habits,
    pub window: Option<Spot>,
    pub last: Option<Last>,
}

macro_rules! choices {
    ($($(#[$note:meta])* $name:ident { $first:ident $(, $rest:ident)* $(,)? })*) => {$(
        $(#[$note])*
        #[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
        #[serde(rename_all = "snake_case")]
        pub enum $name { #[default] $first $(, $rest)* }
    )*};
}

choices! {
    /// Where the colours come from.
    Colours { Song, Own }
    Mode { Dark, Light }
    /// What panels are made of. Bare leaves only their contents.
    Surface { Glass, Solid, Bare }
    Shadow { Soft, None, Hard }
    /// Slim rows have one line, and the others two.
    Rows { Normal, Slim, Compact, Roomy }
    /// Where the play controls are. Floating lies over the open page.
    Player { Docked, Floating, Top }
    Titles { Normal, Large, Small }
    /// Whether text has a little of the accent colour in it.
    Ink { Plain, Tinted }
    /// Which colours go with the strongest one of a cover: the others that are on it,
    /// none, the opposite one, or some from all around the wheel.
    Blend { Cover, Single, Contrast, Prism }
    /// The ready-made look that this one started from.
    Skin {
        Kelp, Drift, Paper, Ledger, Poster, Black, Terminal, Aurora, Sunset, Ocean, Nebula,
        Vapor, Ember, Midnight, Meadow, Sakura, Arcade, Mono, Halo, Prism, Duet, Velvet, Neon,
        Cassette, Bloom, Turntable, Mixtape, Snapshot, Outrun, Observatory, Sunburst, Tide,
        Halftone,
    }
    /// Where the now-playing card is.
    Card { Right, Left, Hidden }
    /// How the cover is shown on that card: by itself, with a turning record behind it, in
    /// a frame like a photo's, or above a tape. The cover itself always stays whole.
    Stand { Plain, Record, Frame, Tape }
    /// What is drawn behind the panels, on top of the light.
    Backdrop { Light, Stars, Horizon, Rays, Waves, Dots }
    /// How the place in the song is shown.
    Line { Bar, Wave, Blocks, Thin }
    /// What the list of playlists shows.
    Rail { Names, Covers }
    /// Calm keeps the fades but stops the drifting light.
    Movement { Full, Calm, Off }
    /// The most constant motion is drawn at.
    Frames { UpTo120, UpTo60, Screen }
    Font { Sofia, Segoe, Bahnschrift, Verdana, Georgia, Consolas }
    /// How Soloist evens out the loudness of songs. Off leaves each as it was made.
    Loudness { Normal, Quiet, Loud, Off }
    /// How finely Soloist streams. The first one is whatever Spotify chooses.
    Quality { Spotifys, High, VeryHigh, Lossless }
    OnClose { Quit, Minimise }
}

impl Skin {
    /// In the order they are offered: those that are built differently, those in the
    /// colours of the song, those with colours of their own, and the light ones.
    pub const ALL: [Skin; 33] = [
        Skin::Turntable,
        Skin::Observatory,
        Skin::Outrun,
        Skin::Tide,
        Skin::Sunburst,
        Skin::Snapshot,
        Skin::Mixtape,
        Skin::Halftone,
        Skin::Kelp,
        Skin::Halo,
        Skin::Prism,
        Skin::Duet,
        Skin::Drift,
        Skin::Velvet,
        Skin::Neon,
        Skin::Cassette,
        Skin::Poster,
        Skin::Ledger,
        Skin::Black,
        Skin::Aurora,
        Skin::Sunset,
        Skin::Ocean,
        Skin::Nebula,
        Skin::Vapor,
        Skin::Ember,
        Skin::Midnight,
        Skin::Arcade,
        Skin::Mono,
        Skin::Terminal,
        Skin::Bloom,
        Skin::Paper,
        Skin::Meadow,
        Skin::Sakura,
    ];
}

/// How the app looks. This is also what "Copy this look" shares, so nothing in
/// it may be private. Percentages are of the design's own value.
/// Ready-made sounds, in decibels at 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k and 16k hertz.
pub const CURVES: [(&str, [i8; BANDS]); 16] = [
    ("Flat", [0; BANDS]),
    // Raising 125 and 250 Hz as well muffles voices, so these stay below that and
    // give the voices a little back.
    ("Bass boost", [6, 5, 2, -1, -1, 0, 1, 2, 2, 1]),
    ("Extra bass", [10, 9, 4, -1, -2, 0, 2, 3, 3, 2]),
    ("Less bass", [-6, -5, -4, -2, 0, 0, 0, 0, 0, 0]),
    ("Treble boost", [0, 0, 0, 0, 0, 1, 2, 4, 5, 6]),
    ("Vocals", [-3, -2, -1, 1, 3, 4, 4, 2, 0, -1]),
    ("Pop", [-1, 0, 2, 3, 4, 3, 1, 0, -1, -1]),
    ("Rock", [5, 4, 3, 1, -1, -1, 1, 3, 4, 4]),
    ("Hip-hop", [6, 5, 2, 3, -1, -1, 1, 0, 2, 3]),
    ("Electronic", [5, 4, 1, 0, -2, 2, 1, 1, 4, 5]),
    ("Phonk", [9, 8, 4, 0, -2, -1, 2, 3, 4, 3]),
    ("Acoustic", [4, 4, 3, 1, 1, 1, 3, 3, 3, 2]),
    ("Jazz", [3, 2, 1, 2, -1, -1, 0, 1, 2, 3]),
    ("Classical", [4, 3, 2, 1, -1, -1, 0, 2, 3, 4]),
    ("Late night", [-4, -2, 0, 1, 2, 2, 2, 1, 0, -1]),
    ("Small speakers", [-6, 2, 4, 3, 1, 0, 1, 2, 3, 2]),
];

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Look {
    pub skin: Skin,
    pub mode: Mode,
    pub colours: Colours,
    /// Used with `Colours::Song`.
    pub blend: Blend,
    /// Degrees around the colour wheel, used with `Colours::Own`.
    pub hue: u16,
    /// How many degrees apart the look's own colours are.
    pub spread: u16,
    pub strength: u16,
    /// How bright the light is, up to the most that text can still be read on.
    pub glow: u16,
    pub surface: Surface,
    pub blur: u16,
    /// How much of the light the panels hold back.
    pub tint: u16,
    pub corners: u16,
    /// The width of the lines around panels, in tenths of a pixel.
    pub border: u16,
    pub shadow: Shadow,
    /// The space between panels, in pixels.
    pub gap: u16,
    pub size: u16,
    pub rows: Rows,
    /// Whether songs in lists have their covers.
    pub row_covers: bool,
    /// Whether thin lines separate the songs.
    pub row_lines: bool,
    pub album_column: bool,
    pub added_column: bool,
    pub font: Font,
    pub title_font: Font,
    pub titles: Titles,
    pub ink: Ink,
    pub player: Player,
    pub card: Card,
    /// Whether that card is wide, with a larger cover.
    pub big_card: bool,
    pub stand: Stand,
    pub line: Line,
    pub backdrop: Backdrop,
    pub rail: Rail,
    pub up_next: bool,
    pub movement: Movement,
    pub frames: Frames,
    /// Whether the light also drifts while nothing plays.
    pub always_drift: bool,
}

impl Default for Look {
    fn default() -> Self {
        Self {
            skin: Skin::Kelp,
            mode: Mode::Dark,
            colours: Colours::Song,
            blend: Blend::Cover,
            hue: 170,
            spread: 29,
            strength: 100,
            glow: 100,
            surface: Surface::Glass,
            blur: 100,
            tint: 40,
            corners: 70,
            border: 10,
            shadow: Shadow::Soft,
            gap: 12,
            size: 100,
            rows: Rows::Normal,
            row_covers: true,
            row_lines: false,
            album_column: true,
            added_column: true,
            font: Font::Sofia,
            title_font: Font::Sofia,
            titles: Titles::Normal,
            ink: Ink::Plain,
            player: Player::Docked,
            card: Card::Right,
            big_card: false,
            stand: Stand::Plain,
            line: Line::Bar,
            backdrop: Backdrop::Light,
            rail: Rail::Names,
            up_next: true,
            movement: Movement::Full,
            frames: Frames::UpTo120,
            always_drift: false,
        }
    }
}

impl Look {
    /// The ready-made looks. Each changes the whole app, not only its colours.
    pub fn of(skin: Skin) -> Self {
        let plain = Self {
            skin,
            ..Self::default()
        };
        match skin {
            Skin::Kelp => plain,
            // Aurora's shape, in the colours of the song.
            Skin::Halo => Self {
                strength: 135,
                blur: 140,
                tint: 14,
                corners: 140,
                gap: 18,
                titles: Titles::Large,
                player: Player::Floating,
                rail: Rail::Covers,
                always_drift: true,
                ..plain
            },
            Skin::Prism => Self {
                blend: Blend::Prism,
                strength: 145,
                blur: 100,
                tint: 20,
                corners: 90,
                gap: 14,
                titles: Titles::Large,
                always_drift: true,
                ..plain
            },
            Skin::Duet => Self {
                blend: Blend::Contrast,
                strength: 130,
                blur: 120,
                tint: 32,
                corners: 60,
                gap: 12,
                title_font: Font::Bahnschrift,
                card: Card::Left,
                ..plain
            },
            Skin::Velvet => Self {
                blend: Blend::Single,
                strength: 90,
                glow: 55,
                surface: Surface::Solid,
                blur: 0,
                tint: 50,
                corners: 110,
                border: 0,
                gap: 14,
                rows: Rows::Roomy,
                title_font: Font::Georgia,
                titles: Titles::Large,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Neon => Self {
                blend: Blend::Contrast,
                strength: 160,
                glow: 12,
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                corners: 45,
                border: 20,
                gap: 12,
                rows: Rows::Compact,
                font: Font::Bahnschrift,
                title_font: Font::Bahnschrift,
                ink: Ink::Tinted,
                player: Player::Top,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Cassette => Self {
                blend: Blend::Single,
                strength: 120,
                glow: 75,
                surface: Surface::Solid,
                shadow: Shadow::Hard,
                blur: 0,
                tint: 30,
                corners: 45,
                border: 20,
                gap: 14,
                rows: Rows::Compact,
                font: Font::Verdana,
                title_font: Font::Verdana,
                titles: Titles::Small,
                rail: Rail::Covers,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Bloom => Self {
                mode: Mode::Light,
                strength: 135,
                glow: 90,
                blur: 130,
                corners: 120,
                gap: 16,
                titles: Titles::Large,
                always_drift: true,
                ..plain
            },
            Skin::Drift => Self {
                corners: 100,
                tint: 30,
                gap: 16,
                player: Player::Floating,
                card: Card::Left,
                rail: Rail::Covers,
                titles: Titles::Large,
                ..plain
            },
            Skin::Paper => Self {
                mode: Mode::Light,
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                corners: 10,
                border: 0,
                gap: 20,
                strength: 70,
                glow: 40,
                row_lines: true,
                font: Font::Georgia,
                title_font: Font::Georgia,
                titles: Titles::Large,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Ledger => Self {
                surface: Surface::Solid,
                shadow: Shadow::None,
                blur: 0,
                tint: 70,
                strength: 35,
                glow: 45,
                corners: 0,
                gap: 1,
                rows: Rows::Slim,
                row_covers: false,
                row_lines: true,
                font: Font::Segoe,
                title_font: Font::Segoe,
                titles: Titles::Small,
                player: Player::Top,
                card: Card::Hidden,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Poster => Self {
                surface: Surface::Solid,
                shadow: Shadow::Hard,
                blur: 0,
                tint: 0,
                strength: 150,
                corners: 25,
                border: 30,
                gap: 18,
                rows: Rows::Roomy,
                font: Font::Bahnschrift,
                title_font: Font::Bahnschrift,
                titles: Titles::Large,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Black => Self {
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                glow: 0,
                corners: 40,
                border: 0,
                gap: 20,
                font: Font::Segoe,
                title_font: Font::Bahnschrift,
                titles: Titles::Large,
                card: Card::Hidden,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Terminal => Self {
                colours: Colours::Own,
                hue: 40,
                strength: 100,
                glow: 0,
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                corners: 0,
                border: 10,
                gap: 8,
                rows: Rows::Slim,
                row_covers: false,
                font: Font::Consolas,
                title_font: Font::Consolas,
                titles: Titles::Small,
                ink: Ink::Tinted,
                card: Card::Hidden,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Aurora => Self {
                colours: Colours::Own,
                hue: 160,
                strength: 140,
                blur: 130,
                tint: 15,
                corners: 130,
                gap: 20,
                rows: Rows::Roomy,
                titles: Titles::Large,
                player: Player::Top,
                card: Card::Hidden,
                rail: Rail::Covers,
                always_drift: true,
                ..plain
            },
            Skin::Sunset => Self {
                colours: Colours::Own,
                hue: 12,
                spread: 38,
                strength: 150,
                blur: 120,
                tint: 22,
                corners: 110,
                gap: 14,
                titles: Titles::Large,
                always_drift: true,
                ..plain
            },
            Skin::Ocean => Self {
                colours: Colours::Own,
                hue: 205,
                spread: 26,
                strength: 120,
                glow: 90,
                blur: 150,
                tint: 28,
                corners: 90,
                rows: Rows::Compact,
                font: Font::Segoe,
                title_font: Font::Segoe,
                card: Card::Left,
                always_drift: true,
                ..plain
            },
            Skin::Nebula => Self {
                colours: Colours::Own,
                hue: 268,
                spread: 46,
                strength: 145,
                blur: 110,
                tint: 18,
                corners: 140,
                gap: 18,
                titles: Titles::Large,
                player: Player::Floating,
                rail: Rail::Covers,
                always_drift: true,
                ..plain
            },
            Skin::Vapor => Self {
                colours: Colours::Own,
                hue: 305,
                spread: 60,
                strength: 160,
                blur: 70,
                tint: 45,
                corners: 15,
                border: 20,
                gap: 18,
                font: Font::Bahnschrift,
                title_font: Font::Bahnschrift,
                titles: Titles::Large,
                ink: Ink::Tinted,
                ..plain
            },
            Skin::Ember => Self {
                colours: Colours::Own,
                hue: 8,
                spread: 18,
                strength: 150,
                glow: 60,
                surface: Surface::Solid,
                blur: 0,
                tint: 55,
                corners: 60,
                gap: 10,
                rows: Rows::Compact,
                title_font: Font::Bahnschrift,
                player: Player::Top,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Midnight => Self {
                colours: Colours::Own,
                hue: 228,
                spread: 14,
                strength: 75,
                glow: 45,
                surface: Surface::Solid,
                blur: 0,
                tint: 60,
                corners: 80,
                gap: 10,
                font: Font::Segoe,
                title_font: Font::Segoe,
                rail: Rail::Covers,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Arcade => Self {
                colours: Colours::Own,
                hue: 275,
                spread: 90,
                strength: 160,
                glow: 70,
                surface: Surface::Solid,
                blur: 0,
                tint: 20,
                corners: 0,
                border: 30,
                shadow: Shadow::Hard,
                gap: 16,
                rows: Rows::Compact,
                font: Font::Consolas,
                title_font: Font::Consolas,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Mono => Self {
                colours: Colours::Own,
                hue: 0,
                spread: 0,
                strength: 0,
                glow: 55,
                tint: 45,
                corners: 50,
                font: Font::Segoe,
                title_font: Font::Segoe,
                card: Card::Hidden,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Meadow => Self {
                mode: Mode::Light,
                colours: Colours::Own,
                hue: 110,
                spread: 40,
                strength: 120,
                glow: 75,
                corners: 120,
                gap: 16,
                font: Font::Verdana,
                title_font: Font::Verdana,
                titles: Titles::Small,
                player: Player::Floating,
                ..plain
            },
            Skin::Sakura => Self {
                mode: Mode::Light,
                colours: Colours::Own,
                hue: 342,
                spread: 26,
                strength: 130,
                glow: 80,
                blur: 120,
                corners: 150,
                gap: 16,
                rows: Rows::Roomy,
                title_font: Font::Georgia,
                titles: Titles::Large,
                card: Card::Left,
                always_drift: true,
                ..plain
            },
            // The ones that are built differently, not only coloured differently.
            Skin::Turntable => Self {
                blend: Blend::Single,
                strength: 85,
                glow: 70,
                surface: Surface::Solid,
                blur: 0,
                tint: 35,
                corners: 60,
                gap: 14,
                title_font: Font::Georgia,
                titles: Titles::Large,
                card: Card::Left,
                big_card: true,
                stand: Stand::Record,
                line: Line::Wave,
                rail: Rail::Covers,
                ..plain
            },
            Skin::Mixtape => Self {
                mode: Mode::Light,
                colours: Colours::Own,
                hue: 22,
                spread: 70,
                strength: 130,
                glow: 65,
                surface: Surface::Solid,
                shadow: Shadow::Hard,
                blur: 0,
                corners: 40,
                border: 20,
                gap: 16,
                rows: Rows::Compact,
                font: Font::Verdana,
                title_font: Font::Verdana,
                titles: Titles::Small,
                stand: Stand::Tape,
                line: Line::Blocks,
                ..plain
            },
            Skin::Snapshot => Self {
                mode: Mode::Light,
                strength: 90,
                glow: 70,
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                corners: 30,
                border: 0,
                gap: 22,
                rows: Rows::Roomy,
                font: Font::Georgia,
                title_font: Font::Georgia,
                titles: Titles::Large,
                card: Card::Left,
                big_card: true,
                stand: Stand::Frame,
                line: Line::Thin,
                backdrop: Backdrop::Dots,
                player: Player::Floating,
                rail: Rail::Covers,
                movement: Movement::Calm,
                ..plain
            },
            Skin::Outrun => Self {
                colours: Colours::Own,
                hue: 318,
                spread: 80,
                strength: 160,
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                corners: 10,
                border: 10,
                gap: 16,
                rows: Rows::Compact,
                font: Font::Bahnschrift,
                title_font: Font::Bahnschrift,
                titles: Titles::Large,
                ink: Ink::Tinted,
                player: Player::Top,
                line: Line::Wave,
                backdrop: Backdrop::Horizon,
                always_drift: true,
                ..plain
            },
            Skin::Observatory => Self {
                colours: Colours::Own,
                hue: 226,
                spread: 34,
                strength: 90,
                glow: 45,
                surface: Surface::Bare,
                shadow: Shadow::None,
                blur: 0,
                corners: 90,
                border: 0,
                gap: 22,
                font: Font::Segoe,
                title_font: Font::Segoe,
                titles: Titles::Large,
                player: Player::Floating,
                big_card: true,
                stand: Stand::Record,
                line: Line::Thin,
                backdrop: Backdrop::Stars,
                rail: Rail::Covers,
                always_drift: true,
                ..plain
            },
            Skin::Sunburst => Self {
                blend: Blend::Contrast,
                strength: 145,
                surface: Surface::Solid,
                blur: 0,
                tint: 25,
                corners: 100,
                gap: 26,
                rows: Rows::Roomy,
                title_font: Font::Bahnschrift,
                titles: Titles::Large,
                player: Player::Floating,
                rail: Rail::Covers,
                big_card: true,
                line: Line::Blocks,
                backdrop: Backdrop::Rays,
                always_drift: true,
                ..plain
            },
            Skin::Tide => Self {
                colours: Colours::Own,
                hue: 188,
                spread: 34,
                strength: 135,
                blur: 25,
                tint: 18,
                corners: 120,
                gap: 18,
                font: Font::Segoe,
                title_font: Font::Segoe,
                titles: Titles::Large,
                card: Card::Left,
                line: Line::Wave,
                backdrop: Backdrop::Waves,
                always_drift: true,
                ..plain
            },
            Skin::Halftone => Self {
                mode: Mode::Light,
                colours: Colours::Own,
                hue: 352,
                spread: 60,
                strength: 160,
                glow: 90,
                surface: Surface::Solid,
                shadow: Shadow::Hard,
                blur: 0,
                corners: 0,
                border: 40,
                gap: 24,
                rows: Rows::Roomy,
                row_lines: true,
                font: Font::Bahnschrift,
                title_font: Font::Bahnschrift,
                titles: Titles::Large,
                player: Player::Top,
                stand: Stand::Frame,
                line: Line::Blocks,
                backdrop: Backdrop::Dots,
                movement: Movement::Calm,
                ..plain
            },
        }
    }

    /// Takes a ready-made look whole, but keeps what is about the user's eyes
    /// and PC: the size of everything and how much may move.
    pub fn wear(&mut self, skin: Skin) {
        let kept = self.clone();
        *self = Self::of(skin);
        self.size = kept.size;
        self.frames = kept.frames;
        if kept.movement == Movement::Off {
            self.movement = Movement::Off;
        }
    }

    /// Whether it differs from the usual one in what is drawn, not only in how.
    pub fn is_built_differently(&self) -> bool {
        self.stand != Stand::Plain || self.backdrop != Backdrop::Light || self.line != Line::Bar
    }

    /// Whether anything was changed since this look was put on.
    pub fn is_changed(&self) -> bool {
        let mut fresh = self.clone();
        fresh.wear(self.skin);
        fresh != *self
    }
}
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SavedLook {
    pub name: String,
    pub look: Look,
}

const LOOK_MARK: &str = "kelpline-look:";

impl Look {
    /// Keeps numbers from a shared look or an edited file within reason.
    fn tidy(mut self) -> Self {
        self.hue %= 360;
        self.spread = self.spread.min(90);
        self.strength = self.strength.min(160);
        self.glow = self.glow.min(100);
        self.blur = self.blur.min(150);
        self.tint = self.tint.min(100);
        self.corners = self.corners.min(150);
        self.border = self.border.min(40);
        self.gap = self.gap.min(28);
        self.size = self.size.clamp(80, 140);
        self
    }

    pub fn to_text(&self) -> String {
        let json = serde_json::to_string(self).unwrap_or_default();
        format!("{LOOK_MARK}{json}")
    }

    pub fn from_text(text: &str) -> Option<Self> {
        let json = text.trim().strip_prefix(LOOK_MARK)?;
        serde_json::from_str::<Self>(json).ok().map(Self::tidy)
    }
}

/// The number of bands in the equaliser. See kelp-sound for their pitches.
pub const BANDS: usize = kelp_sound::BANDS.len();

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Output {
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Sound {
    pub loudness: Loudness,
    /// `None` until it is chosen here, so that what is set elsewhere stays.
    pub quality: Option<Quality>,
    /// `None` follows whatever Windows uses.
    pub output: Option<Output>,
    pub exclusive: bool,
    /// The volume to start with, as it last was.
    pub volume: Option<u8>,
    /// How far past 100% the volume may go. 100 means no boost.
    pub most: u16,
    /// The boost in use, from 100 to `most`.
    pub boost: u16,
    /// Whether going past 100% was offered already, once that was possible.
    pub offered: bool,
    pub equaliser: bool,
    /// In decibels, lowest pitch first.
    pub bands: [i8; BANDS],
    /// How much one key press or wheel step changes the volume.
    pub step: u16,
}

impl Default for Sound {
    fn default() -> Self {
        Self {
            loudness: Loudness::Normal,
            quality: None,
            output: None,
            exclusive: false,
            volume: None,
            most: 100,
            boost: 100,
            offered: false,
            equaliser: false,
            bands: [0; BANDS],
            step: 5,
        }
    }
}

impl Sound {
    fn tidy(mut self) -> Self {
        self.most = self.most.clamp(100, kelp_sound::MOST_PERCENT);
        self.boost = self.boost.clamp(100, self.most);
        self.step = self.step.clamp(1, 20);
        for band in &mut self.bands {
            *band = (*band).clamp(-12, 12);
        }
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Blocked {
    /// A song or an artist.
    pub uri: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Habits {
    pub on_close: OnClose,
    pub media_keys: bool,
    pub double_click: bool,
    pub skip_explicit: bool,
    pub blocked: Vec<Blocked>,
    /// How much earlier lyrics are shown, in milliseconds.
    pub words_early_ms: i32,
}

impl Default for Habits {
    fn default() -> Self {
        Self {
            on_close: OnClose::Quit,
            media_keys: true,
            double_click: false,
            skip_explicit: false,
            blocked: Vec::new(),
            words_early_ms: 0,
        }
    }
}

/// Where the window was, in logical pixels.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct Spot {
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
    pub maximised: bool,
}

/// What was playing, so the play button can pick it up again.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Last {
    pub context: Option<String>,
    pub track: String,
    pub name: String,
    pub position_ms: u64,
}

fn file() -> Option<PathBuf> {
    std::env::var_os("LOCALAPPDATA")
        .map(|dir| Path::new(&dir).join("Kelpline").join("settings.json"))
}

impl Settings {
    pub fn load() -> Self {
        file().map(|f| Self::load_from(&f)).unwrap_or_default()
    }

    pub fn save(&self) -> io::Result<()> {
        let file = file().ok_or_else(|| io::Error::other("no local data folder"))?;
        self.save_to(&file)
    }

    /// A missing file means defaults. A damaged one is set aside, not deleted.
    fn load_from(file: &Path) -> Self {
        let Ok(text) = fs::read_to_string(file) else {
            return Self::default();
        };
        let read = serde_json::from_str::<Self>(&text).unwrap_or_else(|_| {
            let _ = fs::rename(file, file.with_extension("damaged.json"));
            Self::default()
        });
        Self {
            look: read.look.tidy(),
            saved_looks: (read.saved_looks.into_iter())
                .map(|s| SavedLook {
                    look: s.look.tidy(),
                    ..s
                })
                .collect(),
            sound: read.sound.tidy(),
            ..read
        }
    }

    /// Writes beside the old file and swaps it in, so a crash can't leave half.
    fn save_to(&self, file: &Path) -> io::Result<()> {
        if let Some(dir) = file.parent() {
            fs::create_dir_all(dir)?;
        }
        let new = file.with_extension("new.json");
        fs::write(&new, serde_json::to_vec_pretty(self)?)?;
        fs::rename(new, file)
    }
}

/// The most that the log of problems grows to before it starts over.
const MOST_LOG: u64 = 64 * 1024;

/// A file of Kelpline's own beside its settings.
pub fn beside_settings(name: &str) -> Option<PathBuf> {
    file().map(|f| f.with_file_name(name))
}

/// Notes a problem with playing in `problems.log`, beside the settings. It only
/// ever gets the texts of errors, and no keys, names or addresses.
pub fn jot(problem: &str) {
    let Some(log) = file().map(|f| f.with_file_name("problems.log")) else {
        return;
    };
    if fs::metadata(&log).is_ok_and(|m| m.len() > MOST_LOG) {
        let _ = fs::rename(&log, log.with_extension("old.log"));
    }
    let seconds = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs());
    let line = fs::File::options().create(true).append(true).open(log);
    if let Ok(mut line) = line {
        let _ = writeln!(line, "{seconds} {problem}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_survive_a_restart_and_a_damaged_file() {
        let dir = std::env::temp_dir().join(format!("kelp-settings-{}", std::process::id()));
        let file = dir.join("settings.json");
        assert_eq!(Settings::load_from(&file), Settings::default());

        let mut saved = Settings {
            soloist: Some("C:\\soloist.exe".into()),
            ..Settings::default()
        };
        saved.look.rows = Rows::Compact;
        saved.sound.bands[2] = -4;
        saved.save_to(&file).unwrap();
        saved.save_to(&file).unwrap();
        assert_eq!(Settings::load_from(&file), saved);

        fs::write(&file, "{ half").unwrap();
        assert_eq!(Settings::load_from(&file), Settings::default());
        assert!(dir.join("settings.damaged.json").exists());

        // What the first version wrote, and numbers someone typed in by hand.
        fs::write(&file, r#"{"soloist":"C:\\s.exe"}"#).unwrap();
        let old = Settings::load_from(&file);
        assert_eq!(old.look, Look::default());
        assert!(old.soloist.is_some());
        fs::write(
            &file,
            r#"{"look":{"size":9000},"sound":{"most":150,"boost":999}}"#,
        )
        .unwrap();
        let odd = Settings::load_from(&file);
        assert_eq!((odd.look.size, odd.sound.boost), (140, 150));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn a_look_can_be_shared_as_text() {
        let look = Look {
            hue: 300,
            card: Card::Left,
            ..Look::default()
        };
        let text = look.to_text();
        assert_eq!(Look::from_text(&format!("  {text}\n")), Some(look));
        assert_eq!(Look::from_text(&text[LOOK_MARK.len()..]), None);
        assert_eq!(
            Look::from_text("kelpline-look:{\"rows\":\"sideways\"}"),
            None
        );
    }

    #[test]
    fn every_ready_made_look_is_offered_once_and_is_its_own() {
        for (i, skin) in Skin::ALL.into_iter().enumerate() {
            let look = Look::of(skin);
            assert_eq!(look.clone().tidy(), look, "{skin:?} is out of range");
            for other in &Skin::ALL[i + 1..] {
                assert_ne!(skin, *other);
                let same = Look {
                    skin,
                    ..Look::of(*other)
                };
                assert_ne!(same, look, "{skin:?} looks like {other:?}");
            }
        }
        let last = Skin::ALL.into_iter().map(|s| s as usize).max();
        assert_eq!(last, Some(Skin::ALL.len() - 1), "one is missing");
    }

    #[test]
    fn a_ready_made_look_changes_everything_but_size_and_comfort() {
        let mut mine = Look {
            size: 120,
            movement: Movement::Off,
            ..Look::default()
        };
        mine.wear(Skin::Ledger);
        assert_eq!((mine.player, mine.rows), (Player::Top, Rows::Slim));
        assert_eq!((mine.size, mine.movement), (120, Movement::Off));
        assert!(!mine.is_changed());
        mine.corners = 90;
        assert!(mine.is_changed());
        mine.wear(Skin::Ledger);
        assert!(!mine.is_changed());
    }
}
