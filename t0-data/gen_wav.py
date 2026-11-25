#!/usr/bin/env python3
"""Generate test wav tones for Mac-side playback (external acoustic source test).
Usage: python3 -I gen_wav.py <freq> <seconds> <out.wav> [harmonics]
"""
import sys
import math
import wave
import struct

def main():
    freq = float(sys.argv[1])
    secs = float(sys.argv[2])
    out = sys.argv[3]
    harmonics = int(sys.argv[4]) if len(sys.argv) > 4 else 0
    sr = 44100
    n = int(sr * secs)
    frames = bytearray()
    for i in range(n):
        t = i / sr
        s = math.sin(2 * math.pi * freq * t)
        if harmonics > 0:
            for h in range(2, harmonics + 1):
                s += math.sin(2 * math.pi * freq * h * t) / (h * h)
            s /= (1 + 0.35 * harmonics)
        v = int(max(-1.0, min(1.0, 0.8 * s)) * 32767)
        frames += struct.pack("<h", v)
    with wave.open(out, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(sr)
        w.writeframes(bytes(frames))
    print(f"wrote {out}: {freq}Hz {secs}s harmonics={harmonics}")

if __name__ == "__main__":
    main()
