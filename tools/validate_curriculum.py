"""Validate all shipped course records, source mappings, and offline audio.

The optional --decode-audio also decodes every MP3 with ffmpeg; this catches
truncation and format errors but does not claim a human pronunciation review.
"""
import argparse
import concurrent.futures
import csv
import hashlib
import json
from pathlib import Path
import re
import subprocess

from course_illustrations import GENERATED, WORD_ATLAS_DIRECTORY, course_illustrations

APP = Path(__file__).resolve().parents[1]
ASSETS = APP / "app/src/main/assets"


def table(path):
    with path.open(encoding="utf8", newline="") as f:
        return list(csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--decode-audio", action="store_true")
    args = parser.parse_args()
    rows = table(ASSETS / "curriculum.tsv")
    assert rows and {r["stage"] for r in rows} == {"KET", "PET"}
    index = json.loads((ASSETS / "audio/pronunciations.json").read_text(encoding="utf8"))
    voices = index["voices"]
    assert set(voices) == {"en-gb", "en-us"}
    assert all(isinstance(voice, str) and voice.strip() for voice in voices.values())
    pronunciation_items = index["items"]
    ids, natural, illustrated = set(), set(), {}
    audio = {accent: {"word": set(), "sentence": set()} for accent in voices}
    for row in rows:
        assert len(row) == 10 and None not in row, row
        assert all((value or field == "illustration") and "\n" not in value and "\t" not in value
                   for field, value in row.items()), row
        assert re.fullmatch(r"/[a-zɑæɒɔðəɜɡɪŋʃʊʌʒθˈˌː ]+/", row["ipa"]), row
        assert all(part.count("ˈ") <= 1 for part in row["ipa"].split()), row
        assert row["id"] not in ids and re.fullmatch("[a-z0-9_]+", row["id"]), row
        ids.add(row["id"])
        assert re.search(r"[\u4e00-\u9fff]", row["meaning"]), row
        assert re.fullmatch(r"audio/en-gb/words/[a-f0-9]{16}(?:-[a-z0-9_]+)?\.mp3", row["audio"]), row
        item_audio = pronunciation_items[row["id"]]
        assert set(item_audio) == set(voices), row["id"]
        assert item_audio["en-gb"]["word"] == row["audio"], row["id"]
        word_name = Path(row["audio"]).name
        sentence_hash = hashlib.sha256(row["example"].encode()).hexdigest()[:16]
        for accent, clips in item_audio.items():
            assert set(clips) == {"word", "sentence"}, row["id"]
            assert clips["word"] == f"audio/{accent}/words/{word_name}", row["id"]
            audio[accent]["word"].add(ASSETS / clips["word"])
            if row["example"].startswith("Meaning: "):
                assert clips["sentence"] is None, row["id"]
            else:
                assert clips["sentence"] == f"audio/{accent}/sentences/{sentence_hash}.mp3", row["id"]
                audio[accent]["sentence"].add(ASSETS / clips["sentence"])
        if row["illustration"]:
            assert (re.fullmatch(rf"{WORD_ATLAS_DIRECTORY}/[a-zA-Z0-9_-]+\.webp", row["illustration"])
                    or GENERATED.fullmatch(row["illustration"])), row
            image = ASSETS / row["illustration"]
            data = image.read_bytes()
            assert data[:4] == b"RIFF" and data[8:12] == b"WEBP", row
            illustrated[row["id"]] = (row["illustration"], hashlib.sha256(data).hexdigest())
        if row["example"].startswith("Meaning: "):
            assert row["example"] == "Meaning: " + row["word"], row
            assert row["translation"].startswith("词义提示："), row
        else:
            assert re.search(r"(?<![A-Za-z])" + re.escape(row["word"]) + r"(?![A-Za-z])", row["example"], re.I), row
            natural.add(row["id"])
    assert set(pronunciation_items) == ids, "Pronunciation mappings must match the course IDs"
    media = {path for groups in audio.values() for files in groups.values() for path in files}
    for path in media:
        assert path.is_file() and path.stat().st_size > 500, path
        with path.open("rb") as clip:
            header = clip.read(3)
        assert header == b"ID3" or header[:2] in (b"\xff\xf3", b"\xff\xfb", b"\xff\xf2", b"\xff\xfa"), path
    mapping = table(ASSETS / "licenses/reference-coverage.tsv")
    assert all(r["item_id"] in ids for r in mapping), "Source mapping has absent targets"
    missing = table(ASSETS / "licenses/uncovered.tsv")
    assert not missing, missing
    attribution = table(ASSETS / "licenses/sentence-attribution.tsv")
    assert all(r["item_id"] in natural and "CC-BY 2.0 (France) Attribution: tatoeba.org #" in r["attribution"] for r in attribution)
    illustration_sources = table(ASSETS / "licenses/illustration-attribution.tsv")
    assert len(illustration_sources) == len(illustrated), "Illustrations need per-item attribution"
    assert {r["item_id"]: (r["asset"], r["sha256"]) for r in illustration_sources} == illustrated
    _, generated = course_illustrations(APP, ASSETS, rows)
    assert {r["item_id"]: r for r in illustration_sources if GENERATED.fullmatch(r["asset"])} == generated, (
        "Generated illustration mappings must match course approvals"
    )
    report = json.loads((ASSETS / "licenses/coverage.json").read_text(encoding="utf8"))
    for stage in ("KET", "PET"):
        assert sum(r["stage"] == stage for r in rows) == report["course_items"][stage]
        assert sum(r["stage"] == stage for r in mapping) == report["reference_headwords"][stage]
        assert sum(r["stage"] == stage and r["id"] in natural for r in rows) == report["natural_examples"][stage]
    for groups in audio.values():
        assert len(groups["word"]) == report["audio_files_expected"]
        assert len(groups["sentence"]) == report["sentence_audio_files_expected"]
    pictures = {asset for asset, _ in illustrated.values()}
    bundled_pictures = {path.relative_to(ASSETS).as_posix() for path in (ASSETS / "illustrations").rglob("*.webp")}
    assert pictures == bundled_pictures, f"Unreferenced bundled illustrations: {sorted(bundled_pictures - pictures)}"
    pronunciation = report["pronunciation"]
    assert pronunciation["accent"] == "en-GB" and pronunciation["ipa_items"] == len(rows)
    assert pronunciation["voices"] == voices and pronunciation["model"] == "doubao-seed-tts-3-0"
    assert report["illustrations"]["items"] == len(illustrated) and report["illustrations"]["files"] == len(pictures)
    assert all(r["source"].startswith("https://github.com/designfuchen/word-atlas/blob/"
                                     + report["illustrations"]["source_revision"] + "/public/atlas/img/")
               and r["source"].endswith("/" + Path(r["asset"]).name)
               for r in illustration_sources if not GENERATED.fullmatch(r["asset"]))
    assert (ASSETS / "licenses/Word-Atlas-CC-BY-4.0.txt").is_file()
    if args.decode_audio:
        import imageio_ffmpeg
        executable = imageio_ffmpeg.get_ffmpeg_exe()
        def decode(path):
            subprocess.run([executable, "-v", "error", "-xerror", "-i", str(path), "-f", "null", "-"], check=True, capture_output=True)
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            for count, _ in enumerate(pool.map(decode, sorted(media)), 1):
                if count % 500 == 0:
                    print(f"Decoded {count} / {len(media)}", flush=True)
    print(f"PASS: {len(rows)} course items with IPA, {len(mapping)} source mappings, {len(natural)} natural examples, "
          f"{len(media)} British and American word/sentence MP3s, "
          f"{len(pictures)} illustrations for {len(illustrated)} entries", flush=True)


if __name__ == "__main__":
    main()
