#!/usr/bin/env python3
"""
Record 2-second 16 kHz mono 16-bit PCM WAV clips for wake-word calibration.

Usage:
  python tools/record_wake.py --label positive --count 10
  python tools/record_wake.py --label negative --count 20

Requires: pip install sounddevice numpy
Never record sensitive conversations, OTPs, passwords, or private phone numbers.
"""

import argparse
import pathlib
import sys
import time
import wave

SAMPLE_RATE = 16_000
CHANNELS = 1
DURATION_SECONDS = 2.0


def record_clip(output_path: pathlib.Path, duration: float) -> None:
    try:
        import sounddevice as sd
        import numpy as np
    except ImportError:
        print("Missing dependencies. Run: pip install sounddevice numpy", file=sys.stderr)
        sys.exit(1)

    num_samples = int(SAMPLE_RATE * duration)
    audio = sd.rec(num_samples, samplerate=SAMPLE_RATE, channels=CHANNELS, dtype="int16")
    sd.wait()
    pcm = np.asarray(audio, dtype="<i2")

    output_path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(output_path), "wb") as wf:
        wf.setnchannels(CHANNELS)
        wf.setsampwidth(2)  # 16-bit
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(pcm.tobytes())


def main() -> None:
    parser = argparse.ArgumentParser(description="Record 16 kHz mono 16-bit WAV clips for wake calibration.")
    parser.add_argument("--label", choices=["positive", "negative"], required=True)
    parser.add_argument("--count", type=int, default=5)
    parser.add_argument("--duration", type=float, default=DURATION_SECONDS)
    parser.add_argument("--out-dir", type=pathlib.Path, default=pathlib.Path("wake_data"))
    args = parser.parse_args()

    target_dir = args.out_dir / args.label
    print(f"Recording {args.count} x {args.duration:.1f}s clip(s) into {target_dir} ...")
    for i in range(1, args.count + 1):
        prompt = (
            "Say your wake phrase ('Atomic' / 'Hey Friday')"
            if args.label == "positive"
            else "Speak background/negative phrase or room noise"
        )
        input(f"[{i}/{args.count}] Press Enter, then {prompt} ...")
        ts = int(time.time() * 1000)
        out_file = target_dir / f"{args.label}_{ts}_{i:03d}.wav"
        record_clip(out_file, args.duration)
        print(f"  Saved {out_file}")


if __name__ == "__main__":
    main()
