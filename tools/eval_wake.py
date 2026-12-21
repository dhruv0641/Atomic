#!/usr/bin/env python3
"""
Offline wake-word threshold sweep evaluator.
Replays 16 kHz mono 16-bit WAV clips from wake_data/positive and wake_data/negative
through Sherpa-ONNX KeywordSpotter and reports detection rate and false triggers/hour.

Usage:
  python tools/eval_wake.py --phrase "Hey Friday" --threshold 0.25
  python tools/eval_wake.py --phrase "Atomic" --sweep

Requires: pip install sherpa-onnx numpy
"""

import argparse
import pathlib
import sys
import wave

SAMPLE_RATE = 16_000
DEFAULT_MODEL_DIR = pathlib.Path("wake/src/main/assets/sherpa/kws-zh-en")


def read_wav_float32(path: pathlib.Path):
    import numpy as np
    with wave.open(str(path), "rb") as wf:
        if wf.getframerate() != SAMPLE_RATE or wf.getnchannels() != 1 or wf.getsampwidth() != 2:
            raise ValueError(f"{path}: expected 16 kHz mono 16-bit WAV")
        raw = wf.readframes(wf.getnframes())
    samples = np.frombuffer(raw, dtype="<i2").astype(np.float32) / 32768.0
    return samples


def build_keywords_file(phrase: str, out_path: pathlib.Path) -> None:
    norm = phrase.strip().lower()
    if norm in ("atomic", "hey atomic"):
        lines = [
            "AH0 T AA1 M IH0 K @Atomic",
            "AH1 T AA1 M IH0 K @Atomic",
            "AE0 T AA1 M IH0 K @Atomic",
            "AH0 D AA1 M AH0 K @Atomic",
            "HH EY1 AH0 T AA1 M IH0 K @Atomic",
            "HH EY1 AH1 T AA1 M IH0 K @Atomic",
        ]
    else:
        lines = [
            "HH EY1 F R AY1 D IY0 @Hey_Friday",
            "HH EY1 F R AY1 D EY2 @Hey_Friday",
            "HH EY1 F R AY1 D EY0 @Hey_Friday",
            "HH EY1 F R AY1 D EY1 @Hey_Friday",
        ]
    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def eval_threshold(model_dir: pathlib.Path, kw_file: pathlib.Path, pos_files, neg_files, threshold: float):
    import numpy as np
    import sherpa_onnx

    spotter = sherpa_onnx.KeywordSpotter(
        tokens=str(model_dir / "tokens.txt"),
        encoder=str(model_dir / "encoder-epoch-13-avg-2-chunk-16-left-64.int8.onnx"),
        decoder=str(model_dir / "decoder-epoch-13-avg-2-chunk-16-left-64.onnx"),
        joiner=str(model_dir / "joiner-epoch-13-avg-2-chunk-16-left-64.int8.onnx"),
        num_threads=1,
        keywords_file=str(kw_file),
        keywords_score=1.5,
        keywords_threshold=threshold,
    )

    def detect_clip(samples) -> bool:
        stream = spotter.create_stream()
        # 0.25s silence priming + audio + 0.5s trailing flush (matches SherpaWakeWordEngine)
        stream.accept_waveform(SAMPLE_RATE, np.zeros(SAMPLE_RATE // 4, dtype=np.float32))
        stream.accept_waveform(SAMPLE_RATE, samples)
        stream.accept_waveform(SAMPLE_RATE, np.zeros(SAMPLE_RATE // 2, dtype=np.float32))
        stream.input_finished()
        hit = False
        while spotter.is_ready(stream):
            spotter.decode_stream(stream)
            if spotter.get_result(stream):
                hit = True
                break
        return hit

    tp = 0
    for f in pos_files:
        if detect_clip(read_wav_float32(f)):
            tp += 1

    fp = 0
    neg_sec = 0.0
    for f in neg_files:
        s = read_wav_float32(f)
        neg_sec += len(s) / SAMPLE_RATE
        if detect_clip(s):
            fp += 1

    det_rate = (tp / len(pos_files) * 100.0) if pos_files else 0.0
    fp_per_hr = (fp / (neg_sec / 3600.0)) if neg_sec > 0 else 0.0
    print(f"thr={threshold:.3f}  TP={tp}/{len(pos_files)} ({det_rate:.1f}%)  FP={fp}/{len(neg_files)} ({fp_per_hr:.2f}/hr, neg={neg_sec:.1f}s)")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--data-dir", type=pathlib.Path, default=pathlib.Path("wake_data"))
    parser.add_argument("--model-dir", type=pathlib.Path, default=DEFAULT_MODEL_DIR)
    parser.add_argument("--phrase", default="Hey Friday")
    parser.add_argument("--threshold", type=float, default=0.25)
    parser.add_argument("--sweep", action="store_true")
    args = parser.parse_args()

    pos_files = sorted((args.data_dir / "positive").glob("*.wav"))
    neg_files = sorted((args.data_dir / "negative").glob("*.wav"))
    if not pos_files and not neg_files:
        print(f"No WAV files found in {args.data_dir}/positive or /negative. Record clips with tools/record_wake.py first.")
        sys.exit(0)

    try:
        import sherpa_onnx  # noqa: F401
        import numpy  # noqa: F401
    except ImportError:
        print("Missing dependencies. Run: pip install sherpa-onnx numpy", file=sys.stderr)
        sys.exit(1)

    tmp_kw = args.data_dir / ".eval_keywords.txt"
    tmp_kw.parent.mkdir(parents=True, exist_ok=True)
    build_keywords_file(args.phrase, tmp_kw)

    thresholds = [0.10, 0.15, 0.20, 0.25, 0.30, 0.35, 0.40, 0.45] if args.sweep else [args.threshold]
    print(f"Evaluating phrase='{args.phrase}' pos={len(pos_files)} neg={len(neg_files)}")
    for thr in thresholds:
        eval_threshold(args.model_dir, tmp_kw, pos_files, neg_files, thr)


if __name__ == "__main__":
    main()
