#!/usr/bin/env python3
"""Parse SingT0 logcat capture (F/EV/AUDIOINFO CSV lines) -> T0 metrics.

Usage: python3 -I analyze.py device-session.log
Lines (app side, all System.nanoTime() on device clock):
  F,wallNanos,sampleIndex,captureNanos,f0Raw,f0Med,clarity,rms,detected
  EV,tone_change,<nanos>,<freq>   EV,tone_off,<nanos>   EV,tone_change...
  EV,engine_on,<nanos>  EV,engine_off,<nanos>
  EV,target_mode,<nanos>,<f0>
  AUDIOINFO,<src>,<reqRate>,<actualRate>,<channels>,<bufferFrames>,<minBufferBytes>
"""
import sys
import statistics as st

def main(path):
    frames = []
    events = []      # (nanos, type, value)
    audioinfo = None
    with open(path) as fh:
        for line in fh:
            p = line.strip().split()
            # actual CSV payload is the last whitespace-separated token after the tag
            if not p:
                continue
            payload = p[-1]
            f = payload.split(",")
            if f[0] == "F" and len(f) == 9:
                frames.append(dict(
                    wall=int(f[1]), idx=int(f[2]), cap=int(f[3]),
                    f0raw=float(f[4]), f0med=float(f[5]),
                    cl=float(f[6]), rms=float(f[7]),
                    det=(f[8] == "true")))
            elif f[0] == "EV" and len(f) >= 3:
                events.append((int(f[2]), f[1], float(f[3]) if len(f) > 3 else None))
            elif f[0] == "AUDIOINFO":
                audioinfo = payload
    print(f"frames={len(frames)} events={len(events)}")
    if audioinfo:
        print("AUDIOINFO: " + audioinfo)

    # ---- global latency (capture -> analysis complete), ms
    lats = [(fr["wall"] - fr["cap"]) / 1e6 for fr in frames if fr["cap"] > 0]
    if lats:
        lats.sort()
        def pct(q):
            return lats[min(len(lats) - 1, int(q * len(lats)))]
        print("pipeline latency ms: mean=%.1f p50=%.1f p95=%.1f max=%.1f" %
              (st.mean(lats), pct(0.5), pct(0.95), lats[-1]))

    # ---- segments by tone events
    marks = [(e[0], e[1], e[2]) for e in events if e[1] in ("tone_change", "tone_off", "engine_on", "engine_off")]
    marks.sort(key=lambda x: x[0])
    segs = []
    cur = ("start", None)
    for m in marks:
        if cur[0] != "start" and frames and any(cur[2] is not None or True for _ in [0]):
            pass
        segs.append((cur[0], m[0], cur[1], cur[2]))
        cur = (m[1], m[2])
    segs.append((cur[0], None, None, cur[1] if False else None))

    # simpler: walk frames between consecutive marks
    print("\n%-10s %-9s %-6s %-9s %-9s %-7s %-7s %-7s" %
          ("segment", "nFrames", "det%", "f0med", "medErr%", "clarity", "rms", "latMs"))
    bounds = [(m[0], m[1], m[2]) for m in marks]
    start = 0
    prev_kind, prev_freq = "engine_on" if any(m[1] == "engine_on" for m in marks) else "start", None
    # Build explicit windows: engine_on -> first tone event etc. Keep it simple:
    windows = []
    t0 = bounds[0][0] if bounds else 0
    for i, m in enumerate(bounds):
        t_end = m[0]
        t_start = t0 if i == 0 else bounds[i - 1][0]
        label = bounds[i - 1][1] if i > 0 else "pre"
        freq = bounds[i - 1][2] if i > 0 else None
        windows.append((label, freq, t_start, t_end))
    if bounds:
        windows.append((bounds[-1][1], bounds[-1][2], bounds[-1][0], None))

    for label, freq, t_start, t_end in windows:
        sel = [fr for fr in frames if fr["wall"] >= t_start and (t_end is None or fr["wall"] < t_end)]
        if not sel:
            continue
        dets = [fr for fr in sel if fr["det"] and fr["f0med"] > 0]
        detpct = 100.0 * len(dets) / len(sel)
        if dets:
            meds = [fr["f0med"] for fr in dets]
            f0m = st.median(meds)
            err = 100.0 * (f0m - freq) / freq if freq else float("nan")
            cl = st.mean(fr["cl"] for fr in dets)
            rmsm = st.mean(fr["rms"] for fr in dets)
            lat = st.mean((fr["wall"] - fr["cap"]) / 1e6 for fr in dets if fr["cap"] > 0)
            print("%-10s %-9d %-6.0f %-9.1f %-9.3f %-7.3f %-7.4f %-7.1f" %
                  (label, len(sel), detpct, f0m, err, cl, rmsm, lat))
        else:
            print("%-10s %-9d %-6.0f %-9s %-9s %-7s %-7.4f" %
                  (label, len(sel), detpct, "-", "-", "-", st.mean(fr["rms"] for fr in sel)))

    # ---- transition onset delay: tone_change -> first frame detecting new freq
    print("\ntransition-to-detection (acoustic loop incl. window effect):")
    for nanos, kind, freq in marks:
        if kind != "tone_change" or freq is None:
            continue
        cand = [fr for fr in frames
                if fr["wall"] >= nanos and fr["det"] and abs(fr["f0med"] / freq - 1.0) < 0.02]
        if cand:
            print("  %8.0f Hz -> first stable detect after %5.0f ms (%s frames later)" %
                  (freq, (cand[0]["wall"] - nanos) / 1e6,
                   len([fr for fr in frames if nanos <= fr["wall"] < cand[0]["wall"]])))
        else:
            print("  %8.0f Hz -> NOT detected" % freq)

    # ---- octave jumps in detected stream (raw picks)
    oct_jumps = 0
    last = None
    for fr in frames:
        if fr["det"] and fr["f0raw"] > 0:
            if last and abs(__import__("math").log2(fr["f0raw"] / last)) > 0.75:
                oct_jumps += 1
            last = fr["f0raw"]
        else:
            last = None
    print("\noctave jumps in raw detected stream: %d" % oct_jumps)

if __name__ == "__main__":
    main(sys.argv[1])
