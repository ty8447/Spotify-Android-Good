package com.taehagen.spotifygood.vibedj

import kotlinx.serialization.Serializable

/** `dj.state`: what Vibe DJ is doing (sent 4×/s while mixing, 1×/s otherwise). */
@Serializable
data class DjState(
    val mode: String = "off",
    val status: String = "",
    /** pass | armed | mix | settle | handoff | join | glide */
    val phase: String = "pass",
    val progress: Float = 0f,
    val aPosMs: Long = 0,
    val bPosMs: Long = 0,
    val current: String? = null,
    val next: String? = null,
    val analyzing: String? = null,
    val pending: Int = 0,
    val poolSize: Int = 0,
    val target: DjTarget? = null,
    val locked: String? = null,
    val elapsedMs: Long = 0,
    /** What the pool came from, as said when starting. */
    val source: DjSourceInfo? = null,
) {
    val active get() = mode == "dj"
    val mixing get() = phase == "mix"
}

/**
 * A playlist, album, Liked Songs or song chosen to mix from ([kind]: "playlist" | "album" |
 * "collection" | "track"), with what the picker shows of it.
 */
@Serializable
data class DjPick(
    val uri: String,
    val name: String,
    val kind: String,
    val image: String? = null,
    val detail: String? = null,
    /** A song chosen from inside a playlist or album: that list's uri. */
    val from: String? = null,
)

@Serializable
data class DjSourceInfo(val kind: String = "", val name: String? = null)

@Serializable
data class DjTarget(val uri: String, val asap: Boolean = false, val path: List<String> = emptyList())

@Serializable
data class DjPhrase(val startMs: Long = 0, val bars: Int = 8, val kind: String = "body")

@Serializable
data class DjTrack(
    val uri: String = "",
    val name: String = "",
    val artist: String = "",
    val durationMs: Long = 0,
    val bpm: Float? = null,
    val key: String? = null,
    val camelot: String? = null,
    val barsMs: List<Long> = emptyList(),
    /** Per bar, 0–255. */
    val energy: List<Int> = emptyList(),
    val phrases: List<DjPhrase> = emptyList(),
)

@Serializable
data class DjTransition(
    /** crossfade | bassSwap | filterSweep | echoOut | cut */
    val style: String = "crossfade",
    val mixStartMs: Double = 0.0,
    val lengthMs: Double = 0.0,
    val beats: Int = 0,
    val entryMs: Double = 0.0,
    val speed: Double = 1.0,
    /** The current song's speed when the mix starts (it eases there over [preGlideMs]). */
    val aSpeed: Double = 1.0,
    val preGlideMs: Double = 0.0,
    val settleMs: Double = 0.0,
    val gainDb: Float = 0f,
    val beatMs: Double = 500.0,
    /** The current song's pitch by the mix (semitones), reached with its tempo. */
    val aPitchSemitones: Float = 0f,
    /** The effect into the mix: none | filter | reverb | echo | loop. */
    val fx: String = "none",
    /** How long the effect leads in before the mix. */
    val fxMs: Double = 0.0,
    /** Blends: where the basslines trade (0–1 of the mix). */
    val swapAt: Float = 0.5f,
)

/** `dj.plan`: the planned mix (null when none). */
@Serializable
data class DjPlan(
    val current: DjTrack = DjTrack(),
    val next: DjTrack = DjTrack(),
    val transition: DjTransition = DjTransition(),
    val reasons: List<String> = emptyList(),
    val score: Float = 0f,
)

@Serializable
data class DjLength(val kind: String = "club", val min: Float = 0.25f, val max: Float = 0.5f)

@Serializable
data class DjPrefs(
    val length: DjLength = DjLength(),
    val harmonic: Boolean = true,
    /** Off: pitch follows tempo like a turntable (smoother glides); on: WSOLA keeps the key. */
    val keyLock: Boolean = false,
    /** EQ blends by default where leads don't clash; cuts on the one otherwise (always allowed). */
    val styles: List<String> = DjStyle.entries.map { it.id },
    val energyArc: String = "journey",
    val sessionMinutes: Int = 60,
    val noRepeat: Int = 50,
    val maxTempoShift: Float = 0.08f,
    /** Effects the current song may lead into the cut with. */
    val fx: List<String> = DjFx.entries.map { it.id },
    /** Analyze the songs that could follow the next one early, and avoid dead ends. */
    val planAhead: Boolean = true,
    /** The event the set plays for ([DjEvent]); "any": no preference. */
    val event: String = "any",
)

