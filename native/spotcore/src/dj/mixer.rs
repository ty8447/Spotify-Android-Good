//! Vibe DJ mixer. While Vibe DJ (or crossfade) is on, the main player's sink pushes its PCM,
//! tagged with track and position, into ring A instead of the AudioTrack; deck B (a second
//! player) pushes the incoming song into ring B. One mixer thread renders both into the single
//! AudioTrack, so Bluetooth, the equalizer, ducking and Android Auto keep working unchanged.
//!
//! A transition (armed by the controller) starts sample-exactly when song A reaches the planned
//! downbeat. During the mix A is the clock; afterwards B is: B eases to its own tempo
//! ("settle"), then the main player is told to play B's song from where B is ("handoff"); its
//! frames are dropped until they line up with B's, and a 30 ms fade hands the output back to
//! the main player. Spotify Connect keeps showing the song the main player plays throughout.

use super::dsp::{Echo, Feed, Fx, Reverb, Strip, Stretch};
use super::planner::{OutFx, Style, Transition};
use crate::bridge;
use parking_lot::{Condvar, Mutex};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

const FRAMES_PER_MS: f64 = 44.1;
const BLOCK: usize = 512;
const JOIN_FRAMES: usize = 1_323;
/// Ring A holds ~93 ms (latency added while the mixer runs); ring B primes ~3 s of the next song.
const RING_A_FRAMES: usize = 4_096;
const RING_B_FRAMES: usize = 44_100 * 3;

#[derive(Debug, Clone)]
pub(crate) struct Chunk {
    pub track: Arc<str>,
    pub pos_ms: f64,
    pub samples: Vec<f32>,
}

impl Chunk {
    fn frames(&self) -> usize {
        self.samples.len() / 2
    }
    fn end_ms(&self) -> f64 {
        self.pos_ms + self.frames() as f64 / FRAMES_PER_MS
    }
    /// Splits off and returns the first `frames`.
    fn take_front(&mut self, frames: usize) -> Chunk {
        let frames = frames.min(self.frames());
        let head = Chunk { track: self.track.clone(), pos_ms: self.pos_ms, samples: self.samples.drain(..frames * 2).collect() };
        self.pos_ms += frames as f64 / FRAMES_PER_MS;
        head
    }
}

/// Bounded PCM queue between a player thread (blocking writer) and the mixer thread.
pub(crate) struct Ring {
    inner: Mutex<RingInner>,
    cond: Condvar,
}

struct RingInner {
    q: VecDeque<Chunk>,
    frames: usize,
    cap: usize,
    closed: bool,
}

impl Ring {
    pub(crate) fn new(cap: usize) -> Arc<Self> {
        Arc::new(Self { inner: Mutex::new(RingInner { q: VecDeque::new(), frames: 0, cap, closed: false }), cond: Condvar::new() })
    }

    /// Queues a packet, waiting while the ring is full; false once it is closed.
    pub(crate) fn push(&self, track: Arc<str>, pos_ms: f64, samples: Vec<f32>) -> bool {
        let mut g = self.inner.lock();
        while g.frames >= g.cap && !g.closed {
            self.cond.wait_for(&mut g, Duration::from_millis(100));
        }
        if g.closed {
            return false;
        }
        g.frames += samples.len() / 2;
        g.q.push_back(Chunk { track, pos_ms, samples });
        self.cond.notify_all();
        true
    }

    pub(crate) fn pop(&self, max: usize, wait: Duration) -> Option<Chunk> {
        let mut g = self.inner.lock();
        if g.q.is_empty() && !wait.is_zero() && !g.closed {
            self.cond.wait_for(&mut g, wait);
        }
        let front = g.q.front_mut()?;
        let chunk = if front.frames() > max { front.take_front(max) } else { g.q.pop_front()? };
        g.frames -= chunk.frames();
        self.cond.notify_all();
        Some(chunk)
    }

    pub(crate) fn clear(&self) {
        let mut g = self.inner.lock();
        g.q.clear();
        g.frames = 0;
        self.cond.notify_all();
    }

    pub(crate) fn close(&self) {
        let mut g = self.inner.lock();
        g.closed = true;
        g.q.clear();
        g.frames = 0;
        self.cond.notify_all();
    }

    pub(crate) fn buffered_frames(&self) -> usize {
        self.inner.lock().frames
    }
}

/// Where the mixer reads a deck from.
pub(crate) trait Source: Send {
    fn pull(&mut self, max: usize, wait: Duration) -> Option<Chunk>;
    /// Frames ready to pull now.
    fn buffered(&self) -> usize {
        usize::MAX
    }
}

impl Source for Arc<Ring> {
    fn pull(&mut self, max: usize, wait: Duration) -> Option<Chunk> {
        self.pop(max, wait)
    }

    fn buffered(&self) -> usize {
        self.buffered_frames()
    }
}

/// Deck B must have this much ready (from its entry point) before the mix may start.
const B_READY_FRAMES: usize = 44_100 / 2;
/// The longest the playing song is held on for a late deck B, in beats.
const MAX_HOLD_BEATS: f64 = 16.0;

/// Deck B's frames for the stretcher, from the planned entry point on.
struct BFeed<'a> {
    src: &'a mut dyn Source,
    entry_ms: f64,
    started: bool,
}

impl Feed for BFeed<'_> {
    fn feed(&mut self, want: usize) -> Option<Vec<f32>> {
        loop {
            // Never waits: this runs on the audio thread, and the mix starts only once deck B is
            // buffered (a stall here would be a gap in the output).
            let mut c = self.src.pull(want.max(256), Duration::ZERO)?;
            if !self.started {
                if c.end_ms() <= self.entry_ms {
                    continue;
                }
                let skip = ((self.entry_ms - c.pos_ms) * FRAMES_PER_MS).round().max(0.0) as usize;
                c.take_front(skip);
                self.started = true;
            }
            return Some(c.samples);
        }
    }
}

/// The main player's frames for its stretcher: one track, contiguous. A different track or a jump
/// (a skip, a seek) marks the feed broken and is kept for the plain path.
struct AFeed<'a> {
    src: &'a mut dyn Source,
    pending: &'a mut Option<Chunk>,
    track: &'a str,
    next_ms: &'a mut f64,
    broken: &'a mut bool,
    wait: Duration,
}

