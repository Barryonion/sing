#!/usr/bin/env python3
"""Parse SingT0 logcat capture (F/EV/AUDIOINFO CSV lines) -> T0 metrics.

Usage: python3 -I analyze.py device-session.log [--all-pids]

T1 卫生修说明（单 2026-11-27-01）:
  1. F 行两种历史格式均兼容:
       9 列 (session-1, 首版 build): F,wall,idx,cap,f0Raw,f0Med,clarity,rms,detected
       10 列 (session-2/3, 加 f0Mpm 列后): F,wall,idx,cap,f0Mpm,f0Raw,f0Med,clarity,rms,detected
  2. EV 行第 4 字段宽容解析: tone_change/target_mode 是 float,
     wav_on 是文件名 (旧版 float() 直接崩溃, 已修).
  3. pid 过滤: logcat 行含 pid. 默认取「最后一次 engine_on 的 pid」为当前
     进程, 其余 pid 的帧丢弃并打印计数 (session-3 里有 25 日暂停会话残留的
     旧进程 31183: 引擎无头跑了 11.7h, 锁屏给零数据且采集时钟漂移, 会污染
     延迟统计). --all-pids 关闭过滤 (纯 CSV 输入无 pid 时自动关闭).
  4. 分段标记扩到 wav_on/wav_off/target_mode, 使 session-3 干扰三相的
     帧数可由本脚本复现 (口径: 相邻两 EV 事件的 wall 纳秒之间的全部分析帧,
     每帧 = hop 1024 样本 = 21.3ms).

Lines (app side, all System.nanoTime() on device clock):
  F,wallNanos,sampleIndex,captureNanos,f0Mpm,f0Raw,f0Med,clarity,rms,detected
  EV,tone_change,<nanos>,<freq>   EV,tone_off,<nanos>
  EV,engine_on,<nanos>  EV,engine_off,<nanos>
  EV,target_mode,<nanos>,<f0>  EV,wav_on,<nanos>,<filename>  EV,wav_off,<nanos>
  AUDIOINFO,<src>,<reqRate>,<actualRate>,<channels>,<bufferFrames>,<minBufferBytes>
"""
import sys
import math
import statistics as st


def parse_payload(line):
    """Return (pid_or_None, csv_fields). pid 取 logcat 第 3 列 (无则 None)."""
    p = line.strip().split()
    if not p:
        return None, None
    # logcat 格式: MM-DD HH:MM:SS.mmm PID TID L TAG : payload
    pid = None
    if len(p) >= 7 and p[6] == ":" and p[2].isdigit():
        pid = int(p[2])
    return pid, p[-1].split(",")


def try_float(s):
    if s is None:
        return None
    try:
        return float(s)
    except ValueError:
        return None


