#!/usr/bin/env bash
# Downloads the MindType grammar tagger (Apache-2.0, https://huggingface.co/Mindscend/mindtype-tagger-v1.5)
# into java/assets/mindtype/, checks each file against a pinned SHA-256, and converts the
# tokenizer and label files to plain text so the keyboard can read them without a JSON parser.
# Without these files the keyboard builds and runs as usual, just without this check.
set -euo pipefail
cd "$(dirname "$0")/../.."
REV=main
BASE="https://huggingface.co/Mindscend/mindtype-tagger-v1.5/resolve/$REV/onnx"
OUT=java/assets/mindtype
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

fetch() {
    curl -fsSL -o "$TMP/$1" "$BASE/$1"
    echo "$2  $TMP/$1" | sha256sum -c --quiet -
}
fetch mindtype_tagger.onnx f082574ef27d3d0e2929ef321ab7490c08002fc6475ea7d9edbe7e534777319b
fetch tokenizer.json       7430be0917758ae85b0322ed2686b9e14e7cb322e2cafa5f87f526544ccd829b
fetch labels.json          62df98ed27d01c107c77690c73ec346c2a4a4e37cc850de5381a833589760891
fetch plausible_pairs.json 201a30cd6fcc129070c0637b4566820c7cb4d77ef3969a7575af591a17e281f4

mkdir -p "$OUT"
cp "$TMP/mindtype_tagger.onnx" "$OUT/tagger.onnx"
python3 -I - "$TMP" "$OUT" <<'PY'
import json, sys
src, out = sys.argv[1], sys.argv[2]
tok = json.load(open(f"{src}/tokenizer.json", encoding="utf-8"))
vocab = tok["model"]["vocab"]
by_id = [None] * len(vocab)
for t, i in vocab.items():
    by_id[i] = t
assert None not in by_id
for t in by_id:
    assert "\n" not in t and " " not in t
open(f"{out}/vocab.txt", "w", encoding="utf-8").write("\n".join(by_id) + "\n")
merges = [m if isinstance(m, str) else " ".join(m) for m in tok["model"]["merges"]]
open(f"{out}/merges.txt", "w", encoding="utf-8").write("\n".join(merges) + "\n")
labels = json.load(open(f"{src}/labels.json", encoding="utf-8"))
open(f"{out}/labels.txt", "w", encoding="utf-8").write("\n".join(labels) + "\n")
pairs = json.load(open(f"{src}/plausible_pairs.json", encoding="utf-8"))
open(f"{out}/pairs.txt", "w", encoding="utf-8").write("\n".join(pairs) + "\n")
special = {a["content"]: a["id"] for a in tok.get("added_tokens", [])}
assert special.get("[BOS]") is not None and special.get("[UNK]") is not None
print(f"vocab {len(by_id)}, merges {len(merges)}, labels {len(labels)}, pairs {len(pairs)}")
PY
echo "MindType tagger saved in $OUT"
