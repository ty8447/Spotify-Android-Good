//! Vibe DJ track analysis: tempo, beat grid, downbeats/meter, key (Camelot), loudness, per-bar
//! intensity, 8-bar phrases (intro / body / drop / breakdown / outro), a per-phrase groove (kick
//! and hi-hat pattern over 16 steps) and a coarse timbre vector, all from the PCM the player
//! decodes (44.1 kHz stereo f32), so it works offline on downloaded tracks.
//!
//! Cost: the signal is decimated to 11 025 Hz mono, then one 512-point FFT every 128 samples
//! (onsets, 86 fps) and one 4096-point FFT every 2048 samples (chroma, timbre). A 4-minute track
//! is about 0.15 s of CPU on a phone core on top of its decoding, and the result is ~0.5–3 KB.

use super::fft::Fft;
use base64::Engine as _;
use serde::{Deserialize, Serialize};

pub(crate) const RATE: f32 = 44_100.0;
const DECIM: usize = 4;
const SR: f32 = RATE / DECIM as f32;
const ON_N: usize = 512;
const ON_HOP: usize = 128;
const FPS: f32 = SR / ON_HOP as f32;
const CH_N: usize = 4096;
const CH_HOP: usize = 2048;
const TAPS: usize = 31;
/// Bump when the analysis changes: cached results of older versions are redone.
/// 2: per-bar bass and lead (vocal / melody) activity, phrases aligned to the song's structure.
/// 3: per-bar chroma (the notes playing), so mixes can meet on notes that agree.
/// 4: per-bar texture (what kind of instruments: tonal, sustained, struck, bright).
/// 5: per-bar vibe (how loud, how hard the kick and hats hit, how harsh, how busy).
pub(crate) const VERSION: u32 = 5;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Beats {
    /// A steady grid: beat `i` is at `offset_ms + i * period_ms`.
    Grid { offset_ms: f64, period_ms: f64, count: u32 },
    /// Beats that drift (live drums): deltas in ms from the previous beat (the first from 0).
    List(Vec<u32>),
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub(crate) enum PhraseKind {
    Intro,
    Body,
    Drop,
    Breakdown,
    Outro,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Phrase {
    pub start_bar: u32,
    pub bars: u32,
    pub kind: PhraseKind,
    /// Mean intensity 0–255.
    pub intensity: u8,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Analysis {
    pub v: u32,
    pub duration_ms: u32,
    pub bpm: f32,
    pub beats: Beats,
    /// Beats per bar (3 or 4).
    pub meter: u8,
    /// Index of the first downbeat in the beat list.
    pub first_downbeat: u32,
    /// Pitch class of the tonic (0 = C) and mode.
    pub key: u8,
    pub minor: bool,
    pub key_confidence: f32,
    pub loudness_db: f32,
    /// Per bar (from the first downbeat), 0–255.
    pub intensity: Vec<u8>,
    pub phrases: Vec<Phrase>,
    /// Per phrase, 16 kick steps then 16 hi-hat steps (0–255), base64.
    pub groove: String,
    pub timbre: Vec<f32>,
    /// The song's sound fingerprint, for telling genres and instrument palettes apart: the mean
    /// and spread of 12 mel-cepstral coefficients (the spectral envelope's shape: an 808 against a
    /// guitar against a synth pad), then the peak-to-valley contrast of 7 octave bands (tones
    /// against noise). Empty in analyses made before it (they're redone in the background).
    #[serde(default)]
    pub sound: Vec<f32>,
    pub audio_start_ms: u32,
    pub audio_end_ms: u32,
    /// Per bar, 0–255: the low end (kick and bassline, 40–150 Hz) against the song's loudest bars.
    /// Near 0 is a break: the bass is out.
    #[serde(default)]
    pub bass: Vec<u8>,
    /// Per bar, 0–255: lead activity (vocals and melodies: mid-range onsets between the beats)
    /// against the song's busiest bars. Near 0 is drums-only / instrumental.
    #[serde(default)]
    pub lead: Vec<u8>,
    /// Per bar, 12 pitch-class strengths (C first, 0–255, the bar's strongest 255), base64.
    #[serde(default)]
    pub chroma: String,
    /// Per bar, the instruments' texture ([`TEXTURE`] values, 0–255 each), base64.
    #[serde(default)]
    pub texture: String,
    /// The texture of the song's body (its bars with bass in), for choosing songs.
    #[serde(default)]
    pub texture_mean: Vec<f32>,
    /// Per bar, the drums' and mix's vibe ([`VIBE`] values, 0–255 each), base64.
    #[serde(default)]
    pub vibe: String,
    /// The vibe of the song's body.
    #[serde(default)]
    pub vibe_mean: Vec<f32>,
}

/// How a bar feels, on scales that compare between songs (each 0–1): loudness (−50…−5 dBFS), punch
/// (how hard the kick hits), hats (how hard the hats and snares hit), harshness (noisy energy above
/// 2 kHz: distortion, crashes, bright claps) and busyness (hits per beat).
pub(crate) const VIBE: usize = 5;

/// How well two vibes meet (0–1): a quiet groove into a hard one hurts more than the reverse, and
/// harshness and punch most. `lift`: the change is the point (a riser into the next song's drop),
/// so going up costs less.
pub(crate) fn vibe_meet(from: &[f32], to: &[f32], lift: bool) -> f32 {
    const W: [f32; VIBE] = [1.0, 1.3, 1.1, 1.5, 0.8];
    if from.len() < VIBE || to.len() < VIBE {
        return 0.7;
    }
    let up = if lift { 1.0 } else { 1.6 };
    let d: f32 = (0..VIBE).map(|i| W[i] * (to[i] - from[i]).abs() * if to[i] > from[i] { up } else { 1.0 }).sum::<f32>() / W.iter().sum::<f32>();
    (1.0 - 2.2 * d).clamp(0.0, 1.0)
}

/// What a bar's instruments sound like, comparable between songs (each 0–1):
/// * tone: how pitched the mid range is (synths, keys, voices) rather than noisy (distortion, drums);
/// * sustain: notes that hold (pads, strings, synth leads) rather than die away (piano, mallets, plucks);
/// * attacks: new mid-range notes struck per beat (a xylophone or piano line rather than a pad);
/// * brightness: where the spectrum's weight sits.
pub(crate) const TEXTURE: usize = 4;

/// How alike two textures are (0–1); sustain and attacks tell instruments apart most.
pub(crate) fn texture_similarity(a: &[f32], b: &[f32]) -> f32 {
    const W: [f32; TEXTURE] = [1.0, 1.4, 1.2, 0.8];
    if a.len() < TEXTURE || b.len() < TEXTURE {
        return 0.75;
    }
    let d: f32 = (0..TEXTURE).map(|i| W[i] * (a[i] - b[i]).abs()).sum::<f32>() / W.iter().sum::<f32>();
    (1.0 - 2.0 * d).clamp(0.0, 1.0)
}

impl Analysis {
    /// The bass level of `bar` (0–1; 0.5 when unknown).
    pub(crate) fn bass_at(&self, bar: usize) -> f32 {
        self.bass.get(bar).map_or(0.5, |v| f32::from(*v) / 255.0)
    }

    /// The lead (vocal / melody) activity of `bar` (0–1; 0.5 when unknown).
    pub(crate) fn lead_at(&self, bar: usize) -> f32 {
        // Past the last bar: nothing sung (0.5 only when the analysis has no leads at all).
        if self.lead.is_empty() {
            return 0.5;
        }
        self.lead.get(bar).map_or(0.0, |v| f32::from(*v) / 255.0)
    }

    /// The mean texture of `bars` (`None` when unknown).
    pub(crate) fn texture_over(&self, bars: std::ops::Range<usize>) -> Option<[f32; TEXTURE]> {
        let bytes = base64::engine::general_purpose::STANDARD_NO_PAD.decode(&self.texture).ok()?;
        let rows: Vec<&[u8]> = bytes.chunks_exact(TEXTURE).skip(bars.start).take(bars.len()).collect();
        (!rows.is_empty()).then(|| std::array::from_fn(|i| rows.iter().map(|r| f32::from(r[i]) / 255.0).sum::<f32>() / rows.len() as f32))
    }

    /// The mean vibe of `bars` (empty when unknown).
    pub(crate) fn vibe_over(&self, bars: std::ops::Range<usize>) -> Vec<f32> {
        let Ok(bytes) = base64::engine::general_purpose::STANDARD_NO_PAD.decode(&self.vibe) else { return Vec::new() };
        let rows: Vec<&[u8]> = bytes.chunks_exact(VIBE).skip(bars.start).take(bars.len()).collect();
        if rows.is_empty() {
            return Vec::new();
        }
        (0..VIBE).map(|i| rows.iter().map(|r| f32::from(r[i]) / 255.0).sum::<f32>() / rows.len() as f32).collect()
    }

    /// Each bar's pitch-class profile (0–1), empty when unknown.
    pub(crate) fn chroma_bars(&self) -> Vec<[f32; 12]> {
        let bytes = base64::engine::general_purpose::STANDARD_NO_PAD.decode(&self.chroma).unwrap_or_default();
        bytes.chunks_exact(12).map(|c| std::array::from_fn(|i| f32::from(c[i]) / 255.0)).collect()
    }

    /// The phrase containing `bar`.
    pub(crate) fn phrase_of(&self, bar: usize) -> Option<&Phrase> {
        self.phrases.iter().rev().find(|p| p.start_bar as usize <= bar)
    }
    pub(crate) fn beat_times_ms(&self) -> Vec<f64> {
        match &self.beats {
            Beats::Grid { offset_ms, period_ms, count } => {
                (0..*count).map(|i| offset_ms + f64::from(i) * period_ms).collect()
            }
            Beats::List(deltas) => {
                let mut t = 0.0;
                deltas.iter().map(|d| {
                    t += f64::from(*d);
                    t
                }).collect()
            }
        }
    }

    /// Start of each bar in ms (bar 0 starts at the first downbeat).
    /// The beats between `from_ms` and `to_ms` on a straight line: their period and how far they
    /// stray from it (RMS, ms). None: a steady grid, or too few beats to tell.
    fn fit_beats(&self, from_ms: f64, to_ms: f64) -> Option<(f64, f64)> {
        if matches!(self.beats, Beats::Grid { .. }) {
            return None;
        }
        let t: Vec<f64> = self.beat_times_ms().into_iter().filter(|x| *x >= from_ms && *x <= to_ms).collect();
        if t.len() < 8 {
            return None;
        }
        let n = t.len() as f64;
        let xm = (n - 1.0) / 2.0;
        let ym = t.iter().sum::<f64>() / n;
        let sxx: f64 = (0..t.len()).map(|i| (i as f64 - xm).powi(2)).sum();
        let k = t.iter().enumerate().map(|(i, y)| (i as f64 - xm) * (y - ym)).sum::<f64>() / sxx;
        let rms = (t.iter().enumerate().map(|(i, y)| (y - (ym + k * (i as f64 - xm))).powi(2)).sum::<f64>() / n).sqrt();
        Some((k, rms))
    }

    /// Whether the beats between `from_ms` and `to_ms` keep one tempo (within 20 ms of a straight
    /// line), as a blend at one speed needs. Most tracked beats do over a few bars; live drums that
    /// drift don't.
    pub(crate) fn steady_over(&self, from_ms: f64, to_ms: f64) -> bool {
        self.steady_within(from_ms, to_ms, 20.0)
    }

    /// [`Self::steady_over`] within `rms_ms` of a straight line.
    pub(crate) fn steady_within(&self, from_ms: f64, to_ms: f64, rms_ms: f64) -> bool {
        self.fit_beats(from_ms, to_ms).is_none_or(|(_, rms)| rms < rms_ms)
    }

    /// The tempo between `from_ms` and `to_ms`: tracked beats can sit a little off the song's
    /// overall tempo there, which drifts a long blend apart.
    pub(crate) fn local_bpm(&self, from_ms: f64, to_ms: f64) -> f32 {
        self.fit_beats(from_ms, to_ms).filter(|(k, _)| *k > 200.0 && *k < 2000.0).map_or(self.bpm, |(k, _)| (60_000.0 / k) as f32)
    }

    pub(crate) fn bar_times_ms(&self) -> Vec<f64> {
        let beats = self.beat_times_ms();
        beats.iter().skip(self.first_downbeat as usize).step_by(self.meter.max(1) as usize).copied().collect()
    }

    pub(crate) fn camelot(&self) -> String {
        camelot(self.key, self.minor)
    }

    /// The rhythm's subdivision around `bar` (None: no drums to tell): the hats (0 quarter notes,
    /// 1 eighths, 2 sixteenths) and the kick (log2 of its hits a bar: 2 is four on the floor), from
    /// the phrase's 16-step pattern. Songs mix well that share it; sixteenths over quarter notes
    /// clatter.
    pub(crate) fn pulse_at(&self, bar: usize) -> Option<(f32, f32)> {
        let i = self.phrases.iter().rposition(|p| p.start_bar as usize <= bar)?;
        let g = self.groove_of(i)?;
        let v = self.vibe_over(bar..bar + 4);
        if v.get(1).zip(v.get(2)).is_some_and(|(k, h)| *k < 0.15 && *h < 0.15) {
            return None;
        }
        // Hits a bar (steps over half the loudest): 4 a beat apart, 8 eighths, 16 sixteenths,
        // wherever in the beat they fall (offbeat hats count as one a beat).
        let hits = |steps: &[u8]| steps.iter().filter(|v| **v > 127).count().max(1) as f32;
        Some(((hits(&g[16..]) / 4.0).log2().clamp(0.0, 2.0), hits(&g[..16]).log2().min(3.0)))
    }

    pub(crate) fn groove_of(&self, phrase: usize) -> Option<Vec<u8>> {
        let bytes = base64::engine::general_purpose::STANDARD_NO_PAD.decode(&self.groove).ok()?;
        bytes.get(phrase * 32..phrase * 32 + 32).map(<[u8]>::to_vec)
    }

    /// Mean intensity 0–1 between two times.
    pub(crate) fn intensity_between(&self, from_ms: f64, to_ms: f64) -> f32 {
        let bars = self.bar_times_ms();
        let picked: Vec<f32> = bars
            .iter()
            .enumerate()
            .filter(|(_, t)| **t >= from_ms - 1.0 && **t < to_ms)
            .filter_map(|(i, _)| self.intensity.get(i).map(|v| f32::from(*v) / 255.0))
            .collect();
        if picked.is_empty() {
            let all: f32 = self.intensity.iter().map(|v| f32::from(*v)).sum();
            return all / (self.intensity.len().max(1) as f32 * 255.0);
        }
        picked.iter().sum::<f32>() / picked.len() as f32
    }
}

/// Camelot wheel notation (C major = 8B, A minor = 8A).
pub(crate) fn camelot(key: u8, minor: bool) -> String {
    format!("{}{}", camelot_number(key, minor), if minor { 'A' } else { 'B' })
}

/// The Camelot wheel number (1–12) of a key.
pub(crate) fn camelot_number(key: u8, minor: bool) -> u8 {
    let major_pc = if minor { (key + 3) % 12 } else { key % 12 };
    (major_pc * 7 % 12 + 7) % 12 + 1
}

const NAMES: [&str; 12] = ["C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B"];

pub(crate) fn key_name(key: u8, minor: bool) -> String {
    format!("{}{}", NAMES[usize::from(key % 12)], if minor { "m" } else { "" })
}

struct OnsetFrame {
    flux: f32,
    low: f32,
    high: f32,
    rms: f32,
    /// Low-end energy (43–150 Hz).
    low_e: f32,
    /// Tonal mid-range energy (300–2 500 Hz, times one minus its spectral flatness): voices and
    /// leads count, noisy hats and claps hardly.
    mid: f32,
    /// One minus the mid range's spectral flatness.
    tone: f32,
    /// Rise of the mid range's (log) spectrum: struck notes.
    mid_flux: f32,
    /// Spectral centroid over Nyquist.
    bright: f32,
    /// Share of the power above 2 kHz, times how noise-like it is there.
    harsh: f32,
}

pub(crate) struct Analyzer {
    fir: Vec<f32>,
    hist: Vec<f32>,
    hist_pos: usize,
    phase: usize,
    mono: Vec<f32>,
    on_pos: usize,
    ch_pos: usize,
    on_fft: Fft,
    ch_fft: Fft,
    on_prev: Vec<f32>,
    on_mag: Vec<f32>,
    ch_mag: Vec<f32>,
    frames: Vec<OnsetFrame>,
    chroma: [f64; 12],
    /// Per chroma frame (one every `CH_HOP` samples), its normalized pitch-class profile.
    ch_frames: Vec<[f32; 12]>,
    bands: [f64; 8],
    centroid: f64,
    weight: f64,
    frames_in: u64,
    pc_of_bin: Vec<i8>,
    band_of_bin: Vec<i8>,
    /// Mel filters over the chroma transform's bins: first bin and weights.
    mel: Vec<(usize, Vec<f32>)>,
    /// MFCC 1..=12 sums and squared sums over frames, and the frame count.
    mfcc_sum: [f64; 12],
    mfcc_sq: [f64; 12],
    mfcc_n: f64,
    /// Octave bands' bin ranges and their summed contrast.
    oct: Vec<(usize, usize)>,
    contrast: [f64; 7],
}

/// Mel filters (`MELS` of them, 40 Hz to Nyquist) over `bins` FFT bins of `bin_hz` each.
const MELS: usize = 24;

fn mel_filters(bins: usize, bin_hz: f32) -> Vec<(usize, Vec<f32>)> {
    let mel = |f: f32| 2595.0 * (1.0 + f / 700.0).log10();
    let hz = |m: f32| 700.0 * (10f32.powf(m / 2595.0) - 1.0);
    let (lo, hi) = (mel(40.0), mel(SR / 2.0));
    let edges: Vec<f32> = (0..MELS + 2).map(|i| hz(lo + (hi - lo) * i as f32 / (MELS + 1) as f32) / bin_hz).collect();
    (0..MELS)
        .map(|m| {
            let (a, c, b) = (edges[m], edges[m + 1], edges[m + 2]);
            let first = a.ceil() as usize;
            let last = (b.floor() as usize).min(bins - 1);
            let w = (first..=last.max(first)).map(|k| {
                let k = k as f32;
                if k <= c { (k - a) / (c - a).max(1e-6) } else { (b - k) / (b - c).max(1e-6) }.max(0.0)
            });
            (first, w.collect())
        })
        .collect()
}

impl Default for Analyzer {
    fn default() -> Self {
        Self::new()
    }
}

impl Analyzer {
    pub(crate) fn new() -> Self {
        // Windowed-sinc low pass at 4.6 kHz for the 4:1 decimation.
        let fc = 4_600.0 / RATE;
        let m = (TAPS - 1) as f32 / 2.0;
        let mut fir: Vec<f32> = (0..TAPS)
            .map(|i| {
                let x = i as f32 - m;
                let sinc = if x == 0.0 { 2.0 * fc } else { (std::f32::consts::TAU * fc * x).sin() / (std::f32::consts::PI * x) };
                sinc * (0.54 - 0.46 * (std::f32::consts::TAU * i as f32 / (TAPS - 1) as f32).cos())
            })
            .collect();
        let sum: f32 = fir.iter().sum();
        fir.iter_mut().for_each(|v| *v /= sum);
        let bin_hz = SR / CH_N as f32;
        let pc_of_bin = (0..=CH_N / 2)
            .map(|k| {
                let f = k as f32 * bin_hz;
                if !(65.0..=2_100.0).contains(&f) {
                    return -1;
                }
                let midi = 69.0 + 12.0 * (f / 440.0).log2();
                (midi.round() as i32).rem_euclid(12) as i8
            })
            .collect();
        const EDGES: [f32; 9] = [40.0, 100.0, 200.0, 400.0, 800.0, 1_600.0, 3_200.0, 4_600.0, 5_512.0];
        let band_of_bin = (0..=CH_N / 2)
            .map(|k| {
                let f = k as f32 * bin_hz;
                EDGES.windows(2).position(|w| f >= w[0] && f < w[1]).map_or(-1, |b| b as i8)
            })
            .collect();
        let oct = [50.0f32, 100.0, 200.0, 400.0, 800.0, 1_600.0, 3_200.0, 5_500.0]
            .windows(2)
            .map(|w| ((w[0] / bin_hz) as usize, ((w[1] / bin_hz) as usize).min(CH_N / 2)))
            .collect();
        Self {
            mel: mel_filters(CH_N / 2 + 1, bin_hz),
            mfcc_sum: [0.0; 12],
            mfcc_sq: [0.0; 12],
            mfcc_n: 0.0,
            oct,
            contrast: [0.0; 7],
            fir,
            hist: vec![0.0; TAPS],
            hist_pos: 0,
            phase: 0,
            mono: Vec::with_capacity(CH_N * 4),
            on_pos: 0,
            ch_pos: 0,
            on_fft: Fft::new(ON_N),
            ch_fft: Fft::new(CH_N),
            on_prev: vec![0.0; ON_N / 2 + 1],
            on_mag: vec![0.0; ON_N / 2 + 1],
            ch_mag: vec![0.0; CH_N / 2 + 1],
            frames: Vec::new(),
            chroma: [0.0; 12],
            ch_frames: Vec::new(),
            bands: [0.0; 8],
            centroid: 0.0,
            weight: 0.0,
            frames_in: 0,
            pc_of_bin,
            band_of_bin,
        }
    }

    /// Duration of the PCM pushed so far.
    pub(crate) fn pushed_ms(&self) -> u64 {
        self.frames_in * 1000 / RATE as u64
    }

    /// Interleaved stereo 44.1 kHz samples.
    pub(crate) fn push(&mut self, interleaved: &[f32]) {
        for frame in interleaved.chunks_exact(2) {
            self.hist[self.hist_pos] = 0.5 * (frame[0] + frame[1]);
            self.hist_pos = (self.hist_pos + 1) % TAPS;
            self.phase += 1;
            if self.phase == DECIM {
                self.phase = 0;
                let mut acc = 0.0;
                for (i, c) in self.fir.iter().enumerate() {
                    acc += c * self.hist[(self.hist_pos + i) % TAPS];
                }
                self.mono.push(acc);
            }
        }
        self.frames_in += (interleaved.len() / 2) as u64;
        self.process();
    }

    fn process(&mut self) {
        while self.on_pos + ON_N <= self.mono.len() {
            let start = self.on_pos;
            self.on_fft.magnitudes(&self.mono[start..start + ON_N], &mut self.on_mag);
            let rms = (self.mono[start..start + ON_N].iter().map(|v| v * v).sum::<f32>() / ON_N as f32).sqrt();
            // Flux per octave band, averaged within the band so the many high bins (hats) don't
            // outweigh the few low ones (kick) in the beat envelope.
            let (mut flux, mut low, mut high, mut low_e, mut mid_flux) = (0.0, 0.0, 0.0, 0.0, 0.0);
            let (mut c_num, mut c_den) = (0.0f32, 0.0f32);
            let mut band_sum = 0.0;
            let mut band_end = 4;
            let mut band_len = 0;
            for k in 1..self.on_mag.len() {
                let v = (1.0 + 100.0 * self.on_mag[k]).ln();
                let d = (v - self.on_prev[k]).max(0.0);
                self.on_prev[k] = v;
                band_sum += d;
                band_len += 1;
                if k + 1 == band_end || k + 1 == self.on_mag.len() {
                    flux += band_sum / band_len as f32;
                    band_sum = 0.0;
                    band_len = 0;
                    band_end *= 2;
                }
                c_num += k as f32 * self.on_mag[k];
                c_den += self.on_mag[k];
                if (14..=116).contains(&k) {
                    mid_flux += d;
                }
                // 21.5 Hz bins: kick below 150 Hz, hats above 3.5 kHz (Nyquist is 5.5 kHz).
                if k <= 7 {
                    low += d;
                    if k >= 2 {
                        low_e += self.on_mag[k] * self.on_mag[k];
                    }
                } else if k >= 163 {
                    high += d;
                }
            }
            // Tonality of the mid range: 1 − flatness (geometric over arithmetic mean power).
            let band = &self.on_mag[14..=116];
            let (mut ln_sum, mut pow_sum) = (0.0f32, 0.0f32);
            for m in band {
                let p = m * m + 1e-12;
                ln_sum += p.ln();
                pow_sum += p;
            }
            let count = band.len() as f32;
            let flatness = ((ln_sum / count).exp() / (pow_sum / count)).clamp(0.0, 1.0);
            let mid = pow_sum * (1.0 - flatness);
            let bright = c_num / c_den.max(1e-9) / self.on_mag.len() as f32;
            // Above 2 kHz (bin 93): its share of the power, and its flatness (noise rather than tones).
            let top = &self.on_mag[93..];
            let (mut t_ln, mut t_pow) = (0.0f32, 0.0f32);
            for m in top {
                let p = m * m + 1e-12;
                t_ln += p.ln();
                t_pow += p;
            }
            let all: f32 = self.on_mag.iter().map(|m| m * m).sum::<f32>() + 1e-12;
            let t_flat = ((t_ln / top.len() as f32).exp() / (t_pow / top.len() as f32)).clamp(0.0, 1.0);
            let harsh = t_pow / all * (0.3 + 0.7 * t_flat);
            self.frames.push(OnsetFrame { flux, low, high, rms, low_e, mid, tone: 1.0 - flatness, mid_flux: mid_flux / 103.0, bright, harsh });
            self.on_pos += ON_HOP;
        }
        while self.ch_pos + CH_N <= self.mono.len() {
            let start = self.ch_pos;
            self.ch_fft.magnitudes(&self.mono[start..start + CH_N], &mut self.ch_mag);
            let energy: f32 = self.ch_mag.iter().map(|m| m * m).sum();
            let mut frame = [0.0f32; 12];
            if energy > 1e-6 {
                let w = f64::from(energy.sqrt());
                let mut chroma = [0.0f64; 12];
                let mut bands = [0.0f64; 8];
                let (mut num, mut den) = (0.0f64, 0.0f64);
                for (k, m) in self.ch_mag.iter().enumerate() {
                    let m = f64::from(*m);
                    if let Ok(pc) = usize::try_from(self.pc_of_bin[k]) {
                        chroma[pc] += m;
                    }
                    if let Ok(b) = usize::try_from(self.band_of_bin[k]) {
                        bands[b] += m * m;
                    }
                    num += k as f64 * m;
                    den += m;
                }
                let cs: f64 = chroma.iter().sum::<f64>().max(1e-9);
                let bs: f64 = bands.iter().sum::<f64>().max(1e-12);
                for i in 0..12 {
                    self.chroma[i] += w * chroma[i] / cs;
                    frame[i] = (chroma[i] / cs) as f32;
                }
                for i in 0..8 {
                    self.bands[i] += w * bands[i] / bs;
                }
                self.centroid += w * (num / den.max(1e-9)) / (CH_N / 2) as f64;
                self.weight += w;
                self.sound_frame();
            }
            self.ch_frames.push(frame);
            self.ch_pos += CH_HOP;
        }
        // Keep what the next frames of both transforms still need.
        let keep_from = self.on_pos.min(self.ch_pos);
        if keep_from > CH_N * 2 {
            self.mono.drain(..keep_from);
            self.on_pos -= keep_from;
            self.ch_pos -= keep_from;
        }
    }

    /// The sound fingerprint's share of one chroma frame (in `ch_mag`): its MFCCs (log mel
    /// energies through a DCT) and the contrast of each octave band.
    fn sound_frame(&mut self) {
        let mut logs = [0.0f32; MELS];
        for (i, (first, w)) in self.mel.iter().enumerate() {
            let e: f32 = w.iter().enumerate().map(|(j, w)| w * self.ch_mag.get(first + j).map_or(0.0, |m| m * m)).sum();
            logs[i] = (e + 1e-10).ln();
        }
        for c in 1..=12 {
            let v: f32 = logs.iter().enumerate().map(|(i, l)| l * (std::f32::consts::PI * c as f32 * (i as f32 + 0.5) / MELS as f32).cos()).sum::<f32>() / MELS as f32;
            self.mfcc_sum[c - 1] += f64::from(v);
            self.mfcc_sq[c - 1] += f64::from(v * v);
        }
        self.mfcc_n += 1.0;
        let mut band = Vec::new();
        for (i, &(a, b)) in self.oct.iter().enumerate() {
            band.clear();
            band.extend_from_slice(&self.ch_mag[a..b.max(a + 1)]);
            band.sort_by(f32::total_cmp);
            let q = (band.len() / 5).max(1);
            let valley = band[..q].iter().sum::<f32>() / q as f32;
            let peak = band[band.len() - q..].iter().sum::<f32>() / q as f32;
            self.contrast[i] += f64::from((peak + 1e-6).ln() - (valley + 1e-6).ln());
        }
    }

    /// The analysis of everything pushed, `None` for audio too short or silent to analyze.
    pub(crate) fn finish(self, duration_ms: u32) -> Option<Analysis> {
        let n = self.frames.len();
        if n < (FPS * 20.0) as usize {
            return None;
        }
        let frame_ms = |i: f64| (i * ON_HOP as f64 + ON_N as f64 / 2.0) * 1000.0 / f64::from(SR);
        let audible: Vec<usize> = (0..n).filter(|&i| self.frames[i].rms > 0.003).collect();
        let (first, last) = (*audible.first()?, *audible.last()?);
        let loud_power: f32 = audible.iter().map(|&i| self.frames[i].rms.powi(2)).sum::<f32>() / audible.len() as f32;
        let loudness_db = 10.0 * loud_power.max(1e-10).log10();

        // Onset envelope, mean-removed and scaled to unit deviation.
        let raw: Vec<f32> = self.frames.iter().map(|f| f.flux).collect();
        let env = normalized(&highpass(&raw, (FPS * 0.5) as usize));

        let period = tempo_period(&env)?;
        let beats = track_beats(&env, period);
        if beats.len() < 16 {
            return None;
        }
        let beat_ms: Vec<f64> = beats.iter().map(|b| frame_ms(*b as f64)).collect();
        let (offset, step, resid) = fit_grid(&beat_ms);
        let bpm = (60_000.0 / step) as f32;
        let beats_out = if resid < 15.0 {
            // Extend the grid over the audible part (the tracker may stop short of the edges).
            let mut off = offset;
            while off - step >= frame_ms(first as f64) - step * 0.5 {
                off -= step;
            }
            let count = ((frame_ms(last as f64) - off) / step).floor().max(0.0) as u32 + 1;
            Beats::Grid { offset_ms: off, period_ms: step, count }
        } else {
            let mut prev = 0.0;
            Beats::List(beat_ms.iter().map(|t| {
                let d = (t - prev).round().max(0.0) as u32;
                prev = *t;
                d
            }).collect())
        };
        let times = match &beats_out {
            Beats::Grid { offset_ms, period_ms, count } => (0..*count).map(|i| offset_ms + f64::from(i) * period_ms).collect(),
            Beats::List(_) => beat_ms.clone(),
        };
        let at = |t: f64| -> usize { ((t * f64::from(SR) / 1000.0 - ON_N as f64 / 2.0) / ON_HOP as f64).round().clamp(0.0, (n - 1) as f64) as usize };
        let low_at: Vec<f32> = times
            .iter()
            .map(|t| {
                let c = at(*t);
                (c.saturating_sub(2)..=(c + 2).min(n - 1)).map(|i| self.frames[i].low).fold(0.0, f32::max)
            })
            .collect();
        let meter = if contrast(&low_at, 3).0 > 1.3 * contrast(&low_at, 4).0 { 3 } else { 4 };
        let first_downbeat = contrast(&low_at, meter).1 as u32;

        // Bars, intensity and phrases.
        let bars: Vec<f64> = times.iter().skip(first_downbeat as usize).step_by(meter).copied().collect();
        let bar_len = step * f64::from(meter as u32);
        let mut flux_sorted: Vec<f32> = audible.iter().map(|&i| self.frames[i].flux).collect();
        flux_sorted.sort_by(f32::total_cmp);
        let flux_ref = flux_sorted[flux_sorted.len() * 9 / 10].max(1e-6);
        let mut intensity = Vec::with_capacity(bars.len());
        let mut grooves = Vec::with_capacity(bars.len());
        for t in &bars {
            let (a, b) = (at(*t), at(t + bar_len).max(at(*t) + 1));
            let span = &self.frames[a..b.min(n)];
            if span.is_empty() {
                break;
            }
            let p = span.iter().map(|f| f.rms * f.rms).sum::<f32>() / span.len() as f32;
            let db = 10.0 * p.max(1e-10).log10();
            let loud = ((db + 32.0) / 26.0).clamp(0.0, 1.0);
            let dens = (span.iter().map(|f| f.flux).sum::<f32>() / span.len() as f32 / flux_ref).clamp(0.0, 1.0);
            intensity.push(((0.65 * loud + 0.35 * dens) * 255.0).round() as u8);
            let mut g = [0.0f32; 32];
            for s in 0..16 {
                let st = at(t + bar_len * s as f64 / 16.0);
                let en = at(t + bar_len * (s + 1) as f64 / 16.0).max(st + 1).min(n);
                for f in &self.frames[st.min(n - 1)..en] {
                    g[s] = g[s].max(f.low);
                    g[16 + s] = g[16 + s].max(f.high);
                }
            }
            grooves.push(g);
        }
        // Per bar: bass energy, and lead activity = tonal mid-range energy above the song's own
        // floor (its pads and chords play all through; voices and leads come and go).
        let mut bass_raw = Vec::with_capacity(intensity.len());
        let mut lead_raw = Vec::with_capacity(intensity.len());
        for t in bars.iter().take(intensity.len()) {
            let (a, b) = (at(*t), at(t + bar_len).max(at(*t) + 1).min(n));
            let span = &self.frames[a..b];
            bass_raw.push(span.iter().map(|f| f.low_e).sum::<f32>() / span.len().max(1) as f32);
            lead_raw.push(span.iter().map(|f| f.mid).sum::<f32>() / span.len().max(1) as f32);
        }
        let mut floor: Vec<f32> = lead_raw.clone();
        floor.sort_by(f32::total_cmp);
        let floor = floor.get(floor.len() / 5).copied().unwrap_or(0.0);
        lead_raw.iter_mut().for_each(|v| *v = (*v - floor).max(0.0));
        let scale = |v: &[f32]| -> Vec<u8> {
            let mut s: Vec<f32> = v.to_vec();
            s.sort_by(f32::total_cmp);
            let top = s.get(s.len() * 9 / 10).copied().unwrap_or(1.0).max(1e-9);
            v.iter().map(|x| ((x / top).clamp(0.0, 1.0) * 255.0).round() as u8).collect()
        };
        let bass = scale(&bass_raw);
        let lead = scale(&lead_raw);
        // Per bar: the texture (see TEXTURE), on absolute scales so songs compare.
        let beats_per_bar = meter.max(1) as f64;
        let mut texture = Vec::with_capacity(intensity.len() * TEXTURE);
        let mut body: Vec<[f32; TEXTURE]> = Vec::new();
        for (i, t) in bars.iter().take(intensity.len()).enumerate() {
            let (a, b) = (at(*t), at(t + bar_len).max(at(*t) + 1).min(n));
            let span = &self.frames[a.min(n.saturating_sub(1))..b];
            let len = span.len().max(1) as f32;
            let tone = span.iter().map(|f| f.tone).sum::<f32>() / len;
            let mut mids: Vec<f32> = span.iter().map(|f| f.mid).collect();
            mids.sort_by(f32::total_cmp);
            let mean_mid = mids.iter().sum::<f32>() / len;
            let sustain = (mids.get(mids.len() / 5).copied().unwrap_or(0.0) / mean_mid.max(1e-9)).clamp(0.0, 1.0);
            // Struck notes: mid-range flux peaks over 1.6 × the bar's mean, per beat (4 = 1).
            let mf = span.iter().map(|f| f.mid_flux).sum::<f32>() / len;
            let peaks = span.windows(3).filter(|w| w[1].mid_flux > w[0].mid_flux && w[1].mid_flux >= w[2].mid_flux && w[1].mid_flux > 1.6 * mf).count();
            let attacks = (peaks as f64 / beats_per_bar / 4.0).clamp(0.0, 1.0) as f32;
            let bright = (span.iter().map(|f| f.bright).sum::<f32>() / len * 2.5).clamp(0.0, 1.0);
            let row = [tone, sustain, attacks, bright];
            if bass.get(i).is_some_and(|b| *b > 100) {
                body.push(row);
            }
            texture.extend(row.iter().map(|v| (v * 255.0).round() as u8));
        }
        // Per bar: the vibe (see VIBE), each soft-scaled (x / (x + typical)) so nothing saturates.
        let soft = |x: f32, k: f32| x / (x + k);
        let pct = |v: &mut Vec<f32>, q: f32| -> f32 {
            v.sort_by(f32::total_cmp);
            v.get(((v.len() as f32 - 1.0) * q) as usize).copied().unwrap_or(0.0)
        };
        let mut vibe = Vec::with_capacity(intensity.len() * VIBE);
        let mut vibe_body: Vec<[f32; VIBE]> = Vec::new();
        for (i, t) in bars.iter().take(intensity.len()).enumerate() {
            let (a, b) = (at(*t), at(t + bar_len).max(at(*t) + 1).min(n));
            let span = &self.frames[a.min(n.saturating_sub(1))..b];
            let len = span.len().max(1) as f32;
            let rms = (span.iter().map(|f| f.rms * f.rms).sum::<f32>() / len).sqrt();
            let loud = ((20.0 * rms.max(1e-6).log10() + 50.0) / 45.0).clamp(0.0, 1.0);
            let punch = soft(pct(&mut span.iter().map(|f| f.low).collect(), 0.9), 4.0);
            let hats = soft(pct(&mut span.iter().map(|f| f.high / 94.0).collect(), 0.9), 0.4);
            let harsh = soft(span.iter().map(|f| f.harsh).sum::<f32>() / len, 0.012);
            let mf = span.iter().map(|f| f.flux).sum::<f32>() / len;
            let hits = span.windows(3).filter(|w| w[1].flux > w[0].flux && w[1].flux >= w[2].flux && w[1].flux > 1.4 * mf).count();
            let busy = soft((hits as f64 / beats_per_bar) as f32, 1.5);
            let row = [loud, punch, hats, harsh, busy];
            if bass.get(i).is_some_and(|b| *b > 100) {
                vibe_body.push(row);
            }
            vibe.extend(row.iter().map(|v| (v * 255.0).round() as u8));
        }
        let vibe_mean: Vec<f32> = if vibe_body.is_empty() { Vec::new() } else { (0..VIBE).map(|k| vibe_body.iter().map(|r| r[k]).sum::<f32>() / vibe_body.len() as f32).collect() };
        let texture_mean: Vec<f32> = if body.is_empty() { Vec::new() } else { (0..TEXTURE).map(|k| body.iter().map(|r| r[k]).sum::<f32>() / body.len() as f32).collect() };
        // Per bar: the notes playing (chroma frames averaged, the strongest pitch class 255).
        let cn = self.ch_frames.len();
        let ch_at = |t: f64| ((t * f64::from(SR) / 1000.0 - CH_N as f64 / 2.0) / CH_HOP as f64).round().clamp(0.0, cn as f64) as usize;
        let mut chroma = Vec::with_capacity(intensity.len() * 12);
        for t in bars.iter().take(intensity.len()) {
            let (a, b) = (ch_at(*t), ch_at(t + bar_len).max(ch_at(*t) + 1).min(cn));
            let mut acc = [0.0f32; 12];
            for f in self.ch_frames.get(a..b).unwrap_or_default() {
                acc.iter_mut().zip(f).for_each(|(x, v)| *x += v);
            }
            let max = acc.iter().copied().fold(1e-9, f32::max);
            chroma.extend(acc.iter().map(|v| (v / max * 255.0).round() as u8));
        }
        let phrases = phrases(&intensity, &bass);
        let mut groove = Vec::with_capacity(phrases.len() * 32);
        for p in &phrases {
            let mut acc = [0.0f32; 32];
            for g in grooves.iter().skip(p.start_bar as usize).take(p.bars as usize) {
                acc.iter_mut().zip(g).for_each(|(a, v)| *a += v);
            }
            for half in acc.chunks_mut(16) {
                let max = half.iter().copied().fold(1e-9, f32::max);
                groove.extend(half.iter().map(|v| (v / max * 255.0).round() as u8));
            }
        }

        let (key, minor, key_confidence) = detect_key(&self.chroma);
        let w = self.weight.max(1e-9);
        let mut timbre: Vec<f32> = self.bands.iter().map(|b| (b / w) as f32).collect();
        timbre.push((self.centroid / w) as f32);
        timbre.push((raw.iter().sum::<f32>() / n as f32 / flux_ref).min(2.0));
        let fn_ = self.mfcc_n.max(1.0);
        let mut sound: Vec<f32> = self.mfcc_sum.iter().map(|s| (s / fn_) as f32).collect();
        sound.extend(self.mfcc_sum.iter().zip(&self.mfcc_sq).map(|(s, q)| ((q / fn_ - (s / fn_).powi(2)).max(0.0).sqrt()) as f32));
        sound.extend(self.contrast.iter().map(|c| (c / fn_) as f32));
        Some(Analysis {
            v: VERSION,
            duration_ms,
            bpm,
            beats: beats_out,
            meter: meter as u8,
            first_downbeat,
            key,
            minor,
            key_confidence,
            loudness_db,
            intensity,
            phrases,
            groove: base64::engine::general_purpose::STANDARD_NO_PAD.encode(groove),
            timbre,
            sound,
            audio_start_ms: frame_ms(first as f64) as u32,
            audio_end_ms: (frame_ms(last as f64) as u32).min(duration_ms.max(1)),
            bass,
            lead,
            chroma: base64::engine::general_purpose::STANDARD_NO_PAD.encode(chroma),
            texture: base64::engine::general_purpose::STANDARD_NO_PAD.encode(texture),
            texture_mean,
            vibe: base64::engine::general_purpose::STANDARD_NO_PAD.encode(vibe),
            vibe_mean,
        })
    }
}

fn highpass(x: &[f32], win: usize) -> Vec<f32> {
    let mut out = Vec::with_capacity(x.len());
    let mut sum = 0.0f64;
    let half = win / 2;
    let mut lo = 0;
    let mut hi = 0;
    for i in 0..x.len() {
        while hi < x.len() && hi <= i + half {
            sum += f64::from(x[hi]);
            hi += 1;
        }
        while lo + half < i {
            sum -= f64::from(x[lo]);
            lo += 1;
        }
        out.push((x[i] - (sum / (hi - lo) as f64) as f32).max(0.0));
    }
    out
}

fn normalized(x: &[f32]) -> Vec<f32> {
    let mean = x.iter().sum::<f32>() / x.len().max(1) as f32;
    let sd = (x.iter().map(|v| (v - mean).powi(2)).sum::<f32>() / x.len().max(1) as f32).sqrt().max(1e-9);
    x.iter().map(|v| v / sd).collect()
}

/// Beat period in onset frames: the autocorrelation peak weighted around 120 BPM, folded into
/// the 78–175 BPM range DJs count in.
fn tempo_period(env: &[f32]) -> Option<f64> {
    let (min_lag, max_lag) = ((FPS * 60.0 / 200.0) as usize, (FPS * 60.0 / 55.0) as usize + 1);
    if env.len() < max_lag * 4 {
        return None;
    }
    let ac: Vec<f64> = (0..=max_lag + 1)
        .map(|lag| env.iter().zip(&env[lag..]).map(|(a, b)| f64::from(a * b)).sum::<f64>() / (env.len() - lag) as f64)
        .collect();
    let weight = |lag: f64| {
        let bpm = 60.0 * f64::from(FPS) / lag;
        (-0.5 * ((bpm / 120.0).log2() / 1.0).powi(2)).exp()
    };
    let best = (min_lag..=max_lag).max_by(|&a, &b| (ac[a] * weight(a as f64)).total_cmp(&(ac[b] * weight(b as f64))))?;
    let (y0, y1, y2) = (ac[best - 1], ac[best], ac[best + 1]);
    let denom = y0 - 2.0 * y1 + y2;
    let mut lag = best as f64 + if denom.abs() > 1e-12 { 0.5 * (y0 - y2) / denom } else { 0.0 };
    let bpm = |lag: f64| 60.0 * f64::from(FPS) / lag;
    while bpm(lag) < 78.0 {
        lag /= 2.0;
    }
    while bpm(lag) > 175.0 {
        lag *= 2.0;
    }
    Some(lag)
}

/// Dynamic-programming beat tracker (Ellis 2007): beats on strong onsets spaced close to the
/// period.
fn track_beats(env: &[f32], period: f64) -> Vec<usize> {
    let n = env.len();
    let mut score = vec![0.0f64; n];
    let mut back = vec![usize::MAX; n];
    let (lo, hi) = ((period / 2.0).round() as usize, (period * 2.0).round() as usize);
    for t in 0..n {
        let mut best = 0.0;
        let mut arg = usize::MAX;
        for p in t.saturating_sub(hi)..t.saturating_sub(lo) {
            let d = (t - p) as f64 / period;
            let v = score[p] - 100.0 * d.ln().powi(2);
            if arg == usize::MAX || v > best {
                best = v;
                arg = p;
            }
        }
        score[t] = f64::from(env[t]) + if arg == usize::MAX { 0.0 } else { best };
        back[t] = arg;
    }
    let tail = n.saturating_sub(period.ceil() as usize);
    let mut t = (tail..n).max_by(|&a, &b| score[a].total_cmp(&score[b])).unwrap_or(n - 1);
    let mut beats = vec![t];
    while back[t] != usize::MAX {
        t = back[t];
        beats.push(t);
    }
    beats.reverse();
    beats
}

/// Least squares grid `offset + i * step` through the beats; (offset, step, rms residual) in ms.
fn fit_grid(beats: &[f64]) -> (f64, f64, f64) {
    let n = beats.len() as f64;
    let mean_i = (n - 1.0) / 2.0;
    let mean_t = beats.iter().sum::<f64>() / n;
    let (mut num, mut den) = (0.0, 0.0);
    for (i, t) in beats.iter().enumerate() {
        num += (i as f64 - mean_i) * (t - mean_t);
        den += (i as f64 - mean_i).powi(2);
    }
    let step = num / den.max(1e-9);
    let offset = mean_t - step * mean_i;
    let resid = (beats.iter().enumerate().map(|(i, t)| (t - offset - step * i as f64).powi(2)).sum::<f64>() / n).sqrt();
    (offset, step, resid)
}

/// How much one beat phase of `meter` stands out in `low` (the kick), and that phase.
fn contrast(low: &[f32], meter: usize) -> (f32, usize) {
    let mean = low.iter().sum::<f32>() / low.len().max(1) as f32;
    (0..meter)
        .map(|ph| {
            let v: Vec<f32> = low.iter().skip(ph).step_by(meter).copied().collect();
            (v.iter().sum::<f32>() / v.len().max(1) as f32 - mean, ph)
        })
        .max_by(|a, b| a.0.total_cmp(&b.0))
        .unwrap_or((0.0, 0))
}

/// 8-bar phrases where the song changes: the offset (0–7 bars, a pickup or a short intro) whose
/// phrase boundaries fall on the biggest jumps in energy and bass, like a DJ counting from where
/// new elements come in.
fn phrase_offset(intensity: &[u8], bass: &[u8]) -> usize {
    let change = |i: usize| -> f32 {
        if i == 0 || i >= intensity.len() {
            return 0.0;
        }
        let d = |v: &[u8]| (f32::from(v[i]) - f32::from(v[i - 1])).abs();
        d(intensity) + if bass.len() == intensity.len() { 1.5 * d(bass) } else { 0.0 }
    };
    (0..8)
        .max_by(|x, y| {
            let s = |o: usize| (o..intensity.len()).step_by(8).map(change).sum::<f32>();
            s(*x).total_cmp(&s(*y)).then(y.cmp(x))
        })
        .unwrap_or(0)
}

fn phrases(intensity: &[u8], bass: &[u8]) -> Vec<Phrase> {
    let off = phrase_offset(intensity, bass);
    let mut starts: Vec<usize> = if off > 0 { vec![0] } else { vec![] };
    starts.extend((off..intensity.len()).step_by(8));
    let mut out: Vec<Phrase> = starts
        .iter()
        .enumerate()
        .map(|(i, &s)| {
            let e = starts.get(i + 1).copied().unwrap_or(intensity.len());
            let c = &intensity[s..e];
            Phrase {
                start_bar: s as u32,
                bars: c.len() as u32,
                kind: PhraseKind::Body,
                intensity: (c.iter().map(|v| u32::from(*v)).sum::<u32>() / c.len().max(1) as u32) as u8,
            }
        })
        .collect();
    if out.is_empty() {
        return out;
    }
    let mut sorted: Vec<u8> = out.iter().map(|p| p.intensity).collect();
    sorted.sort_unstable();
    let peak = f32::from(sorted[sorted.len() * 9 / 10]).max(1.0);
    let rel = |p: &Phrase| f32::from(p.intensity) / peak;
    let n = out.len();
    let mut i = 0;
    while i < n.saturating_sub(1) && rel(&out[i]) < 0.8 && i < 3 {
        out[i].kind = PhraseKind::Intro;
        i += 1;
    }
    let mut j = n - 1;
    while j > i && rel(&out[j]) < 0.8 && n - j <= 3 {
        out[j].kind = PhraseKind::Outro;
        j -= 1;
    }
    for k in 1..n {
        if out[k].kind != PhraseKind::Body {
            continue;
        }
        let (prev, cur) = (rel(&out[k - 1]), rel(&out[k]));
        if cur >= 0.88 && cur - prev >= 0.1 {
            out[k].kind = PhraseKind::Drop;
        } else if cur <= 0.75 && prev >= 0.85 {
            out[k].kind = PhraseKind::Breakdown;
        }
    }
    // A phrase with the bass out is a breakdown however loud the rest is.
    if bass.len() == intensity.len() {
        for p in out.iter_mut().filter(|p| p.kind == PhraseKind::Body) {
            let (s, e) = (p.start_bar as usize, (p.start_bar + p.bars) as usize);
            let mean = bass[s..e.min(bass.len())].iter().map(|v| f32::from(*v)).sum::<f32>() / ((e - s).max(1) as f32 * 255.0);
            if mean < 0.3 {
                p.kind = PhraseKind::Breakdown;
            }
        }
    }
    out
}

/// Krumhansl–Kessler key profiles against the track's chroma: (tonic, minor, confidence 0–1).
fn detect_key(chroma: &[f64; 12]) -> (u8, bool, f32) {
    const MAJOR: [f64; 12] = [6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88];
    const MINOR: [f64; 12] = [6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17];
    let pearson = |profile: &[f64; 12], tonic: usize| {
        let xs: Vec<f64> = (0..12).map(|i| chroma[(i + tonic) % 12]).collect();
        let (mx, my) = (xs.iter().sum::<f64>() / 12.0, profile.iter().sum::<f64>() / 12.0);
        let (mut n, mut dx, mut dy) = (0.0, 0.0, 0.0);
        for i in 0..12 {
            n += (xs[i] - mx) * (profile[i] - my);
            dx += (xs[i] - mx).powi(2);
            dy += (profile[i] - my).powi(2);
        }
        n / (dx * dy).sqrt().max(1e-12)
    };
    let mut all: Vec<(f64, u8, bool)> = (0..12)
        .flat_map(|t| [(pearson(&MAJOR, t), t as u8, false), (pearson(&MINOR, t), t as u8, true)])
        .collect();
    all.sort_by(|a, b| b.0.total_cmp(&a.0));
    let conf = ((all[0].0 - all[1].0) * 4.0).clamp(0.0, 1.0) as f32;
    (all[0].1, all[0].2, conf)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A synthetic dance loop: kick on every beat, hat on the off-beats, accent on beat 1 and an
    /// A-minor triad pad; quiet intro and outro.
    pub(crate) fn synth(bpm: f64, seconds: f64, root_hz: f64) -> Vec<f32> {
        let n = (seconds * f64::from(RATE)) as usize;
        let beat = 60.0 / bpm;
        let mut out = Vec::with_capacity(n * 2);
        let mut noise = 12345u32;
        for i in 0..n {
            let t = i as f64 / f64::from(RATE);
            let b = t / beat;
            let ph = b.fract() * beat;
            let bar_beat = (b.floor() as u64) % 4;
            let level = if t < 16.0 || t > seconds - 16.0 { 0.35 } else { 1.0 };
            let accent = if bar_beat == 0 { 1.0 } else { 0.55 };
            let kick = (std::f64::consts::TAU * 55.0 * ph).sin() * (-ph * 18.0).exp() * accent;
            noise = noise.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let hph = (b + 0.5).fract() * beat;
            let hat = (f64::from(noise >> 8) / f64::from(1u32 << 24) - 0.5) * (-hph * 60.0).exp() * 0.5;
            let pad: f64 = [1.0, 1.189_207, 1.498_307]
                .iter()
                .map(|r| (std::f64::consts::TAU * root_hz * r * t).sin() * 0.12)
                .sum();
            let s = ((kick * 0.8 + hat + pad) * level * 0.5) as f32;
            out.push(s);
            out.push(s);
        }
        out
    }

    /// A groove with set drums: kick and hat levels, hats per beat, and drive (soft clipping).
    pub(crate) fn groove(bpm: f64, seconds: f64, root_hz: f64, kick_g: f64, hat_g: f64, hats_per_beat: f64, drive: f64) -> Vec<f32> {
        let n = (seconds * f64::from(RATE)) as usize;
        let beat = 60.0 / bpm;
        let mut out = Vec::with_capacity(n * 2);
        let mut noise = 777u32;
        for i in 0..n {
            let t = i as f64 / f64::from(RATE);
            let b = t / beat;
            let ph = b.fract() * beat;
            let kick = (std::f64::consts::TAU * 55.0 * ph).sin() * (-ph * 18.0).exp() * kick_g;
            noise = noise.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let sub = beat / hats_per_beat;
            let hph = (t / sub + 0.5).fract() * sub;
            let hat = (f64::from(noise >> 8) / f64::from(1u32 << 24) - 0.5) * (-hph * 60.0).exp() * hat_g;
            let pad: f64 = [1.0, 1.189_207, 1.498_307].iter().map(|r| (std::f64::consts::TAU * root_hz * r * t).sin() * 0.12).sum();
            let x = (kick * 0.8 + hat + pad) * 0.5;
            let s = if drive > 0.0 { (x * (1.0 + drive)).tanh() / (1.0 + drive).tanh() } else { x } as f32;
            out.push(s);
            out.push(s);
        }
        out
    }

    pub(crate) fn analyze(pcm: &[f32]) -> Analysis {
        let mut a = Analyzer::new();
        for chunk in pcm.chunks(4096) {
            a.push(chunk);
        }
        let ms = ((pcm.len() / 2) as u64 * 1000 / RATE as u64) as u32;
        a.finish(ms).expect("analysis")
    }

    #[test]
    fn finds_tempo_downbeat_and_key() {
        let a = analyze(&synth(128.0, 90.0, 220.0));
        assert!((a.bpm - 128.0).abs() < 1.0, "bpm {}", a.bpm);
        assert!(matches!(a.beats, Beats::Grid { .. }));
        assert_eq!(a.meter, 4);
        // The first downbeat lands on an accented beat (a multiple of 4 beats from t=0).
        let first = a.beat_times_ms()[a.first_downbeat as usize];
        let beats_from_zero = first / (60_000.0 / 128.0);
        assert!((beats_from_zero.round() as i64) % 4 == 0, "downbeat at beat {beats_from_zero}");
        assert_eq!(key_name(a.key, a.minor), "Am");
        assert_eq!(a.camelot(), "8A");
        assert!(a.phrases.first().is_some_and(|p| p.kind == PhraseKind::Intro));
        assert!(a.phrases.last().is_some_and(|p| p.kind == PhraseKind::Outro));
        assert!(a.groove_of(0).is_some());
    }

    /// Kick muted over `brk` (seconds), a melody between the beats over `lead`.
    fn synth_parts(bpm: f64, seconds: f64, brk: (f64, f64), lead: (f64, f64)) -> Vec<f32> {
        let mut pcm = synth(bpm, seconds, 220.0);
        let beat = 60.0 / bpm;
        for (i, s) in pcm.chunks_exact_mut(2).enumerate() {
            let t = i as f64 / f64::from(RATE);
            let ph = (t / beat).fract() * beat;
            if t >= brk.0 && t < brk.1 {
                // Take the kick back out (it is the first, decaying 55 Hz part).
                let b = t / beat;
                let accent = if (b.floor() as u64) % 4 == 0 { 1.0 } else { 0.55 };
                let kick = (std::f64::consts::TAU * 55.0 * ph).sin() * (-ph * 18.0).exp() * accent * 0.8 * 0.5;
                s[0] -= kick as f32;
                s[1] -= kick as f32;
            }
            if t >= lead.0 && t < lead.1 {
                // Notes starting on the off-beats, a different pitch each.
                let off = ((t / beat) + 0.5).fract() * beat;
                let note = ((t / beat + 0.5).floor() as u64 % 5) as f64;
                let f = 600.0 * 2f64.powf(note * 2.0 / 12.0);
                let v = (std::f64::consts::TAU * f * t).sin() * (-off * 6.0).exp() * 0.25;
                s[0] += v as f32;
                s[1] += v as f32;
            }
        }
        pcm
    }

    #[test]
    fn tells_steady_tracked_beats_from_drifting_ones() {
        let mut a = analyze(&groove(120.0, 30.0, 220.0, 0.8, 0.6, 2.0, 0.0));
        // 40 beats at 120 BPM, then 40 slowing to about 105.
        let deltas: Vec<u32> = (0..80).map(|i| if i < 40 { 500 } else { 500 + (i - 40) * 2 }).collect();
        a.beats = Beats::List(deltas);
        assert!(a.steady_over(0.0, 19_000.0));
        assert!((a.local_bpm(0.0, 19_000.0) - 120.0).abs() < 0.5);
        assert!(!a.steady_over(20_000.0, 45_000.0));
    }

    #[test]
    fn tells_quarter_note_hats_from_sixteenths() {
        let pulse = |hats: f64| {
            let a = analyze(&groove(124.0, 60.0, 220.0, 0.8, 0.6, hats, 0.0));
            let body = a.phrases.iter().find(|p| p.kind != PhraseKind::Intro).map_or(8, |p| p.start_bar as usize);
            a.pulse_at(body).expect("drums").0
        };
        let (q, s) = (pulse(1.0), pulse(4.0));
        assert!(s > q + 0.9, "quarters {q} vs sixteenths {s}");
    }

    #[test]
    fn tells_a_quiet_groove_from_a_hard_one() {
        let quiet = analyze(&groove(124.0, 60.0, 220.0, 0.35, 0.12, 1.0, 0.0));
        let same = analyze(&groove(124.0, 60.0, 196.0, 0.4, 0.14, 1.0, 0.0));
        let hard = analyze(&groove(124.0, 60.0, 220.0, 1.0, 0.9, 4.0, 6.0));
        let (q, s, h) = (quiet.vibe_over(8..24), same.vibe_over(8..24), hard.vibe_over(8..24));
        eprintln!("quiet {q:?}\nsame {s:?}\nhard {h:?}");
        for i in 1..VIBE {
            assert!(h[i] > q[i], "{i}: quiet {q:?} hard {h:?}");
        }
        assert!(vibe_meet(&q, &s, false) > 0.8, "{}", vibe_meet(&q, &s, false));
        assert!(vibe_meet(&q, &h, false) < 0.35, "{}", vibe_meet(&q, &h, false));
        // Down hurts less than up; a deliberate lift less still.
        assert!(vibe_meet(&h, &q, false) > vibe_meet(&q, &h, false));
        assert!(vibe_meet(&q, &h, true) > vibe_meet(&q, &h, false));
    }

    #[test]
    fn tells_struck_notes_from_a_pad() {
        // The same beat and pad; one with a mallet line in sixteenths (struck, dying away).
        let pad = analyze(&synth(124.0, 60.0, 220.0));
        let mut pcm = synth(124.0, 60.0, 220.0);
        let step = 60.0 / 124.0 / 4.0;
        for (i, s) in pcm.chunks_exact_mut(2).enumerate() {
            let t = i as f64 / f64::from(RATE);
            let n = (t / step).floor() as u64;
            let f = 880.0 * 2f64.powf(((n * 7) % 12) as f64 / 12.0);
            let v = (std::f64::consts::TAU * f * t).sin() * (-(t / step).fract() * step * 40.0).exp() * 0.6;
            s[0] += v as f32;
            s[1] += v as f32;
        }
        let mallet = analyze(&pcm);
        let (tp, tm) = (pad.texture_over(8..24).unwrap(), mallet.texture_over(8..24).unwrap());
        assert!(tm[2] > tp[2] + 0.2 && tm[1] < tp[1], "pad {tp:?} mallet {tm:?}");
        assert!(texture_similarity(&tp, &tm) < texture_similarity(&tp, &tp) - 0.25, "{}", texture_similarity(&tp, &tm));
        // The sound fingerprint: the mallet song sounds further from the pad than the same pad
        // a couple of semitones up does.
        let pad2 = analyze(&synth(124.0, 60.0, 247.0));
        let d = super::super::planner::sound_distance;
        assert_eq!(pad.sound.len(), 31);
        assert!(d(&pad, &mallet) > d(&pad, &pad2) + 0.2, "mallet {} pad {}", d(&pad, &mallet), d(&pad, &pad2));
    }

    #[test]
    fn finds_bass_breaks_and_leads() {
        let a = analyze(&synth_parts(120.0, 120.0, (60.0, 76.0), (30.0, 46.0)));
        let bars = a.bar_times_ms();
        let mean = |v: &dyn Fn(usize) -> f32, from: f64, to: f64| {
            let idx: Vec<usize> = (0..bars.len()).filter(|i| bars[*i] >= from * 1000.0 && bars[*i] + 2_000.0 <= to * 1000.0).collect();
            idx.iter().map(|i| v(*i)).sum::<f32>() / idx.len().max(1) as f32
        };
        let bass_break = mean(&|i| a.bass_at(i), 60.0, 76.0);
        let bass_body = mean(&|i| a.bass_at(i), 20.0, 56.0);
        assert!(bass_break < 0.35 && bass_body > 0.6, "bass break {bass_break} body {bass_body}");
        let lead_on = mean(&|i| a.lead_at(i), 30.0, 46.0);
        let lead_off = mean(&|i| a.lead_at(i), 80.0, 100.0);
        assert!(lead_on > lead_off + 0.3, "lead {lead_on} vs {lead_off}");
    }

    #[test]
    fn half_time_is_folded_into_range() {
        let a = analyze(&synth(174.0, 60.0, 261.63));
        assert!((a.bpm - 174.0).abs() < 1.5 || (a.bpm - 87.0).abs() < 1.0, "bpm {}", a.bpm);
    }

    #[test]
    fn camelot_wheel() {
        assert_eq!(camelot(0, false), "8B");
        assert_eq!(camelot(7, false), "9B");
        assert_eq!(camelot(9, true), "8A");
        assert_eq!(camelot(4, true), "9A");
    }

    #[test]
    fn serialises_small() {
        let a = analyze(&synth(124.0, 60.0, 220.0));
        let json = serde_json::to_string(&a).unwrap();
        assert!(json.len() < 4_000, "{} bytes", json.len());
        assert_eq!(serde_json::from_str::<Analysis>(&json).unwrap(), a);
    }
}
