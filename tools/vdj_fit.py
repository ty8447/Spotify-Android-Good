#!/usr/bin/env python3
"""Vibe DJ review logs -> what makes a transition good.

    python3 tools/vdj_fit.py log1.json [log2.json ...] [--replay replay.jsonl]

Reads the app's review exports ("Share log"; v1 or v2), dedupes the mixes by id and reports:
  1. each round's numbers (by planner version, else by file): rated, good+ %, bad %, and the
     rate of each issue tag: the numbers a new round has to beat;
  2. the same by transition kind (cut / blend, effect, decision branch);
  3. how each measurable feature of a mix goes with its rating and with the main issues
     (correlation, strongest first): which measures actually tell good mixes from bad;
  4. ridge-regression weights for the rating on the standardized features (what to weigh);
  5. with --replay (the output of the ignored Rust test `replays_a_review_log`), what the current
     planner would now do differently for the mixes rated bad.
No dependencies beyond the standard library.
"""
import json
import math
import sys
from collections import Counter, defaultdict

SCORE = {"bad": 0.0, "okay": 1.0, "good": 2.0, "amazing": 3.0}
ISSUES = ["wrong_vibe", "energy_jump", "awkward_cut", "rhythm", "cut_lyrics", "lyrics_overlap",
          "should_blend", "too_short", "fx_wrong", "click", "too_early", "too_late", "bad_fade"]


def log_bands(side):
    t = side.get("timbre") or []
    return [math.log10(max(x, 1e-5)) for x in t[:8]]


def camelot_gap(a, b):
    try:
        na, ma, nb, mb = int(a[:-1]), a[-1], int(b[:-1]), b[-1]
    except (TypeError, ValueError, IndexError):
        return None
    d = min((na - nb) % 12, (nb - na) % 12)
    return d + (1 if ma != mb and d > 0 else 0)


def features(e):
    a, b, t = e["a"], e["b"], e["transition"]
    f = {}
    if not a.get("bpm") or not b.get("bpm"):
        return None
    r = math.log(b["bpm"] / a["bpm"])
    f["tempo_gap"] = min(abs(r), abs(r - math.log(2)), abs(r + math.log(2)))
    k = camelot_gap(a.get("key"), b.get("key"))
    f["key_gap"] = k if k is not None else 1
    f["energy_up"] = (b.get("energy") or 0) - (a.get("energy") or 0)
    f["energy_jump"] = abs(f["energy_up"])
    for i, name in enumerate(["loud", "punch", "hats", "harsh", "busy"]):
        va, vb = a.get("vibe") or [], b.get("vibe") or []
        if len(va) > i and len(vb) > i:
            f[f"vibe_{name}_gap"] = abs(va[i] - vb[i])
        ha, hb = a.get("vibeHere") or [], b.get("vibeHere") or []
        if len(ha) > i and len(hb) > i:
            f[f"here_{name}_gap"] = abs(ha[i] - hb[i])
    la, lb = log_bands(a), log_bands(b)
    if la and lb:
        f["timbre_dist"] = math.sqrt(sum((x - y) ** 2 for x, y in zip(la, lb)) / len(la))
        f["centroid_gap"] = abs((a["timbre"][8] if len(a["timbre"]) > 8 else 0) - (b["timbre"][8] if len(b["timbre"]) > 8 else 0))
    ta, tb = a.get("texture") or [], b.get("texture") or []
    if ta and tb:
        f["texture_dist"] = math.sqrt(sum((x - y) ** 2 for x, y in zip(ta, tb)) / len(ta))
    if e.get("soundSim") is not None:
        f["sound_sim"] = e["soundSim"]
    pa, pb = a.get("pulse"), b.get("pulse")
    if pa and pb:
        f["hats_gap"], f["kick_gap"] = abs(pa[0] - pb[0]), abs(pa[1] - pb[1])
    lead = lambda s, i: (s.get("lead") or [0] * 8)[min(i, len(s.get("lead") or [0]) - 1)]
    f["a_sings_at_mix"] = lead(a, 4)
    f["b_sings_at_entry"] = lead(b, 4)
    f["is_cut"] = 1.0 if t["style"] == "cut" else 0.0
    f["blend_bars"] = t["beats"] / 4 if t["style"] != "cut" else 0
    f["has_fx"] = 0.0 if t.get("fx", "none") == "none" else 1.0
    f["tempo_bend"] = abs(math.log(t.get("aSpeed", 1.0))) + abs(math.log(t.get("speed", 1.0)))
    f["gain_db"] = abs(t.get("gainDb", 0))
    f["score"] = e.get("score", 0)
    reasons = " ".join(e.get("reasons") or [])
    f["rough_mix"] = 1.0 if "rough mix" in reasons else 0.0
    return f


def corr(xs, ys):
    n = len(xs)
    if n < 4:
        return 0.0
    mx, my = sum(xs) / n, sum(ys) / n
    sx = math.sqrt(sum((x - mx) ** 2 for x in xs))
    sy = math.sqrt(sum((y - my) ** 2 for y in ys))
    return 0.0 if sx < 1e-12 or sy < 1e-12 else sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / (sx * sy)


