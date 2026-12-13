//! Vibe DJ planning: which song comes next, where the current one is mixed out, where the next
//! one comes in, how (style, length, tempo match), and routes to a requested target song.
//! Pure functions over [`Analysis`] results.

use super::analysis::{Analysis, PhraseKind};
use crate::catalog::mix::{Cue, Cues, Vocals};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::sync::Arc;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Style {
    Crossfade,
    BassSwap,
    FilterSweep,
    EchoOut,
    Cut,
}

impl Style {
    #[cfg(test)]
    pub(crate) const ALL: [Style; 5] = [Style::BassSwap, Style::Crossfade, Style::FilterSweep, Style::EchoOut, Style::Cut];
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", tag = "kind")]
pub(crate) enum Length {
    /// Play songs out, mixing in their outros.
    Full,
    /// Play a share of every song (25–50 % by default) and mix at a phrase in that window.
    Club { min: f32, max: f32 },
    /// About 30–60 s of each song.
    Quick,
}

/// The kind of event the set plays for: which songs suit it (see [`event_fit`]).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Event {
    /// No preference.
    #[default]
    Any,
    /// The opening hour: mid-tempo, easy grooves.
    WarmUp,
    /// Peak time on a dance floor: four on the floor, 120–130.
    Club,
    /// Big-room festival: fast, hard and bright.
    Festival,
    /// A house party: upbeat and busy, any style.
    Party,
    /// A hip-hop night: rap over half-time and boom-bap beats.
    HipHop,
    /// A workout: fast, driving, busy.
    Workout,
    /// Late night / after-hours: deep, steady, few vocals.
    LateNight,
    /// Hanging out: mid-tempo, smooth.
    Casual,
    /// Lounge / chill: slower and soft.
    Lounge,
    /// Dinner or background: soft, gentle, few vocals.
    Background,
    /// Focus / study: mostly instrumental, calm.
    Focus,
}

impl Event {
    pub(crate) const ALL: [Event; 11] = [
        Event::WarmUp,
        Event::Club,
        Event::Festival,
        Event::Party,
        Event::HipHop,
        Event::Workout,
        Event::LateNight,
        Event::Casual,
        Event::Lounge,
        Event::Background,
        Event::Focus,
    ];