def main(argv):
    path = argv[1]
    all_pids = "--all-pids" in argv
    raw_frames = []   # (pid, dict)
    raw_events = []   # (pid, nanos, kind, value)
    # (pid filter state)
    audioinfos = []
    with open(path) as fh:
        for line in fh:
            pid, f = parse_payload(line)
            if not f:
                continue
            if f[0] == "F" and len(f) in (9, 10):
                if len(f) == 10:
                    f0mpm, i0 = try_float(f[4]), 5
                else:
                    f0mpm, i0 = None, 4  # 旧九列: 无 f0Mpm 列
                raw_frames.append((pid, dict(
                    wall=int(f[1]), idx=int(f[2]), cap=int(f[3]),
                    f0mpm=f0mpm, f0raw=try_float(f[i0]),
                    f0med=try_float(f[i0 + 1]), cl=float(f[i0 + 2]),
                    rms=float(f[i0 + 3]), det=(f[i0 + 4] == "true"))))
            elif f[0] == "EV" and len(f) >= 3:
                # 值宽容: float 或字符串(文件名)或缺失
                val = f[3] if len(f) > 3 else None
                fv = try_float(val)
                raw_events.append((pid, int(f[2]), f[1], fv if fv is not None else val))
            elif f[0] == "AUDIOINFO":
                audioinfos.append((pid, line.strip().split()[-1]))

    # ---- pid 过滤: 丢弃「无头残留进程」—— 未发出任何 EV 事件的 pid.
    # 依据: 真实会话进程必有 UI 交互事件(engine_on/tone/wav/target);
    # 暂停会话残留的旧引擎只产 F 帧(锁屏零数据+时钟漂移, 污染延迟统计).
    # session-2 里的多次 engine 重启各 pid 均有 engine_on, 不受影响.
    ev_pids = {pid for pid, _, _, _ in raw_events if pid is not None}
    frames, events = [], []
    dropped = {}
    for pid, fr in raw_frames:
        if pid is None or not ev_pids or pid in ev_pids or all_pids:
            frames.append(fr)
        else:
            dropped[pid] = dropped.get(pid, 0) + 1
    events = raw_events
    if dropped:
        print("pid filter: dropped headless old-process frames (no EV events): %s" % dropped)
    elif all_pids:
        print("pid filter: disabled (--all-pids)")

    print("frames=%d events=%d" % (len(frames), len(events)))
    for _, ai in audioinfos:
        print("AUDIOINFO: " + ai)

    # ---- global latency (capture -> analysis complete), ms
    # 两行口径: 全帧(含锁屏静默段——采集时钟漂移会推高 max) 与 检出帧
    # (活跃测量段, README §5.2 的 27ms 数字对应此行).
    for tag, pool in (("all frames", frames), ("detected frames", [f for f in frames if f["det"]])):
        lats = [(fr["wall"] - fr["cap"]) / 1e6 for fr in pool if fr["cap"] > 0]
        if lats:
            lats.sort()
            def pct(q):
                return lats[min(len(lats) - 1, int(q * len(lats)))]
            print("pipeline latency ms (%s): mean=%.1f p50=%.1f p95=%.1f max=%.1f" %
                  (tag, st.mean(lats), pct(0.5), pct(0.95), lats[-1]))

    # ---- segments by events (tone/wav/engine/target)
    kinds = ("tone_change", "tone_off", "engine_on", "engine_off",
             "wav_on", "wav_off", "target_mode")
    marks = [(e[1], e[2], e[3]) for e in events if e[2] in kinds]
    marks.sort(key=lambda x: x[0])

    print("\n%-12s %-9s %-6s %-9s %-9s %-7s %-7s %-7s" %
          ("segment", "nFrames", "det%", "f0med", "medErr%", "clarity", "rms", "latMs"))
    windows = []
    for i, m in enumerate(marks):
        t_start = marks[i - 1][0] if i > 0 else 0
        label = marks[i - 1][1] if i > 0 else "pre"
        freq = marks[i - 1][2] if i > 0 else None
        windows.append((label, freq, t_start, m[0]))
    if marks:
        windows.append((marks[-1][1], marks[-1][2], marks[-1][0], None))

    for label, freq, t_start, t_end in windows:
        sel = [fr for fr in frames if fr["wall"] >= t_start and (t_end is None or fr["wall"] < t_end)]
        if not sel:
            continue
        dets = [fr for fr in sel if fr["det"] and fr["f0med"] is not None and fr["f0med"] > 0]
        detpct = 100.0 * len(dets) / len(sel)
        if dets:
            meds = [fr["f0med"] for fr in dets]
            f0m = st.median(meds)
            err = 100.0 * (f0m - freq) / freq if isinstance(freq, float) and freq else float("nan")
            cl = st.mean(fr["cl"] for fr in dets)
            rmsm = st.mean(fr["rms"] for fr in dets)
            lat = st.mean((fr["wall"] - fr["cap"]) / 1e6 for fr in dets if fr["cap"] > 0)
            print("%-12s %-9d %-6.0f %-9.1f %-9.3f %-7.3f %-7.4f %-7.1f" %
                  (label, len(sel), detpct, f0m, err, cl, rmsm, lat))
        else:
            print("%-12s %-9d %-6.0f %-9s %-9s %-7s %-7s %-7.4f" %
                  (label, len(sel), detpct, "-", "-", "-", "-", st.mean(fr["rms"] for fr in sel)))

    # ---- transition onset delay: tone_change -> first frame detecting new freq
    print("\ntransition-to-detection (acoustic loop incl. window effect):")
    for nanos, kind, freq in marks:
        if kind != "tone_change" or not isinstance(freq, float):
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
        if fr["det"] and fr["f0raw"] is not None and fr["f0raw"] > 0:
            if last and abs(math.log2(fr["f0raw"] / last)) > 0.75:
                oct_jumps += 1
            last = fr["f0raw"]
        else:
            last = None
    print("\noctave jumps in raw detected stream: %d" % oct_jumps)


if __name__ == "__main__":
    main(sys.argv)