def ridge(rows, ys, lam=2.0):
    """Weights for standardized features (solves (X'X + lam I) w = X'y)."""
    names = sorted({k for r in rows for k in r})
    cols = {k: [r[k] for r in rows if k in r] for k in names}
    stats = {k: (sum(v) / len(v), math.sqrt(sum((x - sum(v) / len(v)) ** 2 for x in v) / len(v)) or 1.0) for k, v in cols.items()}
    # A missing measure counts as typical (0 once standardized).
    X = [[(r[k] - stats[k][0]) / stats[k][1] if k in r else 0.0 for k in names] for r in rows]
    my = sum(ys) / len(ys)
    y = [v - my for v in ys]
    p = len(names)
    A = [[sum(X[i][a] * X[i][b] for i in range(len(X))) + (lam if a == b else 0) for b in range(p)] + [sum(X[i][a] * y[i] for i in range(len(X)))] for a in range(p)]
    for c in range(p):  # Gauss-Jordan
        piv = max(range(c, p), key=lambda r: abs(A[r][c]))
        A[c], A[piv] = A[piv], A[c]
        for r in range(p):
            if r != c and A[c][c]:
                m = A[r][c] / A[c][c]
                A[r] = [x - m * z for x, z in zip(A[r], A[c])]
    return sorted(((names[i], A[i][p] / A[i][i]) for i in range(p)), key=lambda x: -abs(x[1]))


def kind(e):
    t = e["transition"]
    k = t["style"] if t["style"] == "cut" else f'{t["style"]} {t["beats"] // 4} bars'
    fx = t.get("fx", "none")
    return k + ("" if fx == "none" else f" + {fx}")


def table(title, groups):
    print(f"\n== {title}")
    for name, es in groups.items():
        n = len(es)
        tags = Counter(t for e in es for t in e.get("tags", []))
        good = sum(e["rating"] in ("good", "amazing") for e in es) / n * 100
        bad = sum(e["rating"] == "bad" for e in es) / n * 100
        mean = sum(SCORE[e["rating"]] for e in es) / n
        issues = ", ".join(f"{t.replace('_', ' ')} {c / n * 100:.0f}%" for t, c in tags.most_common(5))
        print(f"  {name:<34} n={n:<3} mean {mean:.2f}  good+ {good:3.0f}%  bad {bad:3.0f}%  {issues}")


def main(argv):
    files = [a for a in argv if not a.startswith("--")]
    replay = argv[argv.index("--replay") + 1] if "--replay" in argv else None
    files = [f for f in files if f != replay]
    seen, rated = set(), []
    for path in files:
        doc = json.load(open(path))
        for e in doc["entries"]:
            if e["id"] in seen or e.get("rating") not in SCORE:
                continue
            seen.add(e["id"])
            e["_round"] = e.get("planner") or path.rsplit("/", 1)[-1]
            rated.append(e)
    if not rated:
        sys.exit("no rated mixes")
    by_round = defaultdict(list)
    for e in rated:
        by_round[e["_round"]].append(e)
    table("Rounds (the numbers to beat)", by_round)
    by_kind = defaultdict(list)
    for e in rated:
        by_kind[kind(e)].append(e)
    table("By transition", dict(sorted(by_kind.items(), key=lambda x: -len(x[1]))))
    branch = defaultdict(list)
    for e in rated:
        why = next((r for r in e.get("reasons", []) if r.startswith("decision:")), None)
        if why:
            branch[why.split(" — ")[0][10:]].append(e)
    if branch:
        table("By decision branch", branch)

    rows, ys = [], []
    for e in rated:
        f = features(e)
        if f:
            rows.append(f)
            ys.append(SCORE[e["rating"]])
    names = sorted({k for r in rows for k in r}) if len(rows) >= 5 else []
    if names:
        print(f"\n== What goes with the rating ({len(rows)} mixes; + is better). Issues: + is more of it.")
        tag_y = {t: [1.0 if t in e.get("tags", []) else 0.0 for e in rated if features(e)] for t in ISSUES}
        tag_y = {t: v for t, v in tag_y.items() if sum(v) >= 3}
        print(f"  {'feature':<20} {'rating':>7} " + " ".join(f"{t[:11]:>11}" for t in tag_y))
        lines = []
        for k in names:
            # Only the mixes that have the measure (older logs lack some: filling them in would
            # compare rounds, not mixes).
            idx = [i for i, r in enumerate(rows) if k in r]
            xs = [rows[i][k] for i in idx]
            pick = lambda v: [v[i] for i in idx]
            c = corr(xs, pick(ys))
            lines.append((abs(c), k, len(idx), c, [corr(xs, pick(v)) for v in tag_y.values()]))
        for _, k, n, c, cs in sorted(lines, reverse=True):
            print(f"  {k:<20} {c:+7.2f} " + " ".join(f"{x:+11.2f}" for x in cs) + ("" if n == len(rows) else f"   (n={n})"))
        print("\n== Ridge weights for the rating (standardized features)")
        for k, w in ridge(rows, ys)[:15]:
            print(f"  {k:<20} {w:+.3f}")

    if replay:
        now = {}
        for line in open(replay):
            r = json.loads(line)
            now[r["id"]] = r
        changed = Counter()
        print("\n== Bad mixes, then and now")
        for e in rated:
            r = now.get(e["id"])
            if not r or e["rating"] != "bad":
                continue
            was, is_ = kind(e), kind(r)
            changed[was != is_] += 1
            print(f"  {e['a']['name'][:22]:<22} -> {e['b']['name'][:22]:<22} {was:<26} => {is_:<26} {r.get('why', '')}")
        print(f"  {changed[True]} of {sum(changed.values())} bad mixes would now go differently")


if __name__ == "__main__":
    main(sys.argv[1:])