    /// As in "suits a … set".
    fn label(self) -> &'static str {
        match self {
            Event::Any => "",
            Event::WarmUp => "warm-up",
            Event::Club => "club",
            Event::Festival => "festival",
            Event::Party => "party",
            Event::HipHop => "hip-hop",
            Event::Workout => "workout",
            Event::LateNight => "late-night",
            Event::Casual => "casual",
            Event::Lounge => "lounge",
            Event::Background => "dinner",
            Event::Focus => "focus",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum EnergyArc {
    /// Stay near the energy of the song playing.
    Steady,
    /// Rise through the session.
    Build,
    /// Warm up, peak at 60 % of the session, cool down.
    Journey,
    /// Keep it high.
    Peak,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct Prefs {
    pub length: Length,
    pub harmonic: bool,
    pub key_lock: bool,
    pub styles: Vec<Style>,
    pub energy_arc: EnergyArc,
    /// The event the set plays for: songs that suit it are preferred.
    pub event: Event,
    pub session_minutes: u32,
    pub no_repeat: usize,
    /// Smallest beat-matched tempo change allowed (a ratio, 0.08 = ±8 %).
    pub max_tempo_shift: f32,
    /// Effects the mixes may lead in with.
    pub fx: Vec<OutFx>,
    /// Analyze the songs that could follow the next one while it's still ahead, and avoid picking
    /// a song with nothing to mix into.
    pub plan_ahead: bool,
    /// Planning only: the mix-out window runs on toward the song's end (a better mix found by
    /// letting the playing song go on).
    #[serde(skip)]
    pub stretch: bool,
}

impl Default for Prefs {
    fn default() -> Self {
        Self {
            length: Length::Club { min: 0.25, max: 0.5 },
            harmonic: true,
            // Pitch follows tempo (like a turntable): both songs glide to meet, no WSOLA artifacts.
            key_lock: false,
            // Like a DJ: blends where the tempos meet, cuts on the phrase where they don't (or where
            // both songs are at full energy).
            styles: vec![Style::BassSwap, Style::Crossfade, Style::FilterSweep, Style::EchoOut, Style::Cut],
            energy_arc: EnergyArc::Journey,
            session_minutes: 60,
            no_repeat: 50,
            max_tempo_shift: 0.08,
            fx: OutFx::ALL.to_vec(),
            plan_ahead: true,
            event: Event::Any,
            stretch: false,
        }
    }
}

#[derive(Debug, Clone)]
pub(crate) struct Candidate {
    pub uri: String,
    pub name: String,
    pub artist: String,
    pub analysis: Option<Arc<Analysis>>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Transition {
    pub style: Style,
    /// Position in the current song where the mix starts (a downbeat).
    pub mix_start_ms: f64,
    /// Length of the overlap, in the current song's time.
    pub length_ms: f64,
    pub beats: u32,
    /// Position in the next song when the mix starts (a downbeat).
    pub entry_ms: f64,
    /// Playback speed of the next song during the mix (1 = untouched).
    pub speed: f64,
    /// Speed the current song eases to before the mix (the tempos meet halfway), and over how
    /// long (in the current song's time) it eases.
    pub a_speed: f64,
    pub pre_glide_ms: f64,
    /// After the mix, the next song eases back to its own tempo over this time.
    pub settle_ms: f64,
    /// Gain applied to the next song to match loudness, eased to 0 dB by the handoff.
    pub gain_db: f32,
    /// Beat length of the current song (for echo and sweeps).
    pub beat_ms: f64,
    /// Semitones the next song is pitched by during the mix (keys meet), easing back after it.
    #[serde(default)]
    pub pitch_semitones: f32,
    /// The current song's pitch (semitones from its own) by the mix, reached over the pre-glide.
    #[serde(default)]
    pub a_pitch_semitones: f32,
    /// Whether the current song's pitch is set apart from its tempo (time-stretched).
    #[serde(default)]
    pub a_key_lock: bool,
    /// The effect leading the current song into the mix, and over how long before it.
    #[serde(default)]
    pub fx: OutFx,
    #[serde(default)]
    pub fx_ms: f64,
    /// Blends: where in it the bass changes hands (0–1, on a phrase downbeat).
    #[serde(default)]
    pub swap_at: f32,
    /// Which kind of transition the songs called for, and why (see `plan_with`): for the review log.
    #[serde(default)]
    pub why: String,
    /// A mixed playlist's transition as Spotify describes it (volume, EQ, filter, effect and loop
    /// layers): played in place of [`style`](Self::style) (see `mixer::layered`).
    #[serde(default)]
    pub layers: Option<crate::catalog::mix::Styles>,
}

/// What the outgoing song does in its last bars before a cut (the cheat sheet's FX).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum OutFx {
    /// A clean cut.
    #[default]
    None,
    /// Echo out: the last beat repeats and fades over the next song's instrumental start.
    Echo,
    /// Reverb swelling over the last two bars (a build-up's tension).
    Reverb,
    /// High-pass sweep over the last two bars (the bass and vocals thin out).
    Filter,
    /// Loop roll: the last bar's first beat repeats, then halves, then quarters.
    Loop,
    /// Riser: a bar of the playing song loops, then rolls in halves to sixteenths while it pitches
    /// up and thins out, landing on the next song's downbeat (for a lift, or notes that clash).
    Riser,
    /// Vinyl brake: the playing song slows to a stop over its last beat (a turntable's stop
    /// button), then the next song on the one: for a jump in tempo or genre, or an energy drop.
    Brake,
    /// Spinback: the record pulled back fast over the last beat, then the next song's drop.
    Spinback,
}

impl OutFx {
    pub(crate) const ALL: [OutFx; 7] = [OutFx::Filter, OutFx::Reverb, OutFx::Echo, OutFx::Loop, OutFx::Riser, OutFx::Brake, OutFx::Spinback];

    /// Turntable moves: the playing song's own audio, slowed or reversed.
    pub(crate) fn vinyl(self) -> bool {
        matches!(self, OutFx::Brake | OutFx::Spinback)
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Pick {
    pub uri: String,
    pub score: f32,
    pub transition: Transition,
    pub reasons: Vec<String>,
}

pub(crate) struct Context<'a> {
    pub current: &'a Candidate,
    pub position_ms: f64,
    pub history: &'a [String],
    pub recent_artists: &'a [String],
    /// 0–1 through the session, for the energy arc.
    pub session_progress: f32,
    /// Mix as soon as possible (route mode "As soon as possible", a skip).
    pub asap: bool,
}

/// Tempo factor to apply to `b` to reach `a`, trying double and half time; (speed, deviation).
pub(crate) fn tempo_match(a_bpm: f32, b_bpm: f32) -> (f64, f64) {
    [1.0, 2.0, 0.5]
        .iter()
        .map(|m| {
            let s = f64::from(a_bpm) / (f64::from(b_bpm) * m);
            (s, (s - 1.0).abs())
        })
        .min_by(|x, y| x.1.total_cmp(&y.1))
        .unwrap_or((1.0, 1.0))
}

/// Camelot wheel compatibility 0–1 (`shift` semitones applied to `b` first).
pub(crate) fn key_score(a: &Analysis, b: &Analysis, shift: i32) -> f32 {
    let num = |key: u8, minor: bool| -> i32 {
        let major_pc = if minor { (i32::from(key) + 3).rem_euclid(12) } else { i32::from(key) };
        (major_pc * 7).rem_euclid(12)
    };
    let (na, nb) = (num(a.key, a.minor), num(((i32::from(b.key) + shift).rem_euclid(12)) as u8, b.minor));
    let d = (na - nb).rem_euclid(12).min((nb - na).rem_euclid(12));
    let base = match (d, a.minor == b.minor) {
        (0, true) => 1.0,
        (0, false) => 0.85,
        (1, true) => 0.9,
        (1, false) => 0.6,
        (2, true) => 0.6,
        _ => 0.25,
    };
    let conf = a.key_confidence.min(b.key_confidence).max(0.3);
    1.0 - (1.0 - base) * conf
}

fn cosine(a: &[f32], b: &[f32]) -> f32 {
    let (mut n, mut x, mut y) = (0.0, 0.0, 0.0);
    for (p, q) in a.iter().zip(b) {
        n += p * q;
        x += p * p;
        y += q * q;
    }
    if x <= 0.0 || y <= 0.0 {
        return 0.5;
    }
    n / (x * y).sqrt()
}

fn groove(a: &Analysis, phrase: usize) -> Vec<f32> {
    a.groove_of(phrase).map(|g| g.iter().map(|v| f32::from(*v)).collect()).unwrap_or_default()
}

fn phrase_at_bar(a: &Analysis, bar: usize) -> usize {
    a.phrases.iter().rposition(|p| p.start_bar as usize <= bar).unwrap_or(0)
}

pub(crate) fn body_energy(a: &Analysis) -> f32 {
    let body: Vec<f32> = a
        .phrases
        .iter()
        .filter(|p| !matches!(p.kind, PhraseKind::Intro | PhraseKind::Outro))
        .map(|p| f32::from(p.intensity) / 255.0)
        .collect();
    if body.is_empty() {
        return a.intensity_between(0.0, f64::MAX);
    }
    body.iter().sum::<f32>() / body.len() as f32
}

/// How well a song suits the event (0–1; 1 for any). Tempo tells events apart best (the drums'
/// and mix's vibe sit close together across most pop and dance music), then whether the kick is
/// four on the floor, how hard and harsh it hits, how busy it is and how much is sung.
pub(crate) fn event_fit(b: &Analysis, event: Event) -> f32 {
    let v = |i: usize| b.vibe_mean.get(i).copied().unwrap_or(0.5);
    let (punch, harsh, busy) = (v(1), v(3), v(4));
    // 1 inside [lo, hi], falling to 0 `soft` outside.
    let within = |x: f32, lo: f32, hi: f32, soft: f32| (1.0 - (lo - x).max(x - hi).max(0.0) / soft).clamp(0.0, 1.0);
    let tempo = |lo: f32, hi: f32| within(b.bpm, lo, hi, 8.0);
    let at_least = |x: f32, lo: f32| within(x, lo, 1.0, 0.08);
    let at_most = |x: f32, hi: f32| within(x, 0.0, hi, 0.08);
    let body = b.phrases.iter().find(|p| matches!(p.kind, PhraseKind::Body | PhraseKind::Drop)).map_or(8, |p| p.start_bar as usize);
    let four = b.pulse_at(body).map_or(0.6, |(_, kicks)| if kicks >= 1.8 { 1.0 } else if kicks >= 0.9 { 0.6 } else { 0.3 });
    let n = b.lead.len().max(1);
    let sung = (0..n).map(|k| b.lead_at(k)).sum::<f32>() / n as f32;
    let mean = |xs: &[f32]| xs.iter().sum::<f32>() / xs.len() as f32;
    match event {
        Event::Any => 1.0,
        Event::WarmUp => mean(&[tempo(110.0, 124.0), at_most(harsh, 0.6), at_most(punch, 0.47)]),
        Event::Club => mean(&[tempo(120.0, 130.0), four, at_least(punch, 0.44)]),
        Event::Festival => mean(&[tempo(126.0, 150.0), four, at_least(harsh, 0.6), at_least(punch, 0.46)]),
        Event::Party => mean(&[tempo(95.0, 130.0), at_least(busy, 0.66), at_least(punch, 0.42)]),
        Event::HipHop => mean(&[tempo(80.0, 105.0).max(tempo(140.0, 200.0)), 1.0 - four * 0.7, within(sung, 0.3, 1.0, 0.2)]),
        Event::Workout => mean(&[tempo(120.0, 150.0), at_least(busy, 0.68), at_least(punch, 0.45)]),
        Event::LateNight => mean(&[tempo(118.0, 126.0), four, at_most(harsh, 0.55), within(sung, 0.0, 0.35, 0.2)]),
        Event::Casual => mean(&[tempo(90.0, 122.0), at_most(harsh, 0.6)]),
        Event::Lounge => mean(&[tempo(80.0, 115.0), at_most(harsh, 0.5), at_most(punch, 0.45)]),
        Event::Background => mean(&[tempo(60.0, 115.0), at_most(harsh, 0.45), at_most(punch, 0.43), within(sung, 0.0, 0.4, 0.2)]),
        Event::Focus => mean(&[within(sung, 0.0, 0.2, 0.2), at_most(harsh, 0.5), at_most(punch, 0.45)]),
    }
}

pub(crate) fn target_energy(arc: EnergyArc, progress: f32, current: f32) -> f32 {
    let p = progress.clamp(0.0, 1.0);
    match arc {
        EnergyArc::Steady => current,
        EnergyArc::Build => 0.45 + 0.5 * p,
        EnergyArc::Peak => 0.88,
        EnergyArc::Journey if p < 0.6 => 0.45 + 0.45 * p / 0.6,
        EnergyArc::Journey => 0.9 - 0.4 * (p - 0.6) / 0.4,
    }
}

/// The mix-out window in the current song, as (from, to) in ms.
fn window(a: &Analysis, prefs: &Prefs, position_ms: f64, asap: bool) -> (f64, f64) {
    let d = f64::from(a.duration_ms);
    let end = f64::from(a.audio_end_ms).min(d);
    let (from, to) = match prefs.length {
        Length::Full => (d * 0.6, end),
        Length::Club { min, max } => (d * f64::from(min.min(max)), d * f64::from(max.max(min))),
        Length::Quick => (30_000.0f64.min(d * 0.3), 60_000.0f64.min(d * 0.6)),
    };
    // Stretched: on to 80 % of the song (further, the mixes came too late).
    let to = if prefs.stretch { to.max((d * 0.8).min(end - 15_000.0)) } else { to };
    let soonest = position_ms + if asap { 6_000.0 } else { 12_000.0 };
    if asap {
        return (soonest, end);
    }
    (from.max(soonest), to.max(soonest + 1.0).min(end))
}

/// Chooses the style, mix-out point and entry point for `a` → `b`. `None` when the current song
/// has no room left for a mix.
pub(crate) fn plan(a: &Analysis, b: &Analysis, prefs: &Prefs, position_ms: f64, asap: bool) -> Option<(Transition, f32)> {
    plan_with(a, b, prefs, position_ms, asap, (None, None), (None, None))
}

/// [`plan`] knowing where each song has vocals (Spotify's vocal activity; the analysis' own lead
/// estimate where Spotify has none) and where Spotify itself would mix it in and out ([`Cues`]).
///
/// How club DJs do it (docs §6.9):
/// * Everything on the phrase: the mix starts on a phrase boundary of the playing song, the next
///   song comes in at one of its phrase starts, and the big moves (the bass swap, the cut) land on
///   a phrase downbeat.
/// * The default is the EQ blend: the next song's intro under the playing song's outro (or a
///   breakdown), its lows killed, highs then mids crossing over, the bass changing hands in one
///   beat on a phrase downbeat (when the next song's bassline arrives), then the playing song
///   leaving. 16 bars (8 when in a hurry, 32 when the grooves and keys are alike).
/// * One bass at a time and never two vocals / leads together: a blend whose overlap would put
///   leads on top of each other is dropped. Keys that clash only mildly get a filter blend (the
///   filter takes the melodic parts away).
/// * Otherwise a drop swap: a cut on the one where the playing song's section closes (after its
///   drop, into a break, or right after a momentary bass break), into the next song's drop or the
///   phrase that carries the energy on; most seamless when the drum patterns match. Tempos that
///   can't meet are echoed out. Effects only where they help (seasoning, not every mix).
/// * A bare cut is the exception: where the beats can ride together, the 4–8 bars leading up to the
///   next song's drop play under the playing song's last bars (no bass), so its build-up is heard
///   coming; on the one the bass changes hands and the playing song leaves over a few bars. With no
///   room for that (both sung), the next song is picked up on the last beat instead.
/// * The playing song eases toward the next one's tempo (and key, where they clash) before the
///   mix; past 3 % they meet in the middle, the next song coming in off its tempo and riding back.
pub(crate) fn plan_with(
    a: &Analysis,
    b: &Analysis,
    prefs: &Prefs,
    position_ms: f64,
    asap: bool,
    vocals: (Option<&Vocals>, Option<&Vocals>),
    cues: (Option<&Cues>, Option<&Cues>),
) -> Option<(Transition, f32)> {
    // The tempos where they'll meet: the playing song's around its window, the next one's over its
    // first minute and a half (tracked beats can sit off the song's overall tempo).
    let (wf, wt) = window(a, prefs, position_ms, asap);
    let (speed, dev) = tempo_match(a.local_bpm(wf, wt + 30_000.0), b.local_bpm(0.0, 90_000.0));
    let max = f64::from(prefs.max_tempo_shift);
    // A small change (up to 3 %) the playing song takes alone. A bigger one the two meet in the
    // middle: the playing song ramps half way, and the next song is already that far off its own
    // tempo (and pitch) when it comes in, then rides back to it slowly after the mix, so neither
    // move is heard. Up to twice the playing song's reach; beyond, nothing is bent.
    let matchable = dev <= 2.0 * max;
    let total = (1.0 / speed).ln();
    let a_speed = if !matchable {
        1.0
    } else if dev <= 0.03f64.min(max) {
        1.0 / speed
    } else {
        (total.signum() * (total.abs() / 2.0).min((1.0 + max).ln())).exp()
    };
    let b_speed = if matchable { speed * a_speed } else { 1.0 };
    // Pitch of the current song: with key lock its own, else following its tempo (a turntable);
    // a semitone or two more where that makes the keys meet (shifting A by s ~ B by -s). The next
    // song, when it's moved, follows its tempo the same way.
    let base = if prefs.key_lock || !matchable { 0.0 } else { 12.0 * a_speed.log2() };
    let b_pitch = if prefs.key_lock { 0.0 } else { 12.0 * b_speed.log2() };
    let score_at = |s: f64| key_score(a, b, -((s - b_pitch).round() as i32));
    let mut a_pitch = base;
    let mut keys = score_at(base);
    let mut extra = 0;
    if prefs.harmonic && keys < 0.8 && matchable {
        for e in [-1i32, 1, -2, 2] {
            let k = score_at(base + f64::from(e));
            if k >= keys + 0.15 && (base + f64::from(e)).abs() <= 2.5 {
                keys = k;
                a_pitch = base + f64::from(e);
                extra = e;
            }
        }
    }
    let a_key_lock = prefs.key_lock || extra != 0;
    let a_bars = a.bar_times_ms();
    let b_bars = b.bar_times_ms();
    if a_bars.len() < 8 || b_bars.len() < 8 {
        return None;
    }
    let a_bar_ms = (a_bars[a_bars.len() - 1] - a_bars[0]) / (a_bars.len() - 1) as f64;
    let meter = u32::from(a.meter.max(1));
    let beat_ms = a_bar_ms / f64::from(meter);
    let (from, to) = window(a, prefs, position_ms, asap);
    let adjusting = (a_speed - 1.0).abs() > 0.0005 || a_pitch.abs() > 0.05;
    // A DJ rides the pitch fader slowly: about 1 % per 4 bars (8 bars at least, 32 at most).
    let ramp_bars = |factor: f64| if asap { 4.0 } else { (factor.ln().abs() / 0.01 * 4.0).clamp(8.0, 32.0) };
    let pre_glide = if adjusting { (ramp_bars(a_speed) * a_bar_ms).clamp(4_000.0, 60_000.0) } else { 0.0 };
    let b_bars_all = b.bar_times_ms();
    let b_bar_ms = (b_bars_all[b_bars_all.len().max(2) - 1] - b_bars_all[0]) / (b_bars_all.len().max(2) - 1) as f64;
    let b_beat_ms = b_bar_ms / f64::from(b.meter.max(1));
    // The next song's ride back to its own tempo after the mix: twice as gentle (1 % per 8 bars,
    // up to 64 bars), it's the song now playing.
    let settle = if (b_speed - 1.0).abs() > 0.0005 { (2.0 * ramp_bars(b_speed) * b_bar_ms).clamp(8_000.0, 90_000.0) } else { 0.0 };
    let end = f64::from(a.audio_end_ms).min(f64::from(a.duration_ms));
    // The riser and the turntable moves came after the other effects: preferences saved before
    // them follow the loop roll and the echo.
    let fx_ok = |f: OutFx| {
        prefs.fx.contains(&f) || (f == OutFx::Riser && prefs.fx.contains(&OutFx::Loop)) || (f.vinyl() && prefs.fx.contains(&OutFx::Echo))
    };
    // Sung lines (Spotify's vocal activity): a cut shouldn't chop the playing song's line mid-word,
    // nor drop into the next song partway through one of its own. 0 clean … 1 mid-word.
    let (va, vb) = (vocals.0.filter(|v| !v.prob.is_empty()), vocals.1.filter(|v| !v.prob.is_empty()));
    let over = |x: f32| ((x - 0.35) / 0.45).clamp(0.0, 1.0);
    // Without them (offline, never fetched), the analysis' own lead activity: sung across the
    // bar line when the bars either side both carry it.
    let bar_at = |bars: &[f64], t: f64| bars.partition_point(|x| *x <= t).saturating_sub(1);
    let sung = |x: &Analysis, k: usize| 0.7 * ((x.lead_at(k.saturating_sub(1)).min(x.lead_at(k)) - 0.5) / 0.35).clamp(0.0, 1.0);
    let mid_a = |t: f64| va.map_or_else(|| sung(a, bar_at(&a_bars, t)), |v| over(v.between(t - 0.5 * beat_ms, t + 0.5 * beat_ms)));
    let mid_b = |entry: f64| vb.map_or_else(|| sung(b, bar_at(&b_bars, entry)), |v| over(v.between(entry - 0.75 * b_beat_ms, entry - 0.05 * b_beat_ms)));
    // How far apart the two rhythms are at these bars (0 the same subdivision … 1 sixteenths
    // against quarter notes, or four on the floor against one kick a bar; 0.25 unknown).
    let rhythm_gap = |a_bar: usize, b_bar: usize| match (a.pulse_at(a_bar), b.pulse_at(b_bar)) {
        (Some((ha, ka)), Some((hb, kb))) => ((ha - hb).abs() / 2.0).max((ka - kb).abs() / 2.0).min(1.0),
        _ => 0.25,
    };
    // How sparse a stretch is (few hits): where songs that don't match meet least noticeably.
    let sparse = |x: &Analysis, r: std::ops::Range<usize>| x.vibe_over(r).get(4).map_or(0.5, |busy| 1.0 - busy);
    // How well the notes meet (0–1; 0.6 unknown): bars of the playing song (as pitched) against
    // bars of the next. Pitch-class profiles correlated: the same notes agree, foreign ones clash.
    let (ca, cb) = (a.chroma_bars(), b.chroma_bars());
    let shift = a_pitch.round() as i32;
    let harmony = |ar: std::ops::Range<usize>, br: std::ops::Range<usize>| -> f32 {
        let mean = |c: &[[f32; 12]], r: std::ops::Range<usize>, rot: i32| -> Option<[f32; 12]> {
            let bars = c.get(r.start.min(c.len())..r.end.min(c.len()))?;
            (!bars.is_empty()).then(|| std::array::from_fn(|i| bars.iter().map(|b| b[(i as i32 - rot).rem_euclid(12) as usize]).sum::<f32>()))
        };
        let (Some(x), Some(y)) = (mean(&ca, ar, shift), mean(&cb, br, 0)) else { return 0.6 };
        let (mx, my) = (x.iter().sum::<f32>() / 12.0, y.iter().sum::<f32>() / 12.0);
        let (mut num, mut dx, mut dy) = (0.0, 0.0, 0.0);
        for i in 0..12 {
            num += (x[i] - mx) * (y[i] - my);
            dx += (x[i] - mx).powi(2);
            dy += (y[i] - my).powi(2);
        }
        if dx < 1e-9 || dy < 1e-9 { 0.6 } else { (num / (dx * dy).sqrt() + 1.0) / 2.0 }
    };
    // How alike the instruments are where the songs meet (0.75 unknown).
    let texture = |ar: std::ops::Range<usize>, br: std::ops::Range<usize>| {
        let v = |x: &Analysis, r| x.texture_over(r).map_or_else(Vec::new, |t| t.to_vec());
        super::analysis::texture_similarity(&v(a, ar), &v(b, br))
    };
    // How the songs feel where they meet (loudness, kick, hats, harshness, busyness): a quiet groove
    // slammed into a hard one changes the room even when the notes and instruments agree.
    let meet = |ar: std::ops::Range<usize>, br: std::ops::Range<usize>, lift: bool| {
        super::analysis::vibe_meet(&a.vibe_over(ar), &b.vibe_over(br), lift)
    };
    // The level the next song comes in at: the playing song's level there (then easing to its own,
    // as a DJ rides the fader), so a loud entry doesn't jump out of a quiet bar.
    let local_gain = |ar: std::ops::Range<usize>, br: std::ops::Range<usize>| {
        let (va, vb) = (a.vibe_over(ar), b.vibe_over(br));
        if va.is_empty() || vb.is_empty() { (a.loudness_db - b.loudness_db).clamp(-6.0, 6.0) } else { ((va[0] - vb[0]) * 45.0).clamp(-9.0, 4.0) }
    };
    let blend_ok = |s: Style| prefs.styles.contains(&s);
    // How near Spotify's own mix points this is (0–1; 0 unknown): its best one, then the others by
    // confidence, within a bar.
    let near = |best: Option<Cue>, all: &[Cue], t: f64| -> f32 {
        let at = |c: &Cue| 1.0 - ((c.ms - t).abs() / a_bar_ms).min(1.0);
        best.iter().map(at).chain(all.iter().map(|c| 0.8 * c.confidence.clamp(0.0, 1.0) * at(c))).fold(0.0, f64::max) as f32
    };
    let cue_out = |t: f64| cues.0.map_or(0.0, |c| near(c.best_out, &c.outs, t));
    let cue_in = |t: f64| cues.1.map_or(0.0, |c| near(c.best_in, &c.ins, t));
    // Leads per bar: Spotify's vocal activity where known, else the analysis' estimate.
    let lead = |x: &Analysis, bars: &[f64], v: Option<&Vocals>, bar: usize| -> f32 {
        match (v, bars.get(bar), bars.get(bar + 1)) {
            (Some(v), Some(s), Some(e)) => v.between(*s, *e).max(x.lead_at(bar) * 0.5),
            _ => x.lead_at(bar),
        }
    };
    let a_lead = |bar: usize| lead(a, &a_bars, vocals.0, bar);
    let b_lead = |bar: usize| lead(b, &b_bars, vocals.1, bar);
    let mean_bass = |x: &Analysis, p: &super::analysis::Phrase| {
        (0..p.bars as usize).map(|k| x.bass_at(p.start_bar as usize + k)).sum::<f32>() / p.bars.max(1) as f32
    };
    // Where the next song's bassline is in for good, and its first drop.
    let b_main = b
        .phrases
        .iter()
        .find(|p| matches!(p.kind, PhraseKind::Body | PhraseKind::Drop) && mean_bass(b, p) > 0.45)
        .or_else(|| b.phrases.iter().find(|p| p.kind != PhraseKind::Intro))
        .map_or(0, |p| p.start_bar as usize);
    let b_drop = b.phrases.iter().find(|p| p.kind == PhraseKind::Drop).map_or(b_main, |p| p.start_bar as usize);
    let b_starts: Vec<usize> = b.phrases.iter().map(|p| p.start_bar as usize).filter(|s| *s < b_bars.len()).collect();
    // The next song opens on its vocal over little bass (lyrics before the drop): the playing
    // song's bassline carries that intro and hands over only at the drop.
    let b_sung_intro = b_main >= 4 && {
        let r = b_main.saturating_sub(8)..b_main;
        let n = r.len() as f32;
        r.clone().map(b_lead).sum::<f32>() / n > 0.45 && r.map(|k| b.bass_at(k)).sum::<f32>() / n < 0.35
    };
    let groove_sim = |a_bar: usize, b_bar: usize| cosine(&groove(a, phrase_at_bar(a, a_bar)), &groove(b, phrase_at_bar(b, b_bar))).clamp(0.0, 1.0);
    let lens: &[usize] = if asap {
        &[8]
    } else if matches!(prefs.length, Length::Quick) {
        &[8, 16]
    } else {
        &[16, 8, 32]
    };
    let mk = |style: Style, t: f64, length_ms: f64, bars: usize, entry_ms: f64, fx: OutFx, fx_ms: f64, swap_at: f32| Transition {
        style,
        mix_start_ms: t,
        length_ms,
        beats: bars as u32 * meter,
        entry_ms,
        speed: b_speed,
        a_speed,
        pre_glide_ms: pre_glide,
        settle_ms: settle,
        gain_db: (a.loudness_db - b.loudness_db).clamp(-6.0, 6.0),
        beat_ms,
        pitch_semitones: 0.0,
        a_pitch_semitones: a_pitch as f32,
        a_key_lock,
        fx,
        fx_ms,
        swap_at,
        why: String::new(),
        layers: None,
    };
    // The kind of transition the songs call for, as a DJ would choose it (each point's candidates
    // are still weighed; this tips the balance). Long blend: beats ride together, the songs sound
    // alike, the intro has room; filter blend: the notes or sounds rub; drop swap: no room (sung
    // or short intro, vocals running on, drifting beats); switch: another genre or tempo, made on
    // purpose with an effect. Effects are kept for switches and real lifts.
    #[derive(Clone, Copy, PartialEq)]
    enum Family {
        Long,
        Filter,
        Drop,
        Switch,
    }
    let ss = sound_sim(a, b);
    let b_sings_early = (0..8).map(b_lead).sum::<f32>() / 8.0 > 0.45;
    let mut best: Option<(Transition, f32)> = None;
    let keep = |t: Transition, q: f32, best: &mut Option<(Transition, f32)>| {
        if best.as_ref().is_none_or(|b| q > b.1) {
            *best = Some((t, q));
        }
    };
    // Mix points: each phrase start, and halfway through 8+ bar phrases (cuts only): where a sung
    // line may have ended when the phrase start falls mid-word.
    let points: Vec<(usize, bool, PhraseKind)> = a
        .phrases
        .iter()
        .flat_map(|p| {
            let s = p.start_bar as usize;
            let half = (p.bars >= 8).then_some((s + 4, false, p.kind));
            std::iter::once((s, true, p.kind)).chain(half)
        })
        .collect();
    for (t_bar, whole, next_kind) in points {
        let Some(&t) = a_bars.get(t_bar) else { continue };
        if t_bar == 0 || t < from || t > to || t > end - 2_000.0 {
            continue;
        }
        if t - pre_glide < position_ms + if asap { 1_000.0 } else { 3_000.0 } {
            continue;
        }
        let prev_kind = a.phrase_of(t_bar - 1).map_or(PhraseKind::Body, |q| q.kind);
        let e_before = a.intensity_between(t - 4.0 * a_bar_ms, t);
        let e_after = a.intensity_between(t, t + 8.0 * a_bar_ms);
        // The playing song winds down from here (its outro or a breakdown).
        let winding = matches!(next_kind, PhraseKind::Outro | PhraseKind::Breakdown) || e_after < e_before - 0.1;
        // Later in the window is better for full songs; earlier for ASAP.
        let place = if asap { -((t - from) / 60_000.0) as f32 } else { ((t - from) / (to - from).max(1.0)) as f32 * 0.1 };
        let steady = a.steady_over(t, t + 16.0 * a_bar_ms);
        let a_sings_on = (t_bar..t_bar + 8).map(a_lead).sum::<f32>() / 8.0 > 0.45;
        let (family, cause) = if !matchable {
            (Family::Switch, "tempos too far apart to ride")
        } else if ss < 0.3 {
            (Family::Switch, "a different sound (genre change)")
        } else if !steady {
            (Family::Drop, "the beats drift (live drums)")
        } else if a_sings_on && b_sings_early {
            (Family::Drop, "both sing here: vocals would overlap")
        } else if b_main < 4 && !b_sung_intro {
            (Family::Drop, "the next song has almost no intro")
        } else if keys < 0.6 || ss < 0.55 {
            (Family::Filter, if keys < 0.6 { "the keys rub" } else { "the sounds differ a little" })
        } else {
            (Family::Long, "beats line up, same sound, room in the intro")
        };
        let name = match family {
            Family::Long => "long blend",
            Family::Filter => "filter blend",
            Family::Drop => "drop swap",
            Family::Switch => "switch",
        };
        let why = format!("decision: {name} — {cause}");

        // 1. The EQ blend (on phrase starts only).
        // Beats that drift here (live drums) can't be held together at one speed: no blend. (Asking
        // for a beat grid on both songs left almost only cuts: most tracked beats are steady.)
        if whole && matchable && steady && (blend_ok(Style::BassSwap) || blend_ok(Style::FilterSweep)) {
            for &len in lens {
                let filter = keys < 0.6 || !blend_ok(Style::BassSwap);
                let len = if filter { len.min(8) } else { len };
                if t + len as f64 * a_bar_ms > end - 500.0 {
                    continue;
                }
                let half = len / 2;
                // The playing song always fades after the swap (a quarter of the blend, 4 bars at
                // least): a swap on the blend's last bar dropped it dead, the roughest mixes.
                let tail = (len / 4).max(4);
                // The next song comes in at a phrase start so its bassline lands on a phrase
                // downbeat inside the blend (at the latest as the blend ends: its intro under the
                // current song's last phrase), as near halfway as it can; three quarters in under
                // a sung intro (more of it over the old bassline).
                let want = if b_sung_intro { len - tail } else { half };
                let e = b_starts
                    .iter()
                    .copied()
                    .filter(|s| *s <= b_main && b_main - s <= len - tail)
                    .min_by_key(|s| (b_main - s).abs_diff(want))
                    .unwrap_or(0);
                if !b_bars.get(e).is_some_and(|&ms| b.steady_over(ms, ms + len as f64 * b_bar_ms)) {
                    continue;
                }
                let swap_rel = if b_main > e { ((b_main - e) / 4 * 4).clamp(4, len - tail) } else { half.max(4).min(len - tail) };
                // One bass at all times: the next song has its bass at the swap.
                if b.bass_at(e + swap_rel) < 0.3 {
                    continue;
                }
                // Two leads never at once while both are up in the mix (the next song's voice is
                // heard from its first bar: only its bass is cut). Overlapping lyrics were the most
                // common complaint.
                let both = (0..(swap_rel + (len - swap_rel) * 7 / 10).min(len)).filter(|k| a_lead(t_bar + k) > 0.4 && b_lead(e + k) > 0.4).count();
                if both >= 1 {
                    continue;
                }
                // Rhythms of different subdivisions (sixteenths over quarter notes) clatter under a
                // long blend: a short one at most.
                let rg = rhythm_gap(t_bar, e).max(rhythm_gap(t_bar + swap_rel, e + swap_rel));
                if rg >= 0.5 && len > 8 {
                    continue;
                }
                let overlap = (0..len).map(|k| a_lead(t_bar + k) * b_lead(e + k)).sum::<f32>() / len as f32;
                // Notes that clash under a long EQ blend: only a short filter blend hides them.
                let h = harmony(t_bar..t_bar + len, e..e + len);
                let tx = texture(t_bar..t_bar + len, e..e + len);
                let filter = filter || h < 0.4 || tx < 0.45;
                // A filter blend hides clashing keys over 8 bars; different instruments or notes
                // over up to 16 (the next song brought up from under a low-pass).
                if filter && len > if keys < 0.6 { 8 } else { 16 } {
                    continue;
                }
                let gs = groove_sim(t_bar, e);
                // Where the next song takes over (its bass in): the bars either side.
                let at_swap = t_bar + swap_rel;
                let jn = meet(at_swap.saturating_sub(2)..at_swap, e + swap_rel..e + swap_rel + 2, false);
                let fit = 1.0
                    + if winding { 0.25 } else { 0.0 }
                    + if next_kind == PhraseKind::Drop { -0.45 } else { 0.0 }
                    + 0.25 * gs
                    + 0.2 * (keys - 0.7)
                    + 0.4 * (h - 0.6)
                    + 0.3 * (tx - 0.75)
                    + 0.5 * (jn - 0.7)
                    // Songs that don't quite match meet best in sparse stretches (a breakdown into an intro).
                    + 0.3 * (1.0 - tx.min(jn)) * sparse(a, t_bar..t_bar + len) * sparse(b, e..e + len)
                    + 0.2 * cue_out(t) + 0.12 * cue_in(b_bars[e])
                    // The playing song fading out mid-line, the next one coming in mid-line.
                    - 0.3 * mid_a(t + len as f64 * a_bar_ms) - 0.2 * mid_b(b_bars[e])
                    - 0.9 * overlap
                    // Rated sets wanted more blends than cuts where the beats can ride together.
                    + 0.1
                    - 0.35 * rg
                    // A sung intro over the old bassline right up to the drop.
                    + if b_sung_intro && e + swap_rel == b_main { 0.1 + 0.15 * swap_rel as f32 / len as f32 } else { 0.0 }
                    // Rated sets: "should have blended", "the bass swap could have been longer".
                    + match (len, family == Family::Long) {
                        (16, true) => 0.08,
                        (32, true) if gs > 0.6 => 0.14,
                        (8, true) => -0.06,
                        (16, false) => 0.05,
                        (32, false) if gs > 0.8 && keys > 0.8 => 0.1,
                        (32, false) => -0.1,
                        _ => 0.0,
                    };
                let style = if filter { Style::FilterSweep } else { Style::BassSwap };
                let fit = fit
                    + match (family, style) {
                        (Family::Long, Style::BassSwap) | (Family::Filter, Style::FilterSweep) => 0.15,
                        (Family::Switch, Style::FilterSweep) => 0.05,
                        (Family::Drop | Family::Switch, _) => -0.12,
                        _ => 0.0,
                    };
                let mut t_out = mk(style, t, len as f64 * a_bar_ms, len, b_bars[e], OutFx::None, 0.0, swap_rel as f32 / len as f32);
                t_out.why.clone_from(&why);
                t_out.gain_db = local_gain(at_swap.saturating_sub(2)..at_swap, e + swap_rel..e + swap_rel + 2);
                keep(t_out, fit + place, &mut best);
            }
        }

        // 2. The drop swap: a cut on the one.
        // Into the next song's drop after a high-energy section, else the phrase that carries the
        // energy on; either way where its first notes agree with the last ones playing.
        // A momentary break (the bass out for the bar before) or a section closing: natural cuts.
        let break_before = a.bass_at(t_bar - 1) < 0.3 && a.bass_at(t_bar.saturating_sub(3)) > 0.5;
        // The bars that set the feel before the cut (before the break, when there is one).
        let feel = if break_before { t_bar.saturating_sub(4)..t_bar - 1 } else { t_bar.saturating_sub(2)..t_bar };
        let entry_fit = |q: &super::analysis::Phrase| {
            let at = q.start_bar as usize;
            let energy = if e_before > 0.6 { if at == b_drop { 0.0 } else { 0.25 } } else { (f32::from(q.intensity) / 255.0 - (e_before + 0.05)).abs() };
            0.5 * harmony(t_bar.saturating_sub(2)..t_bar, at..at + 2) + 0.4 * texture(t_bar.saturating_sub(4)..t_bar, at..at + 4)
                + 0.8 * meet(feel.clone(), at..at + 2, false)
                - 0.5 * b_bars.get(at).map_or(0.0, |&ms| mid_b(ms))
                - 2.0 * energy
        };
        let entry_bar = b
            .phrases
            .iter()
            .filter(|q| q.kind != PhraseKind::Outro)
            .max_by(|x, y| entry_fit(x).total_cmp(&entry_fit(y)))
            .map_or(0, |q| q.start_bar as usize);
        let Some(&entry_ms) = b_bars.get(entry_bar) else { continue };
        let h = harmony(t_bar.saturating_sub(2)..t_bar, entry_bar..entry_bar + 2);
        let tx = texture(t_bar.saturating_sub(4)..t_bar, entry_bar..entry_bar + 4);
        let jn = meet(feel.clone(), entry_bar..entry_bar + 2, false);
        // Notes that clash, a jump in instruments (a synth wall into a piano) or in feel (a soft
        // groove into a hard one): masked.
        let clash = h < 0.42 || tx < 0.45 || jn < 0.4;
        let b_e = b.intensity_between(entry_ms, entry_ms + 8.0 * a_bar_ms);
        let closing = winding || prev_kind == PhraseKind::Drop;
        let gs = groove_sim(t_bar - 1, entry_bar);
        let lead_cut = a_lead(t_bar - 1) > 0.6 && b_lead(entry_bar) > 0.5;
        let intense = e_before > 0.65 && b_e > 0.6;
        let lift = b_e > e_before + 0.15;
        // Both on four-on-the-floor kicks (dance music), and the next song not much quieter.
        let kick4 = |x: &Analysis, bar: usize| x.pulse_at(bar).is_some_and(|(_, k)| k >= 1.8);
        let four_floor = kick4(a, t_bar - 1) && kick4(b, entry_bar);
        let intense_ok = b_e + 0.05 >= e_before;
        let fx = if !matchable {
            // Too far apart in tempo to ride: a turntable move or an echo makes the jump on purpose.
            if b_e > e_before + 0.1 && fx_ok(OutFx::Spinback) {
                OutFx::Spinback
            } else if e_before > b_e + 0.15 && fx_ok(OutFx::Brake) {
                OutFx::Brake
            } else if b_lead(entry_bar) < 0.4 && !clash && fx_ok(OutFx::Echo) {
                OutFx::Echo
            } else if fx_ok(OutFx::Filter) {
                OutFx::Filter
            } else {
                OutFx::None
            }
        } else if family == Family::Switch {
            // Another genre at a tempo that rides: the change made on purpose.
            if jn < 0.3 && e_before > b_e + 0.25 && fx_ok(OutFx::Brake) {
                // A hard section into a soft one: the record stops, the next one starts.
                OutFx::Brake
            } else if b_e > e_before + 0.2 && fx_ok(OutFx::Reverb) {
                OutFx::Reverb
            } else if b_lead(entry_bar) < 0.4 && fx_ok(OutFx::Echo) {
                OutFx::Echo
            } else if fx_ok(OutFx::Filter) {
                OutFx::Filter
            } else {
                OutFx::None
            }
        } else if lift && entry_bar == b_drop && four_floor && intense_ok && fx_ok(OutFx::Riser) {
            // A riser only between dance tracks building into the next one's drop ("the riser
            // didn't fit the vibe" anywhere else).
            OutFx::Riser
        } else if (lead_cut || clash) && fx_ok(OutFx::Filter) {
            OutFx::Filter
        } else if intense && gs < 0.5 && four_floor && ss > 0.6 && fx_ok(OutFx::Loop) {
            OutFx::Loop
        } else {
            OutFx::None
        };
        let fx_ms = match fx {
            OutFx::None => 0.0,
            OutFx::Echo => beat_ms,
            OutFx::Loop => a_bar_ms,
            OutFx::Filter | OutFx::Reverb => 2.0 * a_bar_ms,
            OutFx::Riser => 4.0 * a_bar_ms,
            OutFx::Brake | OutFx::Spinback => 2.0 * beat_ms,
        };
        let fit = 0.8
            + if closing { 0.15 } else { -0.1 }
            + if break_before { 0.2 } else { 0.0 }
            + 0.2 * gs
            + 0.1 * (keys - 0.7)
            + 0.35 * (h - 0.6) * if fx == OutFx::None { 1.0 } else { 0.5 }
            + 0.4 * (tx - 0.75)
            // A deliberate lift (the riser into the drop) may go up; anything else should meet.
            + 0.6 * (meet(feel.clone(), entry_bar..entry_bar + 2, fx == OutFx::Riser) - 0.7)
            - if e_before < 0.4 && b_e < 0.4 { 0.25 } else { 0.0 }
            // Only weighs songs against each other (nothing else fits this pair): a tempo that can't
            // be ridden is a jump, rated bad twice out of three.
            - if matchable { 0.0 } else { 0.15 }
            // Mid-word cuts: the playing song's line chopped, or the next one's joined partway.
            - 0.6 * mid_a(t).max(mid_b(entry_ms))
            // Halfway through a phrase is less natural than its start (worth it after a sung line).
            - if whole { 0.0 } else { 0.12 }
            // The playing song building into its drop: the cut lands on that drop, into the next
            // song's (cutting before it, mid-build, came too early).
            + if next_kind == PhraseKind::Drop { if entry_bar == b_drop { 0.25 } else { 0.1 } } else { 0.0 }
            - if prev_kind == PhraseKind::Breakdown && next_kind == PhraseKind::Breakdown { 0.1 } else { 0.0 }
            // A bare cut between grooves that don't line up sounds like a mistake ("should be more
            // of a fade"): an effect or a blend instead.
            - if fx == OutFx::None && gs < 0.6 { 0.12 } else { 0.0 }
            // Late in a winding-down outro (the energy already gone): the cut comes too late.
            - if prev_kind == PhraseKind::Outro && e_before < 0.35 && !break_before { 0.15 } else { 0.0 }
            // The rhythm changing its subdivision on the one (sixteenths into quarter notes).
            - 0.15 * rhythm_gap(t_bar - 1, entry_bar)
            + 0.2 * (1.0 - tx.min(jn)) * sparse(a, feel.clone()) * sparse(b, entry_bar..entry_bar + 2)
            + 0.15 * cue_out(t) + 0.15 * cue_in(entry_ms)
            + match family {
                Family::Drop => 0.12,
                Family::Switch => if fx == OutFx::None { 0.0 } else { 0.08 },
                Family::Filter => -0.05,
                Family::Long => -0.12,
            };
        // 3. The drop blend: the same swap on the one, the next song's lead-up already under the
        // playing song's last bars and the playing song leaving over the next few. It has its own
        // entry: the phrase start whose lead-up leaves the playing song's voice alone.
        if matchable && family != Family::Switch && blend_ok(Style::BassSwap) && keys >= 0.55 {
            let best_entry = b.phrases.iter().filter(|q| q.kind != PhraseKind::Outro).map(&entry_fit).fold(f32::MIN, f32::max);
            for q in b.phrases.iter().filter(|q| q.kind != PhraseKind::Outro) {
                let entry = q.start_bar as usize;
                let Some(&entry_at) = b_bars.get(entry) else { continue };
                // Not deep into the song: what it's known for would be gone.
                if entry_at > 0.5 * f64::from(b.duration_ms) {
                    break;
                }
                let gs = groove_sim(t_bar - 1, entry);
                let lost = best_entry - entry_fit(q);
                let h = harmony(t_bar.saturating_sub(2)..t_bar, entry..entry + 2);
                let tx = texture(t_bar.saturating_sub(4)..t_bar, entry..entry + 4);
                if lost > 0.5 || h < 0.42 || tx < 0.45 || b.bass_at(entry) < 0.3 {
                    continue;
                }
                for &(up, tail) in if asap { &[(4usize, 2usize), (4, 4), (2, 2), (4, 1), (2, 1)][..] } else { &[(8, 4), (4, 4), (8, 2), (4, 2), (2, 2), (8, 1), (4, 1), (2, 1)][..] } {
                    if entry < up || t_bar <= up || t + tail as f64 * a_bar_ms > end - 500.0 {
                        continue;
                    }
                    let (start, e) = (t_bar - up, entry - up);
                    let (ts, len) = (a_bars[start], up + tail);
                    // A few bars with the next song's bass out forgive looser drums than a long blend.
                    let loose = if up > 4 { 20.0 } else { 30.0 };
                    if ts - pre_glide < position_ms + if asap { 1_000.0 } else { 3_000.0 }
                        || !a.steady_within(ts, t, loose)
                        || !b.steady_within(b_bars[e], entry_at, loose)
                    {
                        continue;
                    }
                    // The two tempos over just these bars (live drums drift): together to the swap.
                    let here = f64::from(a.local_bpm(ts, t)) * a_speed / (f64::from(b.local_bpm(b_bars[e], entry_at)) * b_speed);
                    let off = [0.5, 1.0, 2.0].iter().map(|m| (here * m - 1.0).abs()).fold(f64::MAX, f64::min);
                    if off * up as f64 * a_bar_ms > 35.0 {
                        continue;
                    }
                    // Never two voices: the lead-up is heard, and the tail until its mids are gone
                    // (a one-bar tail is only the playing song's last notes dying away).
                    if (0..up + tail / 2).any(|k| a_lead(start + k) > 0.4 && b_lead(e + k) > 0.4) {
                        continue;
                    }
                    let rg = rhythm_gap(start, e).max(rhythm_gap(t_bar - 1, entry));
                    let hh = harmony(start..start + len, e..e + len);
                    // The lead-up louder than the song it comes in under isn't a lead-up.
                    if rg >= 0.5 || hh < 0.42 || b.intensity_between(b_bars[e], entry_at) > e_before + 0.2 {
                        continue;
                    }
                    let fit_db = fit - lost
                        + 0.2
                        // What the cut lost for being bare.
                        + if fx == OutFx::None && gs < 0.6 { 0.12 } else { 0.0 }
                        + 0.3 * (hh - 0.6)
                        - 0.2 * rg
                        + match up { 8 if gs > 0.6 => 0.05, 2 => -0.05, _ => 0.0 }
                        - match tail { 1 => 0.06, 2 => 0.03, _ => 0.0 }
                        // The playing song's own drop hitting under the next one's.
                        - if next_kind == PhraseKind::Drop && tail > 1 { 0.2 } else { 0.0 }
                        // Joining its line partway matters less with its mids down.
                        - 0.1 * mid_b(b_bars[e]);
                    let mut t_db = mk(Style::BassSwap, ts, len as f64 * a_bar_ms, len, b_bars[e], OutFx::None, 0.0, up as f32 / len as f32);
                    t_db.why = format!("{why}; its build-up brought in under the last {up} bars");
                    t_db.gain_db = local_gain(feel.clone(), entry..entry + 2);
                    keep(t_db, fit_db + place, &mut best);
                }
            }
        }
        // 4. The pickup swap, for songs with no room to overlap (sung right through): the next song
        // comes up on the last beat, the bass changes hands on the one, and the playing song dies
        // away over a bar or two instead of stopping dead. Rated sets called bare and filtered cuts
        // between matching songs awkward ("should be more of a fade").
        if matchable && family != Family::Switch && blend_ok(Style::BassSwap) && keys >= 0.55 && !clash && matches!(fx, OutFx::None | OutFx::Filter) {
            let both_sing = a_lead(t_bar) > 0.4 && b_lead(entry_bar) > 0.4;
            let tail = if both_sing || asap { 1usize } else { 2 };
            let len_ms = beat_ms + tail as f64 * a_bar_ms;
            let (ts, e_ms) = (t - beat_ms, entry_ms - b_beat_ms);
            if e_ms >= 0.0
                && t + tail as f64 * a_bar_ms < end - 500.0
                && a.steady_within(t - a_bar_ms, t + tail as f64 * a_bar_ms, 30.0)
                && b.steady_within(entry_ms, entry_ms + tail as f64 * b_bar_ms, 30.0)
                && rhythm_gap(t_bar - 1, entry_bar) < 0.5
            {
                let beats = tail * meter as usize + 1;
                let mut t_ps = mk(Style::BassSwap, ts, len_ms, tail, e_ms, OutFx::None, 0.0, 1.0 / beats as f32);
                t_ps.beats = beats as u32;
                t_ps.why = format!("{why}; picked up on the last beat, swapped on the one");
                t_ps.gain_db = local_gain(feel.clone(), entry_bar..entry_bar + 2);
                let fit_ps = fit + 0.1 + if fx == OutFx::None && gs < 0.6 { 0.12 } else { 0.0 } - if both_sing { 0.04 } else { 0.0 };
                keep(t_ps, fit_ps + place, &mut best);
            }
        }
        let mut t_cut = mk(Style::Cut, t, 60.0, 0, entry_ms, fx, fx_ms, 0.5);
        t_cut.why = why;
        t_cut.gain_db = local_gain(feel.clone(), entry_bar..entry_bar + 2);
        keep(t_cut, fit + place, &mut best);
    }
    best.or_else(|| {
        // No phrase start left (played in late, or past the window): a cut on the next 4-bar line
        // of the phrase grid, the playing song at its own tempo and key, echoing out where allowed.
        // Far enough ahead for deck B to load and seek (the mixer holds on a beat at a time if not).
        let soonest = position_ms + if asap { 4_000.0 } else { 6_000.0 };
        let on_line = |i: usize| a.phrase_of(i).is_none_or(|p| (i - p.start_bar as usize) % 4 == 0);
        let ahead = || (1..a_bars.len()).filter(|&i| a_bars[i] >= soonest && a_bars[i] <= end - 1_000.0);
        let bar = ahead().find(|&i| on_line(i)).or_else(|| ahead().next())?;
        let t = a_bars[bar];
        let entry = if a.intensity_between(t - 4.0 * a_bar_ms, t) > 0.6 { b_drop } else { 0 };
        let echo = fx_ok(OutFx::Echo) && t - beat_ms > position_ms;
        let mut tr = mk(Style::Cut, t, 60.0, 0, *b_bars.get(entry)?, if echo { OutFx::Echo } else { OutFx::None }, if echo { beat_ms } else { 0.0 }, 0.5);
        tr.a_speed = 1.0;
        tr.pre_glide_ms = 0.0;
        tr.a_pitch_semitones = 0.0;
        tr.a_key_lock = prefs.key_lock;
        tr.why = "fallback: no phrase start left in the window".into();
        Some((tr, 0.2))
    })
}

/// What two songs' sounds are compared on: the log of each frequency band's share of the power
/// (every analysis has it) and, where both songs have it, the sound fingerprint (MFCCs and band
/// contrast). In rated sets only this told "wrong vibe" and "energy jump" apart (correlation
/// 0.26–0.34); the drum and mix "feel" measures didn't (under 0.2, mostly near 0).
fn sound_dims(x: &Analysis) -> Vec<f32> {
    let mut v: Vec<f32> = x.timbre.iter().take(8).map(|p| p.max(1e-5).log10()).collect();
    v.extend_from_slice(&x.sound);
    v
}

/// Each dimension's spread across the songs on hand, so the distance weighs them alike (learned
/// from the pool as it's searched; typical values until then).
static SPREAD: std::sync::LazyLock<parking_lot::RwLock<Vec<f32>>> = std::sync::LazyLock::new(|| parking_lot::RwLock::new(Vec::new()));

/// Learns the dimensions' spread from these songs (at least 8 of them).
pub(crate) fn learn_sound<'a>(songs: impl Iterator<Item = &'a Analysis>) {
    let dims: Vec<Vec<f32>> = songs.map(sound_dims).collect();
    if dims.len() < 8 {
        return;
    }
    let width = dims.iter().map(Vec::len).max().unwrap_or(0);
    let spread = (0..width)
        .map(|i| {
            let xs: Vec<f32> = dims.iter().filter_map(|d| d.get(i).copied()).collect();
            if xs.len() < 8 {
                return 0.0;
            }
            let m = xs.iter().sum::<f32>() / xs.len() as f32;
            (xs.iter().map(|x| (x - m).powi(2)).sum::<f32>() / xs.len() as f32).sqrt()
        })
        .collect();
    *SPREAD.write() = spread;
}

/// How far apart two songs sound, in typical spreads (RMS over the dimensions both have): about
/// 1.3 for two songs picked at random, under 1 for ones of a kind.
pub(crate) fn sound_distance(a: &Analysis, b: &Analysis) -> f32 {
    let (da, db) = (sound_dims(a), sound_dims(b));
    let n = da.len().min(db.len());
    if n == 0 {
        return 1.0;
    }
    let spread = SPREAD.read();
    let sd = |i: usize| spread.get(i).copied().filter(|s| *s > 1e-4).unwrap_or(if i < 8 { 0.3 } else { 1.0 });
    ((0..n).map(|i| ((da[i] - db[i]) / sd(i)).powi(2)).sum::<f32>() / n as f32).sqrt()
}

/// The same as a similarity (1 up to 0.7 apart, 0 from 1.7).
pub(crate) fn sound_sim(a: &Analysis, b: &Analysis) -> f32 {
    (1.0 - (sound_distance(a, b) - 0.7)).clamp(0.0, 1.0)
}

/// How well `b` follows `a` (0–1), with the reasons a listener would care about.
pub(crate) fn score(a: &Analysis, b: &Analysis, prefs: &Prefs, target_energy: f32) -> (f32, Vec<String>) {
    let (speed, dev) = tempo_match(a.bpm, b.bpm);
    let tempo = (-(dev / 0.04).powi(2)).exp() as f32;
    let shift = if !prefs.key_lock { (12.0 * speed.log2()).round() as i32 } else { 0 };
    let keys = key_score(a, b, shift);
    let energy = 1.0 - (body_energy(b) - target_energy).abs().min(1.0);
    let timbre = cosine(&a.timbre, &b.timbre).clamp(0.0, 1.0);
    let last = a.phrases.len().saturating_sub(1);
    let first = b.phrases.iter().position(|p| p.kind != PhraseKind::Intro).unwrap_or(0);
    let groove = cosine(&groove(a, last), &groove(b, first)).clamp(0.0, 1.0);
    // An intro without leads to blend over; and on a drastic change (tempo or energy), a matching
    // drum pattern carries it so the cut isn't heard.
    let intro = 1.0 - (0..16).map(|k| b.lead_at(k)).sum::<f32>() / 16.0;
    let groove_w = if tempo < 0.5 || energy < 0.7 { 0.3 } else { 0.17 };
    let key_w = if prefs.harmonic { 0.22 } else { 0.05 };
    // The kind of instruments (synth pads against piano or mallets): a change of mood if it jumps.
    let texture = super::analysis::texture_similarity(&a.texture_mean, &b.texture_mean);
    // And the feel of the body: as soft or as hard-hitting (either way round).
    let feel = super::analysis::vibe_meet(&a.vibe_mean, &b.vibe_mean, true).min(super::analysis::vibe_meet(&b.vibe_mean, &a.vibe_mean, true));
    // Drums against none (a club track into a ballad, an a cappella or a classical piece): the
    // room's vibe changes whatever tempo and key say. Rated sets marked these "wrong vibe".
    let drums = match (a.vibe_mean.get(1), b.vibe_mean.get(1)) {
        (Some(p), Some(q)) => 1.0 - ((p - q).abs() * 2.5).min(1.0),
        _ => 0.7,
    };
    // The same subdivision (sixteenth hats against quarter notes clatter in a mix).
    let a_body = a.phrases.iter().rposition(|p| !matches!(p.kind, PhraseKind::Outro)).map_or(0, |i| a.phrases[i].start_bar as usize);
    let rhythm = match (a.pulse_at(a_body), b.pulse_at(b.phrases.get(first).map_or(0, |p| p.start_bar as usize))) {
        (Some((ha, ka)), Some((hb, kb))) => 1.0 - ((ha - hb).abs() / 2.0).max((ka - kb).abs() / 2.0).min(1.0),
        _ => 0.75,
    };
    // The genre and instrument palette (see `sound_dims`): the strongest weight, and a song that
    // sounds unlike the playing one is held back however well it would beat-match.
    let sound = sound_sim(a, b);
    let total = 0.28 * tempo + key_w * keys + 0.15 * energy + 0.02 * timbre + 0.05 * texture + 0.05 * feel + 0.1 * drums + 0.1 * rhythm + groove_w * groove + 0.08 * intro + 0.4 * sound;
    let vibe = sound.min(drums + 0.2);
    // The event: songs that suit it first, ones that don't held back.
    let event = event_fit(b, prefs.event);
    // A big step in energy from one song to the next (a club track into a laid-back one): the
    // room feels it, whatever the arc; the arc moves a little each song.
    let jump = (body_energy(a) - body_energy(b)).abs();
    let score = (total + 0.4 * event) / (1.43 + groove_w + key_w) - 0.5 * (0.6 - vibe).max(0.0) - 0.5 * (0.6 - event).max(0.0) - 0.4 * (jump - 0.2).max(0.0);
    let mut reasons = Vec::new();
    if tempo > 0.8 {
        reasons.push(format!("{:.0} → {:.0} BPM", a.bpm, b.bpm));
    }
    if keys >= 0.85 {
        reasons.push(format!("{} → {} on the Camelot wheel", a.camelot(), b.camelot()));
    }
    if groove > 0.8 && rhythm > 0.8 {
        reasons.push("similar beat pattern".into());
    }
    if intro > 0.85 {
        reasons.push("clean intro to mix over".into());
    }
    // (Only what the ratings bore out: the drum "feel" and "instruments" measures didn't.)
    if sound > 0.8 {
        reasons.push("same sound".into());
    } else if sound > 0.55 {
        reasons.push("similar sound".into());
    }
    if energy > 0.85 {
        reasons.push(if body_energy(b) > body_energy(a) + 0.05 { "lifts the energy".into() } else { "keeps the energy".into() });
    }
    if prefs.event != Event::Any && event > 0.8 {
        reasons.push(format!("suits a {} set", prefs.event.label()));
    }
    (score, reasons)
}

/// A first guess from Spotify's own tempo and key (0–1), before a song is analyzed: which songs
/// to analyze first, and what to cut to when the playing song runs out before any is.
pub(crate) fn quick_score(a_bpm: f32, a_camelot: Option<(u8, bool)>, b: crate::catalog::mix::Attrs, prefs: &Prefs) -> f32 {
    let (_, dev) = tempo_match(a_bpm, b.bpm);
    let max = f64::from(prefs.max_tempo_shift).max(0.01);
    let tempo = if dev <= max { 1.0 - 0.4 * dev / max } else { (0.5 - 4.0 * (dev - max)).max(0.0) } as f32;
    let keys = match (a_camelot, b.camelot) {
        (Some((na, ma)), Some((nb, mb))) => {
            let d = (i32::from(na) - i32::from(nb)).rem_euclid(12).min((i32::from(nb) - i32::from(na)).rem_euclid(12));
            match (d, ma == mb) {
                (0, true) => 1.0,
                (0, false) | (1, true) => 0.85,
                (1, false) | (2, true) => 0.55,
                _ => 0.25,
            }
        }
        _ => 0.6,
    };
    0.6 * tempo + 0.4 * keys
}

/// How many of the best-sounding songs get a full mix plan (the slow part) per ring.
const PLAN_TOP: usize = 12;

/// The tempo the set is heading for: where the energy arc wants more, a touch faster (up to 2 %);
/// where it wants less, slower; steady, the playing song's own.
pub(crate) fn momentum_bpm(a: &Analysis, prefs: &Prefs, progress: f32) -> f32 {
    let now = body_energy(a);
    let want = target_energy(prefs.energy_arc, progress, now);
    a.bpm * (1.0 + 0.1 * (want - now).clamp(-0.2, 0.2))
}

/// Search rings around the playing song, from its tempo and key alone (Spotify's or analyzed):
/// 0 within the playing song's reach and a Camelot step; 1 within a shared ramp (both songs move)
/// and two steps; 2 everything else. Picks look in ring 0 first and widen only when nothing there
/// mixes well.
pub(crate) fn ring_of(a_bpm: f32, a_camelot: Option<(u8, bool)>, b: crate::catalog::mix::Attrs, prefs: &Prefs) -> u8 {
    let (_, dev) = tempo_match(a_bpm, b.bpm);
    let max = f64::from(prefs.max_tempo_shift);
    let steps = match (a_camelot, b.camelot) {
        (Some((na, ma)), Some((nb, mb))) => {
            let d = (i32::from(na) - i32::from(nb)).rem_euclid(12).min((i32::from(nb) - i32::from(na)).rem_euclid(12));
            d + i32::from(ma != mb && d > 0)
        }
        _ => 1,
    };
    if dev <= max && steps <= 1 {
        0
    } else if dev <= 2.0 * max && steps <= 2 {
        1
    } else {
        2
    }
}

fn attrs_of(a: &Analysis) -> crate::catalog::mix::Attrs {
    crate::catalog::mix::Attrs { bpm: a.bpm, camelot: Some((super::analysis::camelot_number(a.key, a.minor), a.minor)) }
}

/// The best-scored songs of the last search: uri, name, score, reasons.
pub(crate) static LAST_SEARCH: parking_lot::Mutex<Vec<(String, String, f32, Vec<String>)>> = parking_lot::const_mutex(Vec::new());

/// The best next song from `pool` (only analyzed candidates can be mixed).
pub(crate) fn pick_next(ctx: &Context, pool: &[Candidate], prefs: &Prefs) -> Option<Pick> {
    let a = ctx.current.analysis.as_ref()?;
    // Never a song already played this session; only when the pool has nothing else left, the
    // ones not heard in the last `no_repeat` songs (at most half the pool: a long set on a short
    // playlist would otherwise run out of songs).
    let played: HashSet<&str> = ctx.history.iter().map(String::as_str).collect();
    let recent: HashSet<&str> = ctx.history.iter().rev().take(repeat_gap(prefs, pool.len())).map(String::as_str).collect();
    pick_from(ctx, pool, prefs, a, &played).or_else(|| pick_from(ctx, pool, prefs, a, &recent))
}

/// How many of the last songs a replay skips: `no_repeat`, at most half the pool.
pub(crate) fn repeat_gap(prefs: &Prefs, pool: usize) -> usize {
    prefs.no_repeat.min(pool / 2).max(1)
}

fn pick_from(ctx: &Context, pool: &[Candidate], prefs: &Prefs, a: &Arc<Analysis>, exclude: &HashSet<&str>) -> Option<Pick> {
    let target = target_energy(prefs.energy_arc, ctx.session_progress, body_energy(a));
    learn_sound(pool.iter().filter_map(|c| c.analysis.as_deref()));
    // Two passes: the song-to-song score for everyone (cheap), then a full mix plan for the best
    // few (phrase by phrase, the slow part).
    let mut ranked: Vec<(&Candidate, &Arc<Analysis>, f32, Vec<String>)> = pool
        .iter()
        .filter(|c| c.uri != ctx.current.uri && !exclude.contains(c.uri.as_str()))
        .filter_map(|c| {
            let b = c.analysis.as_ref()?;
            let (mut s, reasons) = score(a, b, prefs, target);
            if c.artist == ctx.current.artist || ctx.recent_artists.iter().rev().take(2).any(|x| *x == c.artist) {
                s -= 0.12;
            }
            Some((c, b, s, reasons))
        })
        .collect();
    ranked.sort_by(|x, y| y.2.total_cmp(&x.2));
    // The songs weighed, for the review log (what else could have played, and why not).
    *LAST_SEARCH.lock() = ranked.iter().take(8).map(|x| (x.0.uri.clone(), x.0.name.clone(), x.2, x.3.clone())).collect();
    let va = crate::catalog::mix::vocals_cached(&ctx.current.uri);
    let ca = crate::catalog::mix::cues_cached(&ctx.current.uri);
    // Ring by ring (see `ring_of`, around where the set is heading): the best few of each get a
    // full plan; a good mix ends the search, else it widens. The best found anywhere stands.
    let (bpm, cam) = (momentum_bpm(a, prefs, ctx.session_progress), attrs_of(a).camelot);
    let eval = |c: &Candidate, b: &Arc<Analysis>, s: f32, reasons: &[String], prefs: &Prefs| -> Option<(Pick, f32)> {
        let vb = crate::catalog::mix::vocals_cached(&c.uri);
        let cb = crate::catalog::mix::cues_cached(&c.uri);
        let (transition, quality) = plan_with(a, b, prefs, ctx.position_ms, ctx.asap, (va.as_ref(), vb.as_ref()), (ca.as_ref(), cb.as_ref()))?;
        // How well the mix itself works (phrases, notes, instruments, feel and vocals meeting,
        // no clashes) counts toward the pick, and is said: a rough one is the best on hand.
        let mut reasons = reasons.to_vec();
        reasons.push(match quality { q if q >= 1.15 => "smooth mix", q if q >= 0.8 => "good mix", _ => "rough mix: best on hand" }.into());
        reasons.push(transition.why.clone());
        // Planning ahead: a song with analyzed songs to mix into next (a few within its reach)
        // over a dead end.
        let onward = if prefs.plan_ahead {
            let (bb, bc) = (b.bpm, attrs_of(b).camelot);
            let near = pool.iter().filter(|x| x.uri != c.uri && x.uri != ctx.current.uri && !exclude.contains(x.uri.as_str()));
            0.06 * (near.filter_map(|x| x.analysis.as_ref()).filter(|x| ring_of(bb, bc, attrs_of(x), prefs) == 0).take(3).count() as f32 / 3.0 - 1.0)
        } else {
            0.0
        };
        Some((Pick { uri: c.uri.clone(), score: s + 0.12 * quality.min(1.5) + onward, transition, reasons }, quality))
    };
    let better = |best: &Option<(Pick, f32)>, p: &(Pick, f32)| best.as_ref().is_none_or(|b| p.0.score > b.0.score);
    let mut best: Option<(Pick, f32)> = None;
    for ring in 0..=2u8 {
        for (c, b, s, reasons) in ranked.iter().filter(|x| ring_of(bpm, cam, attrs_of(x.1), prefs) == ring).take(PLAN_TOP) {
            if let Some(p) = eval(c, b, *s, reasons, prefs).filter(|p| better(&best, p)) {
                best = Some(p);
            }
        }
        if best.as_ref().is_some_and(|b| b.1 >= 0.8) {
            return best.map(|b| b.0);
        }
    }
    // Nothing better than rough in the window: rather than settle, let the playing song go on
    // toward its end for a better meeting point (the best few songs again). A later rough mix
    // still beats an early one: the search keeps going as songs are analyzed (see `dj::run`).
    if !ctx.asap {
        let stretched = Prefs { stretch: true, ..prefs.clone() };
        let mut late: Option<(Pick, f32)> = None;
        for (c, b, s, reasons) in ranked.iter().take(PLAN_TOP) {
            if let Some(p) = eval(c, b, *s, reasons, &stretched).filter(|p| better(&late, p)) {
                late = Some(p);
            }
        }
        // Only for a mix that's good, or clearly better than the rough one in the window.
        if let Some(mut l) = late.filter(|l| best.as_ref().is_none_or(|b| l.1 >= 0.8 || l.1 >= b.1 + 0.1)) {
            if l.1 >= 0.8 {
                l.0.reasons.push("plays on for a better mix".into());
            }
            best = Some(l);
        }
    }
    best.map(|b| b.0)
}

/// The songs to play from `from` to reach `target` (both included). `asap` keeps it short (few
/// songs, rougher mixes); otherwise the smoothest chain of at most 8 songs.
pub(crate) fn route(from: &Candidate, target: &Candidate, pool: &[Candidate], prefs: &Prefs, asap: bool) -> Vec<String> {
    let mut nodes: Vec<&Candidate> = vec![from];
    nodes.extend(pool.iter().filter(|c| c.analysis.is_some() && c.uri != from.uri && c.uri != target.uri));
    nodes.push(target);
    let n = nodes.len();
    let (Some(a0), Some(_)) = (from.analysis.as_ref(), target.analysis.as_ref()) else {
        return vec![from.uri.clone(), target.uri.clone()];
    };
    let hop = if asap { 1.0 } else { 0.12 };
    let max_hops = if asap { 3 } else { 8 };
    let mut dist = vec![f32::INFINITY; n];
    let mut hops = vec![0usize; n];
    let mut prev = vec![usize::MAX; n];
    let mut done = vec![false; n];
    dist[0] = 0.0;
    let _ = a0;
    for _ in 0..n {
        let Some(u) = (0..n).filter(|&i| !done[i] && dist[i].is_finite()).min_by(|&x, &y| dist[x].total_cmp(&dist[y])) else { break };
        done[u] = true;
        if u == n - 1 {
            break;
        }
        if hops[u] >= max_hops {
            continue;
        }
        let ua = nodes[u].analysis.as_ref().expect("analysed");
        for v in 0..n {
            if done[v] || v == u {
                continue;
            }
            let va = nodes[v].analysis.as_ref().expect("analysed");
            let e = target_energy(EnergyArc::Steady, 0.0, body_energy(va));
            let (s, _) = score(ua, va, prefs, e);
            let d = dist[u] + (1.0 - s).powi(2) * 3.0 + hop;
            if d < dist[v] {
                dist[v] = d;
                prev[v] = u;
                hops[v] = hops[u] + 1;
            }
        }
    }
    let mut path = Vec::new();
    let mut v = n - 1;
    if prev[v] == usize::MAX {
        return vec![from.uri.clone(), target.uri.clone()];
    }
    while v != usize::MAX {
        path.push(nodes[v].uri.clone());
        v = prev[v];
    }
    path.reverse();
    path
}

#[cfg(test)]
mod tests {
    use super::super::analysis::tests::{analyze, groove, synth};
    use super::*;

    /// Replays a review log (a v2 export, with the songs' analyses) through the planner as it is
    /// now: what each mix would be today, for `tools/vdj_fit.py --replay`. Run with
    /// `VDJ_REVIEW=log.json [VDJ_REPLAY_OUT=replay.jsonl] cargo test --release replays_a_review_log -- --ignored`.
    #[test]
    #[ignore]
    fn replays_a_review_log() {
        let Ok(path) = std::env::var("VDJ_REVIEW") else { return };
        let doc: serde_json::Value = serde_json::from_slice(&std::fs::read(path).expect("log")).expect("json");
        let song = |uri: &serde_json::Value| -> Option<(Analysis, Option<Vocals>)> {
            let s = &doc["songs"][uri.as_str()?];
            Some((serde_json::from_value(s["analysis"].clone()).ok()?, serde_json::from_value(s["vocals"].clone()).ok().flatten()))
        };
        let all: Vec<Analysis> = doc["songs"].as_object().into_iter().flatten().filter_map(|(_, s)| serde_json::from_value(s["analysis"].clone()).ok()).collect();
        learn_sound(all.iter());
        let mut out = String::new();
        for e in doc["entries"].as_array().into_iter().flatten() {
            let (Some((a, va)), Some((b, vb))) = (song(&e["a"]["uri"]), song(&e["b"]["uri"])) else { continue };
            let prefs: Prefs = serde_json::from_value(e["prefs"].clone()).unwrap_or_default();
            let Ok(was) = serde_json::from_value::<Transition>(e["transition"].clone()) else { continue };
            // Planned about 45 s before the lead-in (the position isn't logged).
            let pos = (was.mix_start_ms - was.pre_glide_ms - 45_000.0).max(0.0);
            let (s, reasons) = score(&a, &b, &prefs, body_energy(&b));
            let Some((t, q)) = plan_with(&a, &b, &prefs, pos, false, (va.as_ref(), vb.as_ref()), (None, None)) else { continue };
            out += &serde_json::json!({ "id": e["id"], "transition": t, "why": t.why, "quality": q, "score": s, "reasons": reasons, "soundSim": sound_sim(&a, &b) }).to_string();
            out.push('\n');
        }
        std::fs::write(std::env::var("VDJ_REPLAY_OUT").unwrap_or_else(|_| "replay.jsonl".into()), out).expect("write");
    }

    fn cand(uri: &str, bpm: f64, root: f64) -> Candidate {
        let a = analyze(&synth(bpm, 120.0, root));
        Candidate { uri: uri.into(), name: uri.into(), artist: uri.into(), analysis: Some(Arc::new(a)) }
    }

    #[test]
    fn the_event_picks_its_songs() {
        let quiet = analyze(&groove(100.0, 60.0, 220.0, 0.25, 0.08, 1.0, 0.0));
        let hard = analyze(&groove(124.0, 60.0, 220.0, 1.0, 0.9, 4.0, 6.0));
        assert!(event_fit(&quiet, Event::Lounge) > event_fit(&hard, Event::Lounge) + 0.2);
        assert!(event_fit(&hard, Event::Club) > event_fit(&quiet, Event::Club) + 0.2);
        assert!(event_fit(&quiet, Event::Background) > event_fit(&hard, Event::Background) + 0.2);
        assert_eq!(event_fit(&quiet, Event::Any), 1.0);
        let p: Prefs = serde_json::from_str(r#"{"event":"club"}"#).unwrap();
        assert_eq!(p.event, Event::Club);
    }

    #[test]
    fn prefs_from_the_app() {
        let p: Prefs = serde_json::from_str(
            r#"{"length":{"kind":"full","min":0.25,"max":0.5},"harmonic":false,"keyLock":true,"styles":["bassSwap","echoOut"],"energyArc":"build","sessionMinutes":45,"noRepeat":30,"maxTempoShift":0.06}"#,
        )
        .unwrap();
        assert_eq!(p.length, Length::Full);
        assert_eq!(p.styles, vec![Style::BassSwap, Style::EchoOut]);
        let c: Prefs = serde_json::from_str(r#"{"length":{"kind":"club","min":0.3,"max":0.6}}"#).unwrap();
        assert_eq!(c.length, Length::Club { min: 0.3, max: 0.6 });
        assert!(c.harmonic);
    }

    #[test]
    fn tempo_match_tries_double_time() {
        let (s, dev) = tempo_match(128.0, 64.0);
        assert!((s - 1.0).abs() < 1e-9 && dev < 1e-9);
        let (s, _) = tempo_match(126.0, 124.0);
        assert!((s - 126.0 / 124.0).abs() < 1e-9);
    }

    #[test]
    fn picks_the_compatible_song_and_plans_on_a_downbeat() {
        let a = cand("a", 126.0, 220.0);
        let pool = vec![cand("close", 124.0, 220.0), cand("far", 92.0, 233.08)];
        let ctx = Context { current: &a, position_ms: 0.0, history: &[], recent_artists: &[], session_progress: 0.3, asap: false };
        let pick = pick_next(&ctx, &pool, &Prefs::default()).expect("pick");
        assert_eq!(pick.uri, "close");
        let t = &pick.transition;
        let bars = a.analysis.as_ref().unwrap().bar_times_ms();
        assert!(t.mix_start_ms >= 0.25 * 120_000.0 - 1.0 && t.mix_start_ms <= 0.5 * 120_000.0 + 1.0);
        // The current song eases to the next one's tempo; the next comes in as it is.
        assert!((t.speed / t.a_speed - 126.0 / 124.0).abs() < 0.01, "speed {} / {}", t.speed, t.a_speed);
        assert!(t.a_speed < 1.0 && t.speed == 1.0 && t.pre_glide_ms > 0.0);
        // Never a bare cut where the beats ride together: the lead-up plays under the last bars.
        assert_eq!(t.style, Style::BassSwap, "{t:?}");
        let swap = t.mix_start_ms + t.length_ms * f64::from(t.swap_at);
        assert!(bars.iter().any(|b| (b - swap).abs() < 20.0), "the bass swaps on a bar: {t:?}");
    }

    /// What the planner does with real songs (a phone's `files/vibedj`: analyses, vocals and mix
    /// points): each song into its 12 closest by [`score`], the best plan kept, as the DJ picks.
    /// `VDJ_SONGS=dir cargo test surveys_real_songs -- --ignored --nocapture`.
    #[test]
    #[ignore]
    fn surveys_real_songs() {
        let Ok(dir) = std::env::var("VDJ_SONGS") else { return };
        let dir = std::path::PathBuf::from(dir);
        let read = |name: String| std::fs::read(dir.join(name)).ok();
        let songs: Vec<(Analysis, Option<Vocals>, Option<Cues>)> = std::fs::read_dir(&dir).expect("dir").flatten().filter_map(|f| {
            let name = f.file_name().to_string_lossy().into_owned();
            let id = name.strip_suffix(".json").filter(|n| n.len() == 22)?.to_string();
            let a: Analysis = serde_json::from_slice(&read(name)?).ok()?;
            let v = read(format!("{id}.vocals.json")).and_then(|b| serde_json::from_slice(&b).ok());
            let c = read(format!("{id}.cues.json")).and_then(|b| serde_json::from_slice(&b).ok());
            Some((a, v, c))
        }).collect();
        learn_sound(songs.iter().map(|s| &s.0));
        let prefs = Prefs::default();
        let (mut kinds, mut q, mut on_cue) = (std::collections::BTreeMap::<String, u32>::new(), Vec::new(), 0);
        for (i, (a, va, ca)) in songs.iter().enumerate() {
            let mut near: Vec<(f32, usize)> = (0..songs.len()).filter(|j| *j != i).map(|j| (score(a, &songs[j].0, &prefs, body_energy(a)).0, j)).collect();
            near.sort_by(|x, y| y.0.total_cmp(&x.0));
            let best = near.iter().take(12).filter_map(|(s, j)| {
                let (b, vb, cb) = &songs[*j];
                plan_with(a, b, &prefs, 0.0, false, (va.as_ref(), vb.as_ref()), (ca.as_ref(), cb.as_ref())).map(|(t, fit)| (s + fit, fit, t))
            }).max_by(|x, y| x.0.total_cmp(&y.0));
            let Some((_, fit, t)) = best else { continue };
            let bars = t.beats as f32 / f32::from(a.meter.max(1));
            let kind = if t.why.contains("build-up") {
                format!("drop blend {}+{}", (t.swap_at * bars).round(), (bars * (1.0 - t.swap_at)).round())
            } else if t.why.contains("picked up") {
                format!("pickup swap {}", t.beats / u32::from(a.meter.max(1)))
            } else if t.style == Style::Cut {
                format!("cut {:?}", t.fx)
            } else {
                format!("{:?} {bars}", t.style)
            };
            *kinds.entry(kind).or_default() += 1;
            q.push(fit);
            on_cue += u32::from(ca.as_ref().is_some_and(|c| c.outs.iter().chain(&c.best_out).any(|o| (o.ms - t.mix_start_ms).abs() < 2_500.0)));
        }
        println!("{} songs: {kinds:?}; mean quality {:.3}; out on a Spotify mix point {on_cue}", songs.len(), q.iter().sum::<f32>() / q.len().max(1) as f32);
    }

    #[test]
    fn blends_on_the_phrase_by_default() {
        let a = cand("a", 125.0, 220.0);
        let b = cand("b", 125.0, 220.0);
        // An instrumental next song: two leads never blend.
        let mut inst = (**b.analysis.as_ref().unwrap()).clone();
        inst.lead.iter_mut().for_each(|v| *v = 0);
        let (aa, bb) = (a.analysis.as_ref().unwrap(), &Arc::new(inst));
        let prefs = Prefs { length: Length::Full, ..Prefs::default() };
        let (t, _) = plan(aa, bb, &prefs, 0.0, false).unwrap();
        assert_eq!(t.style, Style::BassSwap, "{t:?}");
        // The playing song fades after the swap (never swapped on the blend's last bar).
        assert!(t.swap_at <= 0.75 + 1e-3, "{t:?}");
        // Kept for review and read back to play it again: the same plan.
        let back: Transition = serde_json::from_value(serde_json::to_value(&t).unwrap()).unwrap();
        assert_eq!(back, t);
        // On A's phrase boundary, into one of B's phrase starts, the bass swapping on a 4-bar line.
        let at = |bars: &[f64], ms: f64| bars.iter().position(|x| (x - ms).abs() < 1.0).unwrap();
        let i = at(&aa.bar_times_ms(), t.mix_start_ms);
        assert!(aa.phrases.iter().any(|p| p.start_bar as usize == i));
        let j = at(&bb.bar_times_ms(), t.entry_ms);
        assert!(bb.phrases.iter().any(|p| p.start_bar as usize == j));
        let swap_bar = t.swap_at * (t.beats / u32::from(aa.meter)) as f32;
        assert!((swap_bar - swap_bar.round()).abs() < 1e-3 && swap_bar.round() as u32 % 4 == 0, "swap at bar {swap_bar}");
        // B's bass is in by the swap (one bass at all times).
        assert!(bb.bass_at(j + swap_bar.round() as usize) >= 0.3);
        assert_eq!(t.speed, 1.0);
    }

    #[test]
    fn a_soft_groove_goes_to_a_soft_one() {
        use super::super::analysis::tests::groove;
        let mk = |uri: &str, kick: f64, hat: f64, per: f64, drive: f64| {
            let a = analyze(&groove(124.0, 120.0, 220.0, kick, hat, per, drive));
            Candidate { uri: uri.into(), name: uri.into(), artist: uri.into(), analysis: Some(Arc::new(a)) }
        };
        let a = mk("a", 0.35, 0.12, 1.0, 0.0);
        let pool = vec![mk("hard", 1.0, 0.9, 4.0, 6.0), mk("soft", 0.4, 0.14, 1.0, 0.0)];
        let ctx = Context { current: &a, position_ms: 0.0, history: &[], recent_artists: &[], session_progress: 0.3, asap: false };
        let pick = pick_next(&ctx, &pool, &Prefs::default()).expect("pick");
        assert_eq!(pick.uri, "soft", "{:?}", pick.reasons);
        // Into the hard one anyway: it comes in at the soft one's level and rides up.
        let (t, _) = plan(a.analysis.as_ref().unwrap(), pool[0].analysis.as_ref().unwrap(), &Prefs::default(), 0.0, false).unwrap();
        assert!(t.gain_db < -2.0, "{t:?}");
    }

    #[test]
    fn a_wider_tempo_gap_is_ridden_by_both() {
        let a = cand("a", 120.0, 220.0);
        let aa = a.analysis.as_ref().unwrap();
        // The same song, 12.5 % faster (as analyzed).
        let with_bpm = |k: f32| { let mut x = (**aa).clone(); x.bpm = aa.bpm * k; x };
        let bb = with_bpm(1.125);
        let (t, _) = plan(aa, &bb, &Prefs { length: Length::Full, ..Prefs::default() }, 0.0, false).unwrap();
        // They meet in the middle: the playing song half way up, the next one coming in half way
        // down and riding back after the mix, slower than the playing song's ramp.
        let half = 1.125f64.sqrt();
        assert!((t.a_speed - half).abs() < 0.005, "{t:?}");
        assert!((t.speed - 1.0 / half).abs() < 0.01 && t.speed < 1.0, "{t:?}");
        assert!(t.settle_ms > t.pre_glide_ms && t.pre_glide_ms >= 8.0 * 4.0 * 60_000.0 / f64::from(aa.bpm) - 1.0, "{t:?}");
        // Near tempos: the playing song alone, over a gentler ramp for a smaller change.
        let cc = with_bpm(1.02);
        let (t2, _) = plan(aa, &cc, &Prefs { length: Length::Full, ..Prefs::default() }, 0.0, false).unwrap();
        assert!(t2.speed == 1.0 && t2.settle_ms == 0.0 && t2.pre_glide_ms <= t.pre_glide_ms, "{t2:?}");
    }

    #[test]
    fn a_stretched_window_runs_toward_the_end() {
        let a = cand("a", 124.0, 220.0);
        let aa = a.analysis.as_ref().unwrap();
        let p = Prefs { length: Length::Quick, ..Prefs::default() };
        let (from, to) = window(aa, &p, 0.0, false);
        let (from2, to2) = window(aa, &Prefs { stretch: true, ..p.clone() }, 0.0, false);
        assert!(from2 == from && to2 > to + 30_000.0, "{to} {to2}");
    }

    #[test]
    fn rings_widen_from_the_heading() {
        use crate::catalog::mix::Attrs;
        let p = Prefs::default();
        assert_eq!(ring_of(124.0, Some((8, true)), Attrs { bpm: 126.0, camelot: Some((9, true)) }, &p), 0);
        assert_eq!(ring_of(124.0, Some((8, true)), Attrs { bpm: 136.0, camelot: Some((10, true)) }, &p), 1);
        assert_eq!(ring_of(124.0, Some((8, true)), Attrs { bpm: 90.0, camelot: Some((2, false)) }, &p), 2);
        // Double time is near.
        assert_eq!(ring_of(70.0, Some((8, true)), Attrs { bpm: 140.0, camelot: Some((8, true)) }, &p), 0);
    }

    #[test]
    fn cuts_wait_for_the_end_of_a_sung_line() {
        let a = cand("a", 125.0, 220.0);
        let b = cand("b", 125.0, 220.0);
        let (aa, bb) = (a.analysis.as_ref().unwrap(), b.analysis.as_ref().unwrap());
        let prefs = Prefs { styles: vec![Style::Cut], length: Length::Full, ..Prefs::default() };
        let (free, _) = plan_with(aa, bb, &prefs, 0.0, false, (None, None), (None, None)).unwrap();
        // Someone sings across that cut (from a beat before to a bar after): the cut moves off it.
        let step = 50.0;
        let prob: Vec<u8> = (0..(f64::from(aa.duration_ms) / step) as usize)
            .map(|i| { let ms = i as f64 * step; if ms > free.mix_start_ms - 600.0 && ms < free.mix_start_ms + 2_000.0 { 100 } else { 0 } })
            .collect();
        let sung = crate::catalog::mix::Vocals { start_ms: 0.0, step_ms: step, prob };
        let (t, _) = plan_with(aa, bb, &prefs, 0.0, false, (Some(&sung), None), (None, None)).unwrap();
        assert!((t.mix_start_ms - free.mix_start_ms).abs() > 2_000.0, "{} vs {}", t.mix_start_ms, free.mix_start_ms);
        assert!(sung.between(t.mix_start_ms - 250.0, t.mix_start_ms + 250.0) < 0.2);
    }

    #[test]
    fn a_long_set_on_a_short_playlist_replays_the_oldest() {
        let a = cand("a", 125.0, 220.0);
        let pool = vec![cand("b", 125.0, 220.0), cand("c", 125.0, 220.0), cand("d", 125.0, 220.0), cand("e", 125.0, 220.0)];
        // Every song played, the oldest first: only "b" and "c" are past the replay gap.
        let history: Vec<String> = ["b", "c", "d", "e", "a"].map(String::from).to_vec();
        let ctx = Context { current: &a, position_ms: 0.0, history: &history, recent_artists: &[], session_progress: 0.9, asap: false };
        let pick = pick_next(&ctx, &pool, &Prefs::default()).expect("a replay");
        assert!(pick.uri == "b" || pick.uri == "c", "{}", pick.uri);
    }

    #[test]
    fn a_late_start_still_finds_a_mix() {
        let a = cand("a", 125.0, 220.0);
        let b = cand("b", 125.0, 220.0);
        let (aa, bb) = (a.analysis.as_ref().unwrap(), b.analysis.as_ref().unwrap());
        // Past the last phrase start: a cut on the next 4-bar line, as the song is.
        let late = f64::from(aa.audio_end_ms) - 12_000.0;
        let (t, q) = plan(aa, bb, &Prefs::default(), late, false).unwrap();
        assert_eq!(t.style, Style::Cut);
        assert!(t.mix_start_ms > late && t.mix_start_ms < f64::from(aa.audio_end_ms), "{t:?}");
        assert!(q < 0.5 && t.a_speed == 1.0);
        // Nothing at all once the song is out.
        assert!(plan(aa, bb, &Prefs::default(), f64::from(aa.audio_end_ms), false).is_none());
    }

    #[test]
    fn quick_score_prefers_close_tempo_and_key() {
        use crate::catalog::mix::Attrs;
        let p = Prefs::default();
        let near = quick_score(124.0, Some((8, true)), Attrs { bpm: 126.0, camelot: Some((9, true)) }, &p);
        let far = quick_score(124.0, Some((8, true)), Attrs { bpm: 90.0, camelot: Some((2, false)) }, &p);
        assert!(near > 0.8 && far < 0.4, "{near} {far}");
        // Double time counts as a match.
        assert!(quick_score(70.0, None, Attrs { bpm: 140.0, camelot: None }, &p) > 0.75);
    }

    #[test]
    fn clashing_notes_never_blend_long() {
        let a = cand("a", 125.0, 220.0);
        // A semitone away: every note rubs.
        let b = cand("b", 125.0, 233.08);
        let (aa, bb) = (a.analysis.as_ref().unwrap(), b.analysis.as_ref().unwrap());
        let prefs = Prefs { length: Length::Full, harmonic: false, ..Prefs::default() };
        let (t, _) = plan(aa, bb, &prefs, 0.0, false).unwrap();
        match t.style {
            Style::Cut => assert!(matches!(t.fx, OutFx::Riser | OutFx::Filter), "{t:?}"),
            Style::FilterSweep => assert!(t.beats <= 8 * u32::from(aa.meter)),
            s => panic!("{s:?}: {t:?}"),
        }
        // With harmonic mixing the playing song pitches a semitone to meet it, and they blend.
        let (t, _) = plan(aa, bb, &Prefs { length: Length::Full, ..Prefs::default() }, 0.0, false).unwrap();
        assert!(t.a_pitch_semitones.abs() > 0.5, "{t:?}");
    }

    #[test]
    fn blends_only_where_one_song_is_instrumental() {
        let a = cand("a", 125.0, 220.0);
        let b = cand("b", 125.0, 220.0);
        let (aa, bb) = (a.analysis.as_ref().unwrap(), b.analysis.as_ref().unwrap());
        let prefs = Prefs { length: Length::Full, ..Prefs::default() };
        let sung = Vocals { start_ms: 0.0, step_ms: 500.0, prob: vec![90; 400] };
        let quiet = Vocals { start_ms: 0.0, step_ms: 500.0, prob: vec![0; 400] };
        let (t, _) = plan_with(aa, bb, &prefs, 0.0, false, (Some(&sung), Some(&sung)), (None, None)).unwrap();
        // At most the last bar dying away under the next song.
        assert!(t.style == Style::Cut || t.beats <= u32::from(aa.meter) + 1, "two vocals never overlap: {t:?}");
        let blend = plan_with(aa, bb, &prefs, 0.0, false, (Some(&quiet), Some(&sung)), (None, None)).unwrap().0;
        // A blend is allowed now (an outro into the next song), and if so it swaps the bass.
        assert!(matches!(blend.style, Style::Cut | Style::BassSwap | Style::FilterSweep));
        assert_eq!(blend.speed, 1.0);
    }

    #[test]
    fn full_songs_mix_in_the_outro() {
        let a = cand("a", 125.0, 220.0);
        let b = cand("b", 125.0, 220.0);
        let prefs = Prefs { length: Length::Full, ..Prefs::default() };
        let (t, _) = plan(a.analysis.as_ref().unwrap(), b.analysis.as_ref().unwrap(), &prefs, 0.0, false).unwrap();
        assert!(t.mix_start_ms > 60_000.0);
        assert!(t.mix_start_ms + t.length_ms <= 120_000.0);
    }

    #[test]
    fn routes_through_a_bridge_song() {
        let a = cand("a", 100.0, 220.0);
        let bridge = cand("bridge", 112.0, 220.0);
        let target = cand("target", 124.0, 220.0);
        let path = route(&a, &target, std::slice::from_ref(&bridge), &Prefs::default(), false);
        assert_eq!(path.first().map(String::as_str), Some("a"));
        assert_eq!(path.last().map(String::as_str), Some("target"));
        let asap = route(&a, &target, std::slice::from_ref(&bridge), &Prefs::default(), true);
        assert!(asap.len() <= path.len());
    }
}