/** [help]: what it does and an example (shown on a long press). */
enum class DjFx(val id: String, val label: String, val help: Pair<String, String>) {
    FILTER("filter", "Filter sweep", "A filter closes over the playing song so it thins out, then the next one hits on the downbeat." to "The old song goes muffled over two bars and the new chorus lands clean."),
    REVERB("reverb", "Reverb build", "The last beats wash into a growing reverb, so the old song dissolves as the next one starts." to "A sung line trails off into a big hall as the next drop hits."),
    ECHO("echo", "Echo out", "The last beat repeats and fades under the next song." to "\"…tonight, tonight, tonight\" echoes away while the new beat starts."),
    LOOP("loop", "Loop roll", "The last beat repeats in shorter and shorter slices into the cut." to "A snare rolls 1/2 → 1/4 → 1/8 beat and the next song drops in."),
    RISER("riser", "Loop riser", "A short slice loops while its pitch and volume rise, building tension into the next song's drop." to "Eight bars of a looped vocal climbing up before a festival-style drop."),
    BRAKE("brake", "Vinyl brake", "The playing record slows to a stop like a turntable's stop button. Used when tempos are far apart or the energy steps down." to "A 128 BPM club track grinds to a halt and a 95 BPM hip-hop song starts."),
    SPINBACK("spinback", "Spinback", "The record is spun backwards with a whoosh and the next song slams in. Used for jumps up in energy or tempo." to "A mellow R&B song spins back and a high-energy track kicks in."),
}

@Serializable
data class DjPoolTrack(val uri: String, val name: String = "", val artist: String = "", val local: Boolean = false)

enum class DjStyle(val id: String, val label: String, val help: Pair<String, String>) {
    BASS_SWAP("bassSwap", "Bass swap", "Both songs play together on the beat. The next song's bass stays cut until the swap, then the basslines trade on a downbeat, so only one bass plays at a time." to "The new song's vocal comes in over the old beat; at its drop, its bass takes over."),
    CROSSFADE("crossfade", "Blend", "A beat-matched fade from one song into the next." to "Two house tracks overlap for 16 bars, one slowly giving way to the other."),
    FILTER_SWEEP("filterSweep", "Filter sweep", "The next song rises from under a low-pass filter while the old one thins out. It hides notes and instruments that don't quite match." to "A piano track opens up underneath a synth track's last phrase."),
    ECHO_OUT("echoOut", "Echo out", "The old song echoes out as the next one starts." to "The last line repeats and fades while the new intro plays."),
    CUT("cut", "Cut on the phrase", "A clean switch on the first beat of a phrase, used where songs would clash or a drop calls for it." to "The chorus ends and the next song's drop hits on the one.");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: CROSSFADE
    }
}

enum class DjSource(val id: String, val label: String, val unavailable: String) {
    CONTEXT("context", "This playlist", "this song isn't playing from a playlist or album"),
    QUEUE("queue", "Queue", "nothing is queued"),
    DOWNLOADS("downloads", "Downloads", "no songs are downloaded"),
    RADIO("radio", "Spotify radio", "it needs a connection"),
}

/** The kind of event: songs that suit it are mixed in first. */
enum class DjEvent(val id: String, val label: String, val help: Pair<String, String>) {
    ANY("any", "Any", "No preference: songs are chosen by how well they mix." to "A playlist you already trust."),
    WARM_UP("warmUp", "Warm-up", "Mid-tempo (110–124 BPM), easy grooves that don't peak too soon." to "The first hour, as people arrive."),
    CLUB("club", "Club", "Peak time: a steady four-on-the-floor kick at 120–130 BPM, hitting hard." to "A dance floor at midnight."),
    FESTIVAL("festival", "Festival", "Big-room: fast (126–150 BPM), hard and bright, made for drops." to "A main stage or a big-room EDM set."),
    PARTY("party", "Party", "Upbeat and busy songs of any style, 95–130 BPM." to "A house party or a pregame."),
    HIP_HOP("hipHop", "Hip-hop", "Rap over half-time and boom-bap beats (80–105 BPM, or double-time)." to "A hip-hop night or a car ride."),
    WORKOUT("workout", "Workout", "Fast, driving and busy, 120–150 BPM." to "A run or a gym session."),
    LATE_NIGHT("lateNight", "Late night", "Deep and steady four-on-the-floor, few vocals, nothing harsh." to "After-hours, 2 a.m."),
    CASUAL("casual", "Casual", "Mid-tempo, smooth songs that keep a good mood without taking over." to "Friends hanging out, a barbecue."),
    LOUNGE("lounge", "Lounge", "Slower (80–115 BPM) and soft." to "A bar or a chill evening."),
    BACKGROUND("background", "Dinner", "Soft, gentle songs with few vocals, so people can talk over them." to "A dinner party."),
    FOCUS("focus", "Focus", "Mostly instrumental and calm." to "Working or studying."),
}

/** The energy arcs, with what each does and an example (long press). */
enum class DjArc(val id: String, val label: String, val help: Pair<String, String>) {
    STEADY("steady", "Keep the vibe", "Picks songs close to the energy of what's playing, so the room stays where it is." to "A dinner playlist stays mellow all night."),
    BUILD("build", "Build up", "Raises the energy a little with each song over the session length." to "A 60-minute pregame starts relaxed and ends at full energy."),
    JOURNEY("journey", "Warm up → peak → cool down", "Warms up, peaks 60% of the way through the session, then winds down." to "A 2-hour party: easy openers, the big tracks around 70 minutes in, softer songs to close."),
    PEAK("peak", "Peak time", "Keeps the energy high the whole time with driving songs." to "A workout or a late-night dance floor."),
}

@Serializable
/** Analyzed songs, their size, and how many have the newer sound fingerprint (the rest are redone in the background). */
data class DjCacheInfo(val tracks: Int = 0, val bytes: Long = 0, val withSound: Int = 0)
