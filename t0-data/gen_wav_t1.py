#!/usr/bin/env python3
"""T1 装机自动化测试音源生成（Pixel 自放自收用）。

T0 教训 (README §7.1): 合成测试信号必须带颤音/谐波——纯音的 NSDF 次谐波
病态会让 MPM 选错。故所有音都带 5 次谐波 + 30 cents 颤音。

Usage:
  python3 -I gen_wav_t1.py glide  out.wav   # 20s 循环: 220 ->110 保持 -> 220 -> 440 保持
  python3 -I gen_wav_t1.py steady out.wav FREQ [SECS]  # 稳定音（默认 60s）
"""
import sys
import math
import wave
import struct

SR = 44100
HARMONICS = 5
VIB_CENTS = 30.0
VIB_HZ = 5.0
AMP = 0.8


def render(segments):
    """segments: [(f0_start, f0_end, secs, hold)] 对数扫频或保持。"""
    frames = bytearray()
    phase = 0.0
    for f0, f1, secs in segments:
        n = int(secs * SR)
        ratio = (f1 / f0) if f0 != f1 else 1.0
        for i in range(n):
            t = i / SR
            base = f0 * ratio ** (t / secs) if ratio != 1.0 else f0
            vib = base * 2 ** (math.sin(2 * math.pi * VIB_HZ * t) * VIB_CENTS / 1200.0)
            phase += 2 * math.pi * vib / SR
            s = math.sin(phase)
            for h in range(2, HARMONICS + 1):
                s += math.sin(phase * h) / (h * h)
            s /= (1 + 0.35 * HARMONICS)
            frames += struct.pack("<h", int(max(-1.0, min(1.0, AMP * s)) * 32767))
    return bytes(frames)


def write(path, data):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(data)
    print("wrote %s: %d frames (%.1fs)" % (path, len(data) // 2, len(data) / 2 / SR))


def main(argv):
    mode = argv[1]
    out = argv[2]
    if mode == "glide":
        # 一个 20.0s 完整循环, 任意 20s 采集窗都覆盖全循环（相位对齐免疫）:
        # 220 稳 0.5 | 下滑 7s | 110 保持 2.5 | 220 稳 0.5 | 上滑 7s | 440 保持 2.5
        segs = [
            (220.0, 220.0, 0.5),
            (220.0, 110.0, 7.0),
            (110.0, 110.0, 2.5),
            (220.0, 220.0, 0.5),
            (220.0, 440.0, 7.0),
            (440.0, 440.0, 2.5),
        ]
        write(out, render(segs))
    elif mode == "steady":
        freq = float(argv[3]) if len(argv) > 3 else 220.0
        secs = float(argv[4]) if len(argv) > 4 else 60.0
        write(out, render([(freq, freq, secs)]))
    else:
        raise SystemExit("unknown mode: " + mode)


if __name__ == "__main__":
    main(sys.argv)
