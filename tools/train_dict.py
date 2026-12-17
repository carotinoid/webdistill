"""
Trains a shared 64-112 KB Zstd dictionary from distilled DocumentIR CBOR samples
(Korean + English web text + IR structural tokens).
Embed the resulting zstd_dict.bin in both the ARM64 server and Android app assets.
"""
import argparse
import glob
import os
import zstandard as zstd


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--samples-dir", required=True, help="Directory of sample .cbor IR files")
    parser.add_argument("--output", default="shared/zstd_dict.bin")
    parser.add_argument("--dict-size", type=int, default=65536, help="64KB - 112KB recommended")
    args = parser.parse_args()

    files = glob.glob(os.path.join(args.samples_dir, "*"))
    samples = []
    for fp in files:
        if os.path.isfile(fp):
            with open(fp, "rb") as f:
                data = f.read()
                if data:
                    samples.append(data)

    if len(samples) < 5:
        raise SystemExit("Need at least 5 sample IR files to train a Zstd dictionary.")

    dict_data = zstd.train_dictionary(args.dict_size, samples)
    os.makedirs(os.path.dirname(args.output) or ".", exist_ok=True)
    with open(args.output, "wb") as f:
        f.write(dict_data.as_bytes())
    print(f"Trained Zstd dictionary: {args.output} ({len(dict_data.as_bytes())} bytes)")


if __name__ == "__main__":
    main()