impl Feed for AFeed<'_> {
    fn feed(&mut self, want: usize) -> Option<Vec<f32>> {
        let c = match self.pending.take() {
            Some(c) => c,
            None => self.src.pull(want.max(256), self.wait)?,
        };
        if *c.track != *self.track || (c.pos_ms - *self.next_ms).abs() > 40.0 {
            *self.broken = true;
            *self.pending = Some(c);
            return None;
        }
        *self.next_ms = c.end_ms();
        Some(c.samples)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum Phase {
    /// The main player plays straight through (a mix may be armed, waiting for its glide).
    Pass,
    /// The current song eases toward the meeting tempo before the mix.
    Armed,
    Mix,
    /// Key lock: the next song alone eases back to its own tempo before the handoff.
    Settle,
    /// The next song alone (deck B) while the main player is told to play it.
    Handoff,
    /// Deck B → main player, in line at the same tempo and phase.
    Join,
    /// The main player eases back to its own tempo.
    Glide,
}

#[derive(Debug, Clone)]
pub(crate) struct Armed {
    pub a_track: Arc<str>,
    pub b_track: Arc<str>,
    pub t: Transition,
    pub key_lock: bool,
}

/// What the mixer tells the controller (read under the same lock as the plan).
#[derive(Debug, Clone, Default)]
pub(crate) struct Report {
    pub progress: f32,
    pub a_pos_ms: f64,
    pub b_pos_ms: f64,
    /// The mix is over: play B's song on the main player from `b_pos_ms`.
    pub handoff_ready: bool,
    pub handoff_since: Option<Instant>,
    /// The main player took over (deck B can be stopped).
    pub done: bool,
    /// The plan could not run (A was past its start, A changed song): plan again.
    pub missed: bool,
    /// How long the mix was put back for deck B (0: on time).
    pub held_ms: f64,
}

/// One transition's worth of DSP state.
pub(crate) struct Engine {
    pub phase: Phase,
    pub armed: Option<Armed>,
    pub report: Report,
    /// The main player's stream while it is time-stretched (resampler).
    sa: Stretch,
    a_track: Arc<str>,
    a_base_ms: f64,
    a_next_ms: f64,
    a_pending: Option<Chunk>,
    a_broken: bool,
    /// A main player chunk the plain path plays first (left over by a canceled stretch).
    carry: Option<Chunk>,
    sb: Stretch,
    b_started: bool,
    /// How far the mix has been put back (whole beats) because deck B wasn't buffered in time.
    hold_ms: f64,
    a: Strip,
    b: Strip,
    echo: Echo,
    echo_send: f32,
    reverb: Reverb,
    reverb_send: f32,
    /// Loop roll: the captured beat of A, how much of it is captured, the play position.
    loop_buf: Vec<f32>,
    loop_pos: usize,
    /// The loop's current slice length (frames): a new one starts its repeats from the slice start.
    loop_len: usize,
    /// Where in the captured slice its first hit is (frames): repeats start there, not on empty
    /// space before it ("the first loop stutters").
    loop_off: usize,
    /// Brake and spinback: the read position (frames) in `loop_buf`, once the move has begun.
    vinyl_x: Option<f64>,
    post_frames: u64,
    join_done: usize,
}

impl Default for Engine {
    fn default() -> Self {
        Self {
            phase: Phase::Pass,
            armed: None,
            report: Report::default(),
            sa: Stretch::new(false),
            a_track: Arc::from(""),
            a_base_ms: 0.0,
            a_next_ms: 0.0,
            a_pending: None,
            a_broken: false,
            carry: None,
            sb: Stretch::new(false),
            b_started: false,
            hold_ms: 0.0,
            a: Strip::default(),
            b: Strip::default(),
            echo: Echo::default(),
            echo_send: 0.0,
            reverb: Reverb::default(),
            reverb_send: 0.0,
            loop_buf: Vec::new(),
            loop_pos: 0,
            loop_len: 0,
            loop_off: 0,
            vinyl_x: None,
            post_frames: 0,
            join_done: 0,
        }
    }
}


/// The first hit in a captured slice (interleaved stereo): within its first `within` frames, the
/// 1 ms window whose level rises most over the one before. 0 when it starts on the hit.
fn first_hit(buf: &[f32], within: usize) -> usize {
    let w = (FRAMES_PER_MS as usize).max(1);
    let level = |k: usize| buf.get(k * 2 * w..(k + 1) * 2 * w).map_or(0.0, |s| s.iter().map(|v| v * v).sum::<f32>());
    let n = within / w;
    let peak = (0..=n).map(level).fold(0.0f32, f32::max);
    // Already on a hit (the slice starts loud): leave it.
    if level(0) >= 0.5 * peak {
        return 0;
    }
    (1..=n).max_by(|a, b| (level(*a) - level(a - 1)).total_cmp(&(level(*b) - level(b - 1)))).map_or(0, |k| k * w)
}

fn smooth(x: f32) -> f32 {
    let x = x.clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

fn smooth64(x: f64) -> f64 {
    let x = x.clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

fn fade_in(x: f32) -> f32 {
    (x.clamp(0.0, 1.0) * std::f32::consts::FRAC_PI_2).sin()
}

fn fade_out(x: f32) -> f32 {
    (x.clamp(0.0, 1.0) * std::f32::consts::FRAC_PI_2).cos()
}

/// The decks' settings at progress `p` (0–1) of a transition, and the echo send of A. `beat` is
/// one beat as a share of the transition; `swap` where the bass changes hands (a phrase downbeat).
pub(crate) fn automation(style: Style, p: f32, beat: f32, swap: f32) -> (Fx, Fx, f32) {
    let beat = beat.clamp(0.01, 1.0);
    let swap_at = if swap > 0.0 && swap <= 1.0 { swap } else { 0.5 };
    match style {
        Style::Crossfade => {
            // One bass at a time: it changes hands over two beats in the middle.
            let swap = smooth((p - 0.5) / (2.0 * beat) + 0.5);
            (
                Fx { gain: fade_out(p), low_db: -24.0 * swap, ..Fx::FLAT },
                Fx { gain: fade_in(p), low_db: -24.0 * (1.0 - swap), ..Fx::FLAT },
                0.0,
            )
        }
        Style::BassSwap => {
            // The club EQ blend: the next song comes in on the phrase with its lows killed and its
            // mids and highs down, the highs then the mids cross over through the first half, the
            // bass changes hands in one beat landing on the phrase downbeat at `swap_at`, then the
            // playing song's highs and mids leave and its fader comes down to the phrase end (with
            // the swap on the last downbeat, its fader goes with its bass).
            let s = swap_at;
            let bass = smooth((p - (s - beat)) / beat);
            // A pickup swap (the bass over on the first downbeat): it dies away from there.
            let down = if s <= 1.5 * beat { s } else { 0.8f32.max(s - beat).min(1.0 - beat) };
            let a = Fx {
                gain: if p < down { 1.0 } else { fade_out((p - down) / (1.0 - down)) },
                low_db: -40.0 * bass,
                mid_db: -14.0 * smooth((p - s) / (0.7 - s * 0.5).max(0.1)),
                high_db: -14.0 * smooth((p - s) / (0.55 - s * 0.5).max(0.1)),
                ..Fx::FLAT
            };
            let b = Fx {
                // A beat to come up from silence on the downbeat; the EQ does the blending.
                gain: fade_in(p / beat),
                low_db: -40.0 * (1.0 - bass),
                mid_db: -14.0 * (1.0 - smooth((p - s * 0.3) / (s * 0.65).max(0.05))),
                high_db: -14.0 * (1.0 - smooth(p / (s * 0.5).max(0.05))),
                ..Fx::FLAT
            };
            (a, b, 0.0)
        }
        Style::FilterSweep => {
            let a = Fx { gain: if p < 0.7 { 1.0 } else { fade_out((p - 0.7) / 0.3) }, hp: 20.0 * 60f32.powf(smooth(p)), ..Fx::FLAT };
            let open = smooth(p / 0.75);
            // B's bass waits until A's high-pass has taken A's out.
            let b = Fx {
                gain: fade_in(p / 0.35),
                lp: if open >= 1.0 { 0.0 } else { 300.0 * 66f32.powf(open) },
                low_db: -24.0 * (1.0 - smooth((p - 0.4) / 0.2)),
                ..Fx::FLAT
            };
            (a, b, 0.0)
        }
        Style::EchoOut => {
            let a = Fx { gain: if p < beat { fade_out(p / beat) } else { 0.0 }, ..Fx::FLAT };
            let b = Fx { gain: fade_in(p / (2.0 * beat)), low_db: -12.0 * (1.0 - smooth(p / 0.5)), ..Fx::FLAT };
            (a, b, if p < beat { 1.0 } else { 0.0 })
        }
        // Equal power, the next song up three times as fast: a linear swap dipped mid-way (heard
        // as a click on the cut).
        Style::Cut => (Fx { gain: fade_out(p), ..Fx::FLAT }, Fx { gain: fade_in(3.0 * p), ..Fx::FLAT }, 0.0),
    }
}

fn ramp(p: f32, from: f32, to: f32) -> f32 {
    if to <= from {
        return if p >= from { 1.0 } else { 0.0 };
    }
    ((p - from) / (to - from)).clamp(0.0, 1.0)
}

/// Echo delay of a Spotify effects layer, in beats (`FxStyle`: ½, ¾ or 1 beat).
pub(crate) fn layer_echo_beats(fx: i32) -> Option<f64> {
    match fx {
        4 | 5 | 8 => Some(0.5),
        6 | 7 | 9 => Some(0.75),
        10 | 11 => Some(1.0),
        _ => None,
    }
}

/// A mixed playlist's transition as Spotify's layers describe it, at progress `p` (0–1): the
/// decks' settings, and A's echo and reverb sends. `beat` is one beat as a share of the overlap.
/// Volume (`VolumeStyle`): 1 center cut, 2 crossfade, 3 slow in fast out, 4 fast in slow out, 5
/// fade in fade out, 6 smooth crossfade, 7 overlap, 8 switcheroo, 9 fade in cut out, 10 cut in fade
/// out, 11 fade in fast out, 12 fade in 1 bar cut out, 13 overlap 1 bar cut out. EQ (`EqStyle`):
/// 1 3-band fade, 2 bass fade in, 3 bass crossfade, 4 center bass swap, 7 bass & mid swap, 8 mid
/// swap, 9 hi swap, 10 end bass swap, 11 start bass swap, 12 quick bass cut, 13 long bass cut, 14
/// start fade out, 15 bass fade out. Filter (`FilterFxStyle`): 5/6/7 high-pass in/out/both, 9/10/11
/// low-pass in/out/both, 12 HP in LP out, 13 LP in HP out, 14 HP half out; 1–4 and 8 echo,
/// reverb, risers. Effects (`FxStyle`): 1–3 reverb (center, cut at end, out at end), 4–11 echoes
/// and delays (cut or out at the end).
pub(crate) fn layered(l: crate::catalog::mix::Styles, p: f32, beat: f32) -> (Fx, Fx, f32, f32) {
    let beat = beat.clamp(0.005, 0.5);
    let bar = (4.0 * beat).min(0.5);
    let lin = p.clamp(0.0, 1.0);
    // Volume: (A, B).
    let (ga, gb): (f32, f32) = match l.volume {
        0 | 7 => (1.0, 1.0),
        1 => (1.0 - ramp(p, 0.5, 0.5), ramp(p, 0.5, 0.5)),
        2 => (1.0 - lin, lin),
        3 => ((1.0 - lin).powi(2), lin * lin),
        4 => (1.0 - lin * lin, 1.0 - (1.0 - lin).powi(2)),
        5 => (1.0 - ramp(p, 0.5, 1.0), ramp(p, 0.0, 0.5)),
        6 => (fade_out(smooth(p)), fade_in(smooth(p))),
        8 => (1.0 - ramp(p, 0.5 - beat, 0.5), ramp(p, 0.5 - beat, 0.5)),
        9 => (1.0 - ramp(p, 1.0 - beat * 0.25, 1.0), ramp(p, 0.0, 0.5)),
        10 => (1.0 - lin, 1.0),
        11 => (1.0 - ramp(p, 0.75, 1.0), lin),
        12 => (1.0 - ramp(p, 1.0 - bar, 1.0 - bar + 0.01), ramp(p, 0.0, 1.0 - bar)),
        13 => (1.0 - ramp(p, 1.0 - bar, 1.0 - bar + 0.01), 1.0),
        _ => (fade_out(p), fade_in(p)),
    };
    let mut a = Fx { gain: 1.0, ..Fx::FLAT };
    let mut b = Fx { gain: 1.0, ..Fx::FLAT };
    // EQ: the bands handed over (a swap takes one beat).
    let swap = |at: f32| smooth((p - (at - beat)) / beat);
    const KILL: f32 = -40.0;
    match l.eq {
        1 => {
            // Highs, then mids, ease over; the bass swaps in the middle.
            const DIP: f32 = -18.0;
            for ((aa, bb), (from, to)) in [(&mut a.high_db, &mut b.high_db), (&mut a.mid_db, &mut b.mid_db)].into_iter().zip([(0.08, 0.6), (0.2, 0.95)]) {
                let q = smooth(ramp(p, from, to));
                *aa = DIP * q;
                *bb = DIP * (1.0 - q);
            }
            let q = swap(0.5);
            a.low_db = KILL * q;
            b.low_db = KILL * (1.0 - q);
        }
        2 => b.low_db = KILL * (1.0 - smooth(lin)),
        3 => {
            a.low_db = KILL * smooth(lin);
            b.low_db = KILL * (1.0 - smooth(lin));
        }
        4 | 7 | 10 | 11 => {
            let at = match l.eq {
                10 => 1.0 - beat,
                11 => beat * 2.0,
                _ => 0.5,
            };
            let q = swap(at);
            a.low_db = KILL * q;
            b.low_db = KILL * (1.0 - q);
            if l.eq == 7 {
                a.mid_db = -20.0 * q;
                b.mid_db = -20.0 * (1.0 - q);
            }
        }
        8 => {
            let q = swap(0.5);
            a.mid_db = -20.0 * q;
            b.mid_db = -20.0 * (1.0 - q);
        }
        9 => {
            let q = swap(0.5);
            a.high_db = -20.0 * q;
            b.high_db = -20.0 * (1.0 - q);
        }
        12 => {
            let q = swap(0.25);
            a.low_db = KILL * q;
            b.low_db = KILL * (1.0 - q);
        }
        13 => {
            a.low_db = KILL * swap(0.2);
            b.low_db = KILL * (1.0 - swap(0.8));
        }
        14 => a.low_db = KILL * smooth(ramp(p, 0.0, 0.5)),
        15 => a.low_db = KILL * smooth(lin),
        _ => {}
    }
    // Filters: high-pass rising from 20 Hz, low-pass falling from 20 kHz (and the reverse, in).
    let hp_out = |q: f32| 20.0 * 100f32.powf(smooth(q));
    let lp_out = |q: f32| if q <= 0.0 { 0.0 } else { 20_000.0 / 60f32.powf(smooth(q)) };
    // As Spotify draws them: B opens over the first half, A closes over the second.
    let (closing, out) = (1.0 - ramp(p, 0.0, 0.5), ramp(p, 0.5, 1.0));
    let (mut echo, mut verb) = (0.0, 0.0);
    match l.filter {
        5 => b.hp = hp_out(closing),
        6 => a.hp = hp_out(out),
        7 => {
            a.hp = hp_out(out);
            b.hp = hp_out(closing);
        }
        9 => b.lp = lp_out(closing),
        10 => a.lp = lp_out(out),
        11 => {
            a.lp = lp_out(out);
            b.lp = lp_out(closing);
        }
        12 => {
            b.hp = hp_out(closing);
            a.lp = lp_out(out);
        }
        13 => {
            b.lp = lp_out(closing);
            a.hp = hp_out(out);
        }
        14 => a.hp = 20.0 * 75f32.powf(smooth(ramp(p, 0.5, 1.0))),
        1 | 8 => echo = ramp(p, 0.75, 1.0),
        2 => verb = 0.8 * smooth(lin),
        3 | 4 => {
            a.hp = hp_out(lin * 0.8);
            verb = if l.filter == 4 { 0.7 * smooth(lin) } else { 0.0 };
        }
        _ => {}
    }
    // Effects on A.
    match l.fx {
        1 => verb = verb.max(0.8 * smooth(ramp(p, 0.0, 0.5))),
        2 => verb = verb.max(if p < 1.0 - beat * 0.25 { 0.8 * smooth(ramp(p, 0.5, 1.0)) } else { 0.0 }),
        3 => verb = verb.max(0.9 * smooth(ramp(p, 0.5, 1.0))),
        4 | 6 | 8 | 10 => echo = echo.max(if p < 1.0 - beat * 0.25 { ramp(p, 0.5, 1.0) } else { 0.0 }),
        5 | 7 | 9 | 11 => echo = echo.max(ramp(p, 0.5, 1.0)),
        _ => {}
    }
    a.gain = ga.clamp(0.0, 1.0);
    b.gain = gb.clamp(0.0, 1.0);
    (a, b, echo, verb)
}

impl Engine {
    /// Arms a transition (replacing one that hasn't started).
    pub(crate) fn arm(&mut self, armed: Armed) {
        if self.phase == Phase::Pass {
            log::debug!("mixer: armed {} into {}", armed.a_track, armed.b_track);
            self.sb = Stretch::new(armed.key_lock);
            self.b_started = false;
            self.hold_ms = 0.0;
            let echo_beats = armed.t.layers.and_then(|l| layer_echo_beats(l.fx)).unwrap_or(0.5);
            self.echo.set_delay_ms(armed.t.beat_ms * echo_beats);
            self.loop_buf.clear();
            self.loop_pos = 0;
            self.loop_len = 0;
            self.loop_off = 0;
            self.vinyl_x = None;
            self.reverb_send = 0.0;
            self.echo_send = 0.0;
            self.armed = Some(armed);
            self.report = Report::default();
        }
    }

    /// Drops the transition: A plays on as it is (deck B is stopped by the controller).
    pub(crate) fn cancel(&mut self) {
        if let Some(c) = self.a_pending.take() {
            self.carry.get_or_insert(c);
        }
        self.reset();
    }

    fn reset(&mut self) {
        // The handover is over: a stale `handoff_ready` made the controller skip ahead again.
        let report = Report { handoff_ready: false, handoff_since: None, ..std::mem::take(&mut self.report) };
        let carry = self.carry.take();
        *self = Engine { report, carry, ..Engine::default() };
    }

    /// Source position of the next frame of the main player's stretched stream.
    pub(crate) fn a_src_ms(&self) -> f64 {
        self.a_base_ms + self.sa.source_frame() / FRAMES_PER_MS
    }

    fn settle_len_frames(&self) -> u64 {
        let Some(armed) = self.armed.as_ref() else { return 0 };
        let mut ms = armed.t.settle_ms;
        if armed.t.gain_db.abs() > 0.5 {
            // The bigger the level step, the slower the fader rides it out (9 dB: about 11 s).
            ms = ms.max(4_000.0 + 800.0 * f64::from(armed.t.gain_db.abs()));
        }
        if armed.t.style == Style::EchoOut {
            ms = ms.max(armed.t.beat_ms * 8.0);
        }
        (ms * FRAMES_PER_MS) as u64
    }

    /// The main player's speed while it is the clock before and during the mix.
    fn a_speed(&self) -> f64 {
        let Some(t) = self.armed.as_ref().map(|a| &a.t) else { return 1.0 };
        if self.phase == Phase::Mix || t.pre_glide_ms <= 0.0 {
            return t.a_speed;
        }
        let glide_start = t.mix_start_ms - t.pre_glide_ms;
        1.0 + (t.a_speed - 1.0) * smooth64((self.a_src_ms() - glide_start) / t.pre_glide_ms)
    }

    /// The incoming song's speed: matched during the mix, easing back to 1 after it.
    fn b_speed(&self) -> f64 {
        let Some(t) = self.armed.as_ref().map(|a| &a.t) else { return 1.0 };
        if self.phase == Phase::Mix {
            return t.speed;
        }
        let len = (t.settle_ms * FRAMES_PER_MS).max(1.0);
        let k = self.post_frames as f64 / len;
        if t.settle_ms <= 0.0 || k >= 1.0 {
            1.0
        } else {
            t.speed + (1.0 - t.speed) * smooth64(k)
        }
    }

    /// The level match of the incoming song, easing (in dB, smoothly) to unity after the mix.
    fn post_gain(&self) -> f32 {
        let db = self.armed.as_ref().map_or(0.0, |x| x.t.gain_db);
        if self.phase == Phase::Mix {
            return 10f32.powf(db / 20.0);
        }
        let k = (self.post_frames as f32 / self.settle_len_frames().max(1) as f32).min(1.0);
        10f32.powf(db * (1.0 - smooth(k)) / 20.0)
    }

    /// The incoming song's pitch ratio: shifted during the mix, easing back with its tempo after it.
    fn b_pitch(&self) -> f64 {
        let Some(t) = self.armed.as_ref().map(|a| &a.t) else { return 1.0 };
        let shifted = 2f64.powf(f64::from(t.pitch_semitones) / 12.0);
        if matches!(self.phase, Phase::Armed | Phase::Mix) {
            return shifted;
        }
        let k = self.post_frames as f64 / (t.settle_ms * FRAMES_PER_MS).max(1.0);
        if t.settle_ms <= 0.0 || k >= 1.0 { 1.0 } else { shifted + (1.0 - shifted) * smooth64(k) }
    }

    fn b_frames(&mut self, b: &mut dyn Source, speed: f64, out: &mut [f32]) {
        let entry_ms = self.armed.as_ref().map_or(0.0, |a| a.t.entry_ms);
        let pitch = self.b_pitch();
        self.sb.set_pitch(pitch);
        let mut feed = BFeed { src: b, entry_ms, started: self.b_started };
        self.sb.next(&mut feed, speed, out);
        self.b_started = feed.started;
        self.report.b_pos_ms = entry_ms + self.sb.source_frame() / FRAMES_PER_MS;
    }

    /// Fetches the main player's source for `frames` more at `speed`; false if it has none now.
    fn a_ready(&mut self, a: &mut dyn Source, frames: usize, speed: f64) -> bool {
        let mut f = AFeed {
            src: a,
            pending: &mut self.a_pending,
            track: &self.a_track,
            next_ms: &mut self.a_next_ms,
            broken: &mut self.a_broken,
            wait: Duration::from_millis(50),
        };
        self.sa.ensure(&mut f, frames, speed)
    }

    fn a_frames(&mut self, a: &mut dyn Source, speed: f64, out: &mut [f32]) {
        let mut f = AFeed {
            src: a,
            pending: &mut self.a_pending,
            track: &self.a_track,
            next_ms: &mut self.a_next_ms,
            broken: &mut self.a_broken,
            wait: Duration::ZERO,
        };
        self.sa.next(&mut f, speed, out);
    }

    /// The main player's pitch ratio before and during the mix (reached over the pre-glide).
    fn a_pitch(&self) -> f64 {
        let Some(t) = self.armed.as_ref().map(|a| &a.t) else { return 1.0 };
        let target = 2f64.powf(f64::from(t.a_pitch_semitones) / 12.0);
        if self.phase == Phase::Mix || t.pre_glide_ms <= 0.0 {
            return target;
        }
        let glide_start = t.mix_start_ms - t.pre_glide_ms;
        1.0 + (target - 1.0) * smooth64((self.a_src_ms() - glide_start) / t.pre_glide_ms)
    }

    /// The echo and reverb still ringing (nothing new fed in).
    fn tail(&mut self) -> (f32, f32) {
        let (el, er) = self.echo.run((0.0, 0.0), 0.6);
        let (rl, rr) = self.reverb.run((0.0, 0.0));
        (el + rl, er + rr)
    }

    /// Starts stretching the main player at `chunk` (its first frame is `frac` frames late): a
    /// resampler (pitch follows tempo), or time-stretched when its pitch is set apart.
    fn stretch_a_from(&mut self, chunk: Chunk, frac: f64) {
        let key_lock = self.armed.as_ref().is_some_and(|x| x.t.a_key_lock);
        self.sa = Stretch::new(key_lock);
        self.sa.set_phase(frac);
        self.a_track = chunk.track.clone();
        self.a_base_ms = chunk.pos_ms;
        self.a_next_ms = chunk.pos_ms;
        self.a_pending = Some(chunk);
        self.a_broken = false;
    }

    /// Renders the next block into `out` (cleared first). False when nothing was rendered (the
    /// clock has no data yet).
    pub(crate) fn render(&mut self, a: &mut dyn Source, b: &mut dyn Source, out: &mut Vec<f32>) -> bool {
        out.clear();
        match self.phase {
            Phase::Pass => self.render_pass(a, out),
            Phase::Armed | Phase::Mix => self.render_mix(a, b, out),
            Phase::Settle | Phase::Handoff => {
                self.render_b(a, b, out);
                true
            }
            Phase::Join | Phase::Glide => self.render_main(a, b, out),
        }
    }

    fn render_pass(&mut self, a: &mut dyn Source, out: &mut Vec<f32>) -> bool {
        let Some(mut chunk) = self.carry.take().or_else(|| a.pull(BLOCK, Duration::from_millis(20))) else { return false };
        self.report.a_pos_ms = chunk.end_ms();
        if let Some(armed) = self.armed.as_ref() {
            if *chunk.track == *armed.a_track {
                // The stretcher takes over from the tempo glide or the effect window, whichever
                // starts first (an effect on a plain cut has no glide before it).
                let glide_start = armed.t.mix_start_ms - armed.t.pre_glide_ms.max(armed.t.fx_ms);
                if chunk.pos_ms > armed.t.mix_start_ms + 250.0 {
                    self.reset();
                    self.report.missed = true;
                } else if chunk.end_ms() > glide_start {
                    let k = ((glide_start - chunk.pos_ms) * FRAMES_PER_MS).ceil().max(0.0) as usize;
                    out.extend_from_slice(&chunk.take_front(k).samples);
                    self.stretch_a_from(chunk, 0.0);
                    self.phase = Phase::Armed;
                    return true;
                }
            }
        }
        out.extend_from_slice(&chunk.samples);
        true
    }

    /// Before and during the mix: the main player is the clock, through its stretcher.
    fn render_mix(&mut self, a: &mut dyn Source, b: &mut dyn Source, out: &mut Vec<f32>) -> bool {
        let Some(armed) = self.armed.clone() else { return false };
        let t = &armed.t;
        let beat = (t.beat_ms / t.length_ms.max(1.0)) as f32;
        const SUB: usize = 32;
        let mut abuf = [0.0f32; SUB * 2];
        let mut bbuf = [0.0f32; SUB * 2];
        let loop_beat = ((t.beat_ms / t.a_speed.max(0.1)) * FRAMES_PER_MS) as usize;
        while out.len() < BLOCK * 2 {
            let speed_a = self.a_speed();
            if t.a_key_lock {
                let p = self.a_pitch();
                self.sa.set_pitch(p);
            }
            let ready = self.a_ready(a, SUB, speed_a);
            if self.a_broken {
                // A skip or a seek: drop the mix, the new audio plays as it is.
                out.extend_from_slice(&self.sa.drain());
                self.cancel();
                self.report.missed = true;
                return true;
            }
            if !ready {
                break;
            }
            let a_src = self.a_src_ms();
            // The mix start (put back while deck B was late) and the effect window before it.
            let start = t.mix_start_ms + self.hold_ms;
            let fx_from = start - t.fx_ms;
            if self.phase == Phase::Armed && a_src >= start - 0.01 {
                if self.b_started || b.buffered() >= B_READY_FRAMES || self.hold_ms >= MAX_HOLD_BEATS * t.beat_ms {
                    self.phase = Phase::Mix;
                } else {
                    // Deck B isn't buffered yet (a slow load or seek): rather than a gap, the playing
                    // song goes on another beat (a bar in a blend), staying on the grid.
                    let step = if t.beats == 0 { t.beat_ms } else { 4.0 * t.beat_ms };
                    if self.hold_ms == 0.0 {
                        log::warn!("mixer: deck B not ready at the mix ({} frames), holding", b.buffered());
                    }
                    self.hold_ms += step.max(50.0);
                    self.report.held_ms = self.hold_ms;
                }
            }
            if self.phase == Phase::Mix {
                let p = ((a_src - start) / t.length_ms.max(1.0)) as f32;
                if p >= 1.0 {
                    self.end_mix();
                    break;
                }
                let (fa, fb, send) = match t.layers {
                    Some(l) => {
                        let (fa, fb, echo, verb) = layered(l, p, beat);
                        self.reverb_send = verb;
                        (fa, fb, echo)
                    }
                    None => automation(t.style, p, beat, t.swap_at),
                };
                self.a.set(fa);
                self.b.set(fb);
                self.echo_send = send;
                self.report.progress = p;
                let g = self.post_gain();
                self.b_frames(b, t.speed, &mut bbuf);
                bbuf.iter_mut().for_each(|v| *v *= g);
            } else {
                bbuf.fill(0.0);
                // The lead-in effect over the last bars of the current song.
                if t.fx != OutFx::None && t.fx_ms > 0.0 && a_src >= fx_from {
                    let q = ((a_src - fx_from) / t.fx_ms).clamp(0.0, 1.0) as f32;
                    match t.fx {
                        OutFx::Filter => self.a.set(Fx { hp: 20.0 * 40f32.powf(smooth(q)), ..Fx::FLAT }),
                        OutFx::Reverb => self.reverb_send = 0.9 * smooth(q),
                        OutFx::Echo => self.echo_send = 1.0,
                        OutFx::Riser => {
                            // The bass and body thin out under the rolling loop, a little air on top.
                            self.a.set(Fx { hp: 20.0 * 30f32.powf(smooth((q - 0.25) / 0.75)), ..Fx::FLAT });
                            self.reverb_send = 0.5 * smooth((q - 0.5) / 0.5);
                        }
                        // A spinback rings out in reverb; a brake just stops.
                        OutFx::Spinback => self.reverb_send = 0.6 * smooth((q - 0.5) / 0.5),
                        OutFx::Loop | OutFx::Brake | OutFx::None => {}
                    }
                }
            }
            self.a_frames(a, speed_a, &mut abuf);
            // Loop roll: the window's first beat is captured as it plays, then repeats: whole,
            // then halves, then quarters, up to the cut. The riser captures its first bar, loops
            // it, then rolls down to sixteenths while each repeat plays faster (pitching up to a
            // fourth) and still starts on the grid.
            let riser = t.fx == OutFx::Riser;
            if (riser || t.fx == OutFx::Loop) && self.phase == Phase::Armed && a_src >= fx_from && loop_beat > 64 {
                let q = ((a_src - fx_from) / t.fx_ms.max(1.0)).clamp(0.0, 1.0) as f32;
                let cap = if riser { ((t.fx_ms / 4.0 / t.a_speed.max(0.1)) * FRAMES_PER_MS) as usize } else { loop_beat };
                // An eighth more is kept, to find the slice's first hit in.
                let extra = cap / 8;
                let steps: &[(f32, usize)] = if riser { &[(0.5, 1), (0.75, 2), (0.875, 4), (0.9375, 8)] } else { &[(0.5, 1), (0.75, 2)] };
                let len = (cap / steps.iter().find(|(until, _)| q < *until).map_or(if riser { 16 } else { 4 }, |s| s.1)).max(1);
                if len != self.loop_len {
                    self.loop_len = len;
                    self.loop_pos = 0;
                }
                let rate = if riser { 2f32.powf(5.0 * smooth((q - 0.5) / 0.5) / 12.0) } else { 1.0 };
                // Each repeat eases in and out over 3 ms: the jump back to the slice start clicked
                // ("the looping sounds glitchy").
                let w = (3.0 * FRAMES_PER_MS).min(len as f64 / 8.0).max(1.0) as f32;
                for f in abuf.chunks_exact_mut(2) {
                    if self.loop_buf.len() < (cap + extra) * 2 {
                        self.loop_buf.extend_from_slice(f);
                        if self.loop_buf.len() == (cap + extra) * 2 {
                            // Captured: the hit is the steepest rise in level near the start; the
                            // repeats run from there, already `extra` frames into their first one.
                            self.loop_off = first_hit(&self.loop_buf, extra);
                            self.loop_len = len;
                            self.loop_pos = extra;
                        }
                        continue;
                    }
                    let p = self.loop_pos % len;
                    let env = (p as f32 / w).min((len - p) as f32 / w).min(1.0);
                    let x = self.loop_off as f32 + p as f32 * rate;
                    let last = cap + extra - 1;
                    let (i, fr) = ((x as usize).min(last), x.fract());
                    let j = (i + 1).min(last);
                    for c in 0..2 {
                        f[c] = (self.loop_buf[i * 2 + c] * (1.0 - fr) + self.loop_buf[j * 2 + c] * fr) * env;
                    }
                    self.loop_pos += 1;
                }
            }
            // Brake / spinback: the window's audio is kept as it plays; over its second half the
            // output reads it back slowing to a stop (brake: the read falls behind what's kept), or
            // backwards fast and slowing (spinback), fading as the record stops.
            if t.fx.vinyl() && self.phase == Phase::Armed && a_src >= fx_from {
                let kept = self.loop_buf.len() / 2;
                self.loop_buf.extend_from_slice(&abuf);
                let q = ((a_src - fx_from) / t.fx_ms.max(1.0)).clamp(0.0, 1.0);
                if q >= 0.5 {
                    let mut x = *self.vinyl_x.get_or_insert(kept as f64);
                    let step_q = SUB as f64 / FRAMES_PER_MS / t.fx_ms.max(1.0) / 0.5 / SUB as f64;
                    let mut q2 = (q - 0.5) / 0.5;
                    for f in abuf.chunks_exact_mut(2) {
                        let rate = if t.fx == OutFx::Brake { (1.0 - q2).powi(2) } else { -3.0 * (1.0 - q2) };
                        let fade = if t.fx == OutFx::Brake { rate.sqrt() } else { 1.0 - q2 } as f32;
                        let last = (self.loop_buf.len() / 2).saturating_sub(2) as f64;
                        x = (x + rate).clamp(0.0, last);
                        let (i, fr) = (x as usize, x.fract() as f32);
                        for c in 0..2 {
                            f[c] = (self.loop_buf[i * 2 + c] * (1.0 - fr) + self.loop_buf[(i + 1) * 2 + c] * fr) * fade;
                        }
                        q2 = (q2 + step_q).min(1.0);
                    }
                    self.vinyl_x = Some(x);
                }
            }
            for i in 0..SUB {
                let (al, ar) = (abuf[i * 2], abuf[i * 2 + 1]);
                let (el, er) = self.echo.run((al * self.echo_send, ar * self.echo_send), 0.6);
                let (rl, rr) = self.reverb.run((al * self.reverb_send, ar * self.reverb_send));
                let (xl, xr) = self.a.run(al, ar);
                let (yl, yr) = if self.phase == Phase::Mix { self.b.run(bbuf[i * 2], bbuf[i * 2 + 1]) } else { (0.0, 0.0) };
                out.push((xl + yl + el + rl).clamp(-1.0, 1.0));
                out.push((xr + yr + er + rr).clamp(-1.0, 1.0));
            }
            self.report.a_pos_ms = self.a_src_ms();
        }
        !out.is_empty()
    }

    fn end_mix(&mut self) {
        self.post_frames = 0;
        // The effects ring out on their own (nothing more fed in).
        self.reverb_send = 0.0;
        self.echo_send = 0.0;
        self.a.set(Fx::MUTE);
        self.b.set(Fx::FLAT);
        self.report.progress = 1.0;
        self.sa = Stretch::new(false);
        self.a_pending = None;
        let key_lock = self.armed.as_ref().is_some_and(|x| x.key_lock);
        if key_lock {
            // WSOLA can't be continued sample exactly: B returns to its own tempo first.
            self.phase = Phase::Settle;
        } else {
            self.phase = Phase::Handoff;
            self.report.handoff_ready = true;
            self.report.handoff_since = Some(Instant::now());
        }
    }

    /// After the mix, deck B alone; the main player is dropped until it plays B in line.
    fn render_b(&mut self, a: &mut dyn Source, b: &mut dyn Source, out: &mut Vec<f32>) {
        let mut buf = vec![0.0f32; BLOCK * 2];
        let speed = self.b_speed();
        let g = self.post_gain();
        self.b_frames(b, speed, &mut buf);
        for f in buf.chunks_exact(2) {
            let (bl, br) = self.b.run(f[0] * g, f[1] * g);
            let (el, er) = self.tail();
            out.push((bl + el).clamp(-1.0, 1.0));
            out.push((br + er).clamp(-1.0, 1.0));
        }
        self.post_frames += BLOCK as u64;
        match self.phase {
            Phase::Settle => {
                // A plays on underneath until the handoff: keep it moving (dropped).
                let _ = a.pull(BLOCK, Duration::ZERO);
                if self.post_frames >= self.settle_len_frames() && self.b_speed() == 1.0 {
                    self.phase = Phase::Handoff;
                    self.report.handoff_ready = true;
                    self.report.handoff_since = Some(Instant::now());
                }
            }
            Phase::Handoff => self.line_up(a),
            _ => {}
        }
    }

    /// Drops the main player's frames until they reach B's position; then the join starts.
    fn line_up(&mut self, a: &mut dyn Source) {
        // B is whatever the main player plays after A (a relinked copy of B has another URI).
        let Some(a_track) = self.armed.as_ref().map(|x| x.a_track.clone()) else { return };
        let now = self.report.b_pos_ms;
        for _ in 0..64 {
            let Some(mut c) = self.carry.take().or_else(|| a.pull(8_192, Duration::ZERO)) else { return };
            if *c.track == *a_track || c.end_ms() <= now {
                continue;
            }
            if c.pos_ms <= now + 0.5 {
                let exact = ((now - c.pos_ms) * FRAMES_PER_MS).max(0.0);
                c.take_front(exact.floor() as usize);
                self.stretch_a_from(c, exact.fract());
                self.phase = Phase::Join;
                self.join_done = 0;
                return;
            }
            // Ahead of B: wait for B to get there.
            self.carry = Some(c);
            return;
        }
    }

    /// The main player as the clock again: the join from deck B, then the glide back to its own
    /// tempo; plain once at 1×.
    fn render_main(&mut self, a: &mut dyn Source, b: &mut dyn Source, out: &mut Vec<f32>) -> bool {
        let speed = self.b_speed();
        let g = self.post_gain();
        if !self.a_ready(a, BLOCK, speed) && !self.a_broken {
            return false;
        }
        if self.a_broken {
            out.extend_from_slice(&self.sa.drain());
            self.cancel();
            self.report.done = true;
            return true;
        }
        let mut abuf = vec![0.0f32; BLOCK * 2];
        self.a_frames(a, speed, &mut abuf);
        if self.phase == Phase::Join {
            let mut bbuf = vec![0.0f32; BLOCK * 2];
            self.b_frames(b, speed, &mut bbuf);
            for i in 0..BLOCK {
                let w = (self.join_done as f32 / JOIN_FRAMES as f32).min(1.0);
                let (bl, br) = self.b.run(bbuf[i * 2], bbuf[i * 2 + 1]);
                let (el, er) = self.tail();
                out.push(((abuf[i * 2] * w + bl * (1.0 - w)) * g + el).clamp(-1.0, 1.0));
                out.push(((abuf[i * 2 + 1] * w + br * (1.0 - w)) * g + er).clamp(-1.0, 1.0));
                self.join_done += 1;
            }
            if self.join_done >= JOIN_FRAMES {
                self.phase = Phase::Glide;
                self.report.done = true;
            }
        } else {
            for f in abuf.chunks_exact(2) {
                let (el, er) = self.tail();
                out.push((f[0] * g + el).clamp(-1.0, 1.0));
                out.push((f[1] * g + er).clamp(-1.0, 1.0));
            }
        }
        self.post_frames += BLOCK as u64;
        self.report.a_pos_ms = self.a_src_ms();
        if self.phase == Phase::Glide && speed == 1.0 && self.post_frames >= self.settle_len_frames() {
            // Back at 1×: the rest of the stretcher's source, then the plain path.
            out.extend_from_slice(&self.sa.drain());
            if let Some(c) = self.a_pending.take() {
                self.carry = Some(c);
            }
            let done = self.report.done;
            self.reset();
            self.report.done = done;
        }
        true
    }
}

// ---------------------------------------------------------------------------------------------
// The running mixer (process-wide)
// ---------------------------------------------------------------------------------------------

pub(crate) struct Mixer {
    pub ring_a: Arc<Ring>,
    pub ring_b: Arc<Ring>,
    pub engine: Mutex<Engine>,
    stop: AtomicBool,
    /// The AudioTrack runs (the main player started it; the mixer stops it only when idle).
    running: AtomicBool,
    a_stopped: AtomicBool,
    paused: AtomicBool,
    thread: Mutex<Option<std::thread::JoinHandle<()>>>,
}

static MIXER: Mutex<Option<Arc<Mixer>>> = parking_lot::const_mutex(None);
static EXITED: OnceLock<(Mutex<bool>, Condvar)> = OnceLock::new();

fn exited() -> &'static (Mutex<bool>, Condvar) {
    EXITED.get_or_init(|| (Mutex::new(true), Condvar::new()))
}

pub(crate) fn current() -> Option<Arc<Mixer>> {
    MIXER.lock().clone()
}

/// Starts the mixer thread (no-op if it runs).
pub(crate) fn start() -> Arc<Mixer> {
    let mut slot = MIXER.lock();
    if let Some(m) = slot.as_ref() {
        return m.clone();
    }
    let mixer = Arc::new(Mixer {
        ring_a: Ring::new(RING_A_FRAMES),
        ring_b: Ring::new(RING_B_FRAMES),
        engine: Mutex::new(Engine::default()),
        stop: AtomicBool::new(false),
        running: AtomicBool::new(true),
        a_stopped: AtomicBool::new(false),
        paused: AtomicBool::new(false),
        thread: Mutex::new(None),
    });
    *exited().0.lock() = false;
    let m = mixer.clone();
    let handle = std::thread::Builder::new().name("vibe-dj-mixer".into()).spawn(move || m.run());
    match handle {
        Ok(h) => *mixer.thread.lock() = Some(h),
        Err(e) => log::error!("mixer thread: {e}"),
    }
    *slot = Some(mixer.clone());
    log::info!("vibe dj mixer started");
    mixer
}

/// Stops the mixer: the main player's sink writes to the AudioTrack directly again.
pub(crate) fn stop() {
    let Some(m) = MIXER.lock().clone() else { return };
    m.stop.store(true, Ordering::Release);
    m.ring_a.close();
    m.ring_b.close();
    let handle = m.thread.lock().take();
    if let Some(h) = handle {
        let _ = h.join();
    }
    *MIXER.lock() = None;
    let (lock, cond) = exited();
    *lock.lock() = true;
    cond.notify_all();
    log::info!("vibe dj mixer stopped");
}

/// Main player sink: `true` when the mixer took the packet.
pub(crate) fn sink_write(pcm: Vec<f32>) -> Result<bool, Vec<f32>> {
    let Some(m) = current() else { return Err(pcm) };
    let (track, pos) = crate::engine::player_host::player()
        .and_then(|p| p.last_decoded())
        .map(|d| (Arc::<str>::from(d.track_id.to_uri().unwrap_or_default()), f64::from(d.position_ms)))
        .unwrap_or_else(|| (Arc::from(""), 0.0));
    m.a_stopped.store(false, Ordering::Release);
    if m.ring_a.push(track, pos, pcm) {
        return Ok(true);
    }
    // Closed while stopping: wait (bounded) for the mixer thread to stop writing first.
    let (lock, cond) = exited();
    let mut done = lock.lock();
    if !*done {
        cond.wait_for(&mut done, Duration::from_millis(300));
    }
    Ok(false)
}

/// Main player sink start / stop while the mixer runs (`true`: handled).
pub(crate) fn sink_started() -> bool {
    let Some(m) = current() else { return false };
    m.a_stopped.store(false, Ordering::Release);
    if !m.running.swap(true, Ordering::AcqRel) {
        if let Some(audio) = bridge::audio() {
            audio.start();
        }
    }
    true
}

pub(crate) fn sink_stopped() -> bool {
    let Some(m) = current() else { return false };
    m.a_stopped.store(true, Ordering::Release);
    true
}

impl Mixer {
    /// Pauses / resumes the output (the controller follows the main player's play state while B
    /// is the clock).
    pub(crate) fn set_paused(&self, paused: bool) {
        self.paused.store(paused, Ordering::Release);
        if !paused && !self.running.swap(true, Ordering::AcqRel) {
            if let Some(audio) = bridge::audio() {
                audio.start();
            }
        }
    }

    fn b_is_clock(&self) -> bool {
        matches!(self.engine.lock().phase, Phase::Settle | Phase::Handoff)
    }

    fn run(self: Arc<Self>) {
        let mut a: Arc<Ring> = self.ring_a.clone();
        let mut b: Arc<Ring> = self.ring_b.clone();
        let mut out = Vec::with_capacity(BLOCK * 4);
        while !self.stop.load(Ordering::Acquire) {
            let b_clock = self.b_is_clock();
            let idle = self.paused.load(Ordering::Acquire)
                || (!b_clock && self.a_stopped.load(Ordering::Acquire) && self.ring_a.buffered_frames() == 0);
            if idle {
                if self.running.swap(false, Ordering::AcqRel) {
                    if let Some(audio) = bridge::audio() {
                        audio.stop();
                    }
                }
                std::thread::sleep(Duration::from_millis(15));
                continue;
            }
            let rendered = self.engine.lock().render(&mut a, &mut b, &mut out);
            if !rendered || out.is_empty() {
                continue;
            }
            if !self.running.swap(true, Ordering::AcqRel) {
                if let Some(audio) = bridge::audio() {
                    audio.start();
                }
            }
            if let Some(audio) = bridge::audio() {
                if !audio.write_f32(&out) {
                    std::thread::sleep(Duration::from_millis(10));
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_loop_starts_on_its_first_hit() {
        let w = FRAMES_PER_MS as usize;
        // 20 ms of quiet, then the hit.
        let mut buf = vec![0.001f32; 400 * w];
        buf[40 * w..60 * w].iter_mut().for_each(|v| *v = 0.8);
        let at = first_hit(&buf, 50 * w);
        assert!(at.abs_diff(20 * w) <= w, "{at}");
        // A slice that starts on the hit stays as it is.
        assert_eq!(first_hit(&vec![0.8f32; 400 * w], 50 * w), 0);
    }

    struct Tone {
        track: Arc<str>,
        pos_frames: u64,
        hz: f32,
        limit: u64,
    }
    impl Source for Tone {
        fn pull(&mut self, max: usize, _: Duration) -> Option<Chunk> {
            if self.pos_frames >= self.limit {
                return None;
            }
            let n = (max as u64).min(self.limit - self.pos_frames) as usize;
            let samples = (0..n)
                .flat_map(|i| {
                    let t = (self.pos_frames + i as u64) as f32 / 44_100.0;
                    let v = (std::f32::consts::TAU * self.hz * t).sin() * 0.3;
                    [v, v]
                })
                .collect();
            let c = Chunk { track: self.track.clone(), pos_ms: self.pos_frames as f64 / 44.1, samples };
            self.pos_frames += n as u64;
            Some(c)
        }
    }

    fn plan(style: Style, speed: f64, key_lock: bool) -> Transition {
        let (a_speed, b_speed, pre) = if key_lock { (1.0, speed, 0.0) } else { (1.0 / speed.sqrt(), speed.sqrt(), 2_000.0) };
        Transition {
            style,
            mix_start_ms: 3_000.0,
            length_ms: 2_000.0,
            beats: 4,
            entry_ms: 500.0,
            speed: b_speed,
            a_speed,
            pre_glide_ms: pre,
            settle_ms: 1_000.0,
            gain_db: 0.0,
            beat_ms: 500.0,
            pitch_semitones: 0.0,
            a_pitch_semitones: 0.0,
            a_key_lock: false,
            fx: OutFx::None,
            fx_ms: 0.0,
            swap_at: 0.5,
            why: String::new(),
            layers: None,
        }
    }

    /// Runs a whole transition: the main player switches to B's song (from 0, behind deck B) once
    /// the handoff is asked for; returns how far apart the two streams were at the join.
    fn run_through(style: Style, key_lock: bool) -> f64 {
        run_through_as(style, key_lock, "b")
    }

    /// The DJ's usual move: A eases its tempo and pitch (time-stretched) with a loop roll into a cut.
    #[test]
    fn pitched_a_with_fx_cuts_and_hands_off() {
        for fx in OutFx::ALL {
            let mut t = plan(Style::Cut, 1.03, false);
            t.a_key_lock = true;
            t.a_pitch_semitones = 1.0;
            t.speed = 1.0;
            t.settle_ms = 0.0;
            t.length_ms = 30.0;
            t.fx = fx;
            t.fx_ms = 1_000.0;
            assert!(run_with(t, "b").is_finite(), "{fx:?}");
        }
    }

    /// A brake slows the playing song to a stop: its level falls away over the last beat, then B.
    #[test]
    fn a_brake_stops_the_record_before_the_cut() {
        let mut t = plan(Style::Cut, 1.0, false);
        (t.length_ms, t.pre_glide_ms, t.speed, t.a_speed) = (30.0, 0.0, 1.0, 1.0);
        (t.fx, t.fx_ms) = (OutFx::Brake, 1_000.0);
        let mut eng = Engine::default();
        eng.arm(Armed { a_track: "a".into(), b_track: "b".into(), t, key_lock: false });
        let mut a = Tone { track: "a".into(), pos_frames: 0, hz: 220.0, limit: u64::MAX };
        let mut b = Tone { track: "b".into(), pos_frames: 0, hz: 330.0, limit: u64::MAX };
        let mut out = Vec::new();
        let mut all = Vec::new();
        while eng.phase != Phase::Mix && eng.phase != Phase::Handoff && all.len() < 44_100 * 2 * 10 {
            eng.render(&mut a, &mut b, &mut out);
            all.extend_from_slice(&out);
        }
        // 2.0–2.5 s: full; 2.5–3.0 s braking, the last 100 ms near silent (cut at 3 s).
        let peak = |from: f64, to: f64| all[(from * 88.2) as usize..(to * 88.2) as usize].iter().map(|v| v.abs()).fold(0.0, f32::max);
        assert!(peak(2_100.0, 2_400.0) > 0.25 && peak(2_880.0, 2_980.0) < 0.1, "{} {}", peak(2_100.0, 2_400.0), peak(2_880.0, 2_980.0));
    }

    /// Deck B late (a slow load or seek): the cut waits on the beat with the playing song going on,
    /// never a gap, and goes as soon as B is buffered.
    #[test]
    fn a_late_deck_b_holds_the_cut_without_a_gap() {
        struct Late {
            tone: Tone,
            ready: bool,
        }
        impl Source for Late {
            fn pull(&mut self, max: usize, w: Duration) -> Option<Chunk> {
                if self.ready { self.tone.pull(max, w) } else { None }
            }
            fn buffered(&self) -> usize {
                if self.ready { usize::MAX } else { 0 }
            }
        }
        let mut t = plan(Style::Cut, 1.0, false);
        t.length_ms = 30.0;
        t.pre_glide_ms = 0.0;
        t.speed = 1.0;
        t.a_speed = 1.0;
        let mut eng = Engine::default();
        eng.arm(Armed { a_track: "a".into(), b_track: "b".into(), t, key_lock: false });
        let mut a = Tone { track: "a".into(), pos_frames: 0, hz: 220.0, limit: u64::MAX };
        let mut b = Late { tone: Tone { track: "b".into(), pos_frames: 0, hz: 330.0, limit: u64::MAX }, ready: false };
        let mut out = Vec::new();
        let mut all = Vec::new();
        for i in 0..2_000 {
            // B arrives a second after the planned cut (3 s).
            b.ready = eng.a_src_ms() > 4_000.0;
            eng.render(&mut a, &mut b, &mut out);
            all.extend_from_slice(&out);
            if eng.phase == Phase::Handoff || eng.phase == Phase::Settle {
                assert!(eng.report.held_ms >= 1_000.0 && eng.report.held_ms % 500.0 == 0.0, "held {}", eng.report.held_ms);
                // No silent stretch anywhere (20 ms windows).
                for w in all.chunks(882 * 2) {
                    assert!(w.iter().map(|v| v.abs()).fold(0.0, f32::max) > 0.05, "a gap in the output");
                }
                return;
            }
            assert!(i < 1_999, "never mixed: {:?}", eng.phase);
        }
    }

    /// The main player may play B under a relinked URI: it must still line up, and end the handover.
    #[test]
    fn relinked_b_lines_up_and_clears_handoff() {
        assert!(run_through_as(Style::ALL[0], false, "b-relinked").is_finite());
    }

    fn run_through_as(style: Style, key_lock: bool, main_b_track: &str) -> f64 {
        let mut t = plan(style, 1.03, key_lock);
        t.style = style;
        run_with_lock(t, main_b_track, key_lock)
    }

    fn run_with(t: Transition, main_b_track: &str) -> f64 {
        run_with_lock(t, main_b_track, false)
    }

    fn run_with_lock(t: Transition, main_b_track: &str, key_lock: bool) -> f64 {
        let style = t.style;
        let mut eng = Engine::default();
        eng.arm(Armed { a_track: "a".into(), b_track: "b".into(), t, key_lock });
        let mut a = Tone { track: "a".into(), pos_frames: 0, hz: 220.0, limit: u64::MAX };
        let mut b = Tone { track: "b".into(), pos_frames: 0, hz: 330.0, limit: u64::MAX };
        let mut main_b = Tone { track: main_b_track.into(), pos_frames: 0, hz: 330.0, limit: u64::MAX };
        let mut out = Vec::new();
        let mut gap = f64::NAN;
        let mut seen_mix = false;
        for _ in 0..20_000 {
            let src: &mut dyn Source = if eng.report.handoff_ready { &mut main_b } else { &mut a };
            let before = eng.phase;
            eng.render(src, &mut b, &mut out);
            seen_mix |= eng.phase == Phase::Mix;
            if before == Phase::Handoff && eng.phase == Phase::Join {
                gap = (eng.a_src_ms() - eng.report.b_pos_ms).abs();
            }
            if eng.report.done && eng.phase == Phase::Pass {
                assert!(seen_mix, "{style:?}");
                assert!(!eng.report.handoff_ready, "{style:?}: handoff still flagged after the mix");
                return gap;
            }
        }
        panic!("{style:?} (key lock {key_lock}) never finished: {:?}", eng.phase);
    }

    #[test]
    fn mixes_glides_and_hands_off_in_line() {
        for style in Style::ALL {
            for key_lock in [false, true] {
                let gap = run_through(style, key_lock);
                assert!(gap < 0.05, "{style:?} key lock {key_lock}: {gap} ms apart");
            }
        }
    }

    #[test]
    fn a_skip_during_the_mix_cancels_it() {
        let mut eng = Engine::default();
        eng.arm(Armed { a_track: "a".into(), b_track: "b".into(), t: plan(Style::Crossfade, 1.0, false), key_lock: false });
        let mut a = Tone { track: "a".into(), pos_frames: 44_100 * 3, hz: 220.0, limit: u64::MAX };
        let mut b = Tone { track: "b".into(), pos_frames: 0, hz: 330.0, limit: u64::MAX };
        let mut out = Vec::new();
        eng.render(&mut a, &mut b, &mut out);
        eng.render(&mut a, &mut b, &mut out);
        assert_eq!(eng.phase, Phase::Mix);
        let mut other = Tone { track: "c".into(), pos_frames: 0, hz: 100.0, limit: u64::MAX };
        eng.render(&mut other, &mut b, &mut out);
        assert_eq!(eng.phase, Phase::Pass);
        assert!(eng.report.missed);
        // The new song's audio isn't lost.
        assert!(eng.render(&mut other, &mut b, &mut out));
    }

    #[test]
    fn the_current_song_eases_into_the_meeting_tempo() {
        let mut eng = Engine::default();
        let t = plan(Style::Crossfade, 1.04, false);
        let target = t.a_speed;
        eng.arm(Armed { a_track: "a".into(), b_track: "b".into(), t, key_lock: false });
        let mut a = Tone { track: "a".into(), pos_frames: 0, hz: 220.0, limit: u64::MAX };
        let mut b = Tone { track: "b".into(), pos_frames: 0, hz: 330.0, limit: u64::MAX };
        let mut out = Vec::new();
        let mut last = 1.0;
        while eng.phase != Phase::Mix {
            eng.render(&mut a, &mut b, &mut out);
            let s = eng.a_speed();
            assert!(s <= last + 1e-9, "the speed only eases one way");
            last = s;
        }
        assert!((eng.a_speed() - target).abs() < 1e-6);
    }

    #[test]
    fn automation_ends_on_b() {
        for style in Style::ALL {
            let (a, b, _) = automation(style, 1.0, 0.125, 0.5);
            assert!(a.gain < 0.01, "{style:?}");
            assert!(b.gain > 0.99 && b.low_db.abs() < 0.01, "{style:?}");
        }
        // The pickup swap: the next song whole on the one, the playing song already leaving.
        let (a, b, _) = automation(Style::BassSwap, 0.2, 0.2, 0.2);
        assert!(b.gain > 0.99 && b.low_db > -0.5 && a.low_db < -39.0);
        let (a, _, _) = automation(Style::BassSwap, 0.6, 0.2, 0.2);
        assert!(a.gain < 0.75 && a.mid_db < -6.0, "{} {}", a.gain, a.mid_db);
        // The swap on the last downbeat: the playing song's bass and fader stay up until its last beat.
        let beat = 1.0 / 32.0;
        for i in 0..=320 {
            let p = i as f32 / 320.0;
            let (a, b, _) = automation(Style::BassSwap, p, beat, 1.0);
            if p < 1.0 - beat {
                assert!(a.gain > 0.99 && b.low_db < -39.0, "p {p}");
            }
        }
    }
}
