"""Enrich the offline course with British IPA, paired MP3s and reviewed Word Atlas images."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import csv
import hashlib
from importlib.metadata import version
import io
import json
from pathlib import Path
import re
import shutil
import subprocess
import wave

from course_illustrations import GENERATED, WORD_ATLAS_DIRECTORY, course_illustrations
from encode_pronunciation import encode_wav

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
ATLAS_REVISION = "c7bc4eef9fd93a09e84be584044ec441bac0b47b"
VOICE = "en_GB-cori-medium"
PIPER_VERSION = "1.8.0"
VOICE_FILES = {
    VOICE + ".onnx": "1899f98e5fb8310154f3c2973f4b8a929ba7245e722b3d3a85680b833d95f10d",
    VOICE + ".onnx.json": "e262c16d7f192f69d4edd6b4ef8a5915379e67495fcc402f1ab15eeb33da3d36",
}
BASE_FIELDS = ("id", "stage", "topic", "word", "meaning", "example", "translation", "audio")
DISPLAY_PHONES = str.maketrans({"ɐ": "ə", "ɛ": "e", "ɹ": "r", "ʲ": None, "ᵻ": "ɪ"})
LEGACY_PHONES = str.maketrans({"'": "ˈ", ":": "ː", "ә": "ə", "ʧ": "tʃ", "ʤ": "dʒ", "g": "ɡ"})
VOWELS = re.compile(r"eɪ|aɪ|ɔɪ|əʊ|aʊ|ɪə|eə|ʊə|[ɑæɒɔəeɜɪiʊuʌa]ː?")
ONSETS = frozenset("pr br tr dr kr ɡr fr θr ʃr pl bl kl ɡl fl sl sp st sk sm sn sw tw dw kw "
                   "spl spr str skr skw θw pj bj tj dj kj ɡj hj fj vj mj nj lj sj tʃ dʒ".split())


def read_table(path, delimiter="\t"):
    with path.open(encoding="utf-8", newline="") as source:
        yield from csv.DictReader(source, delimiter=delimiter, quoting=csv.QUOTE_NONE if delimiter == "\t" else csv.QUOTE_MINIMAL)


def write_table(path, fields, rows):
    destination = io.StringIO(newline="")
    writer = csv.DictWriter(destination, fieldnames=fields, delimiter="\t", lineterminator="\n",
                            quoting=csv.QUOTE_NONE, quotechar=None)
    writer.writeheader()
    writer.writerows(rows)
    path.write_bytes(destination.getvalue().encode("utf-8"))


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def display_stress(word):
    """eSpeak marks the stressed vowel. Place IPA stress at the start of its syllable."""
    vowels = list(VOWELS.finditer(word))
    if len(vowels) < 2:
        return word.replace("ˈ", "").replace("ˌ", "")
    pieces = re.split("([ˈˌ])", word)
    result = pieces[0]
    for stress, rest in zip(pieces[1::2], pieces[2::2]):
        previous_vowels = list(VOWELS.finditer(result))
        cluster = result[previous_vowels[-1].end():] if previous_vowels else result
        onset = ""
        if cluster:
            onset = next((cluster[-n:] for n in (3, 2) if len(cluster) >= n and cluster[-n:] in ONSETS), cluster[-1:])
            if not previous_vowels:
                onset = cluster
            if onset == "ŋ":
                onset = ""
        start = len(result) - len(onset)
        if stress == "ˈ" and "ˈ" in result:
            stress = "ˌ"
        result = result[:start] + stress + result[start:] + rest
    return result


def display_ipa(phonemes, candidates):
    broad = phonemes.translate(DISPLAY_PHONES)
    comparable = re.sub(r"[ˈˌ .]", "", broad)
    if len(VOWELS.findall(broad)) < 2:
        return "/" + display_stress(broad) + "/"
    stressed = [len(VOWELS.findall(broad[:m.start()])) for m in re.finditer("ˈ", broad)]
    for candidate in candidates:
        candidate = candidate.strip(" /").translate(LEGACY_PHONES).translate(DISPLAY_PHONES)
        positions = [len(VOWELS.findall(candidate[:m.start()])) for m in re.finditer("ˈ", candidate)]
        if len(positions) == 1 and positions == stressed and re.sub(r"[ˈˌ .]", "", candidate) == comparable:
            return "/" + candidate.replace(".", "") + "/"
    return "/" + " ".join(display_stress(word) for word in broad.split()) + "/"


def load_atlas(path):
    path = path.resolve()
    git = ["git", "-c", "safe.directory=" + path.as_posix(), "-C", str(path)]
    revision = subprocess.check_output([*git, "rev-parse", "HEAD"], text=True).strip()
    changes = subprocess.check_output([*git, "status", "--porcelain", "--untracked-files=no"], text=True).strip()
    if revision != ATLAS_REVISION or changes:
        raise ValueError(f"Use the unmodified Word Atlas revision {ATLAS_REVISION}")
    return {row["w"]: row for row in json.loads((path / "data/word-atlas.json").read_text(encoding="utf-8"))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--atlas", type=Path, required=True)
    parser.add_argument("--voice-dir", type=Path, default=ROOT / "build/content-voice")
    parser.add_argument("--curriculum", type=Path, default=ROOT / "build/content-source/curriculum-base.tsv")
    args = parser.parse_args()

    from piper import PiperVoice, SynthesisConfig

    if version("piper-tts") != PIPER_VERSION:
        raise ValueError(f"Install piper-tts=={PIPER_VERSION} in the content environment")
    for name, expected in VOICE_FILES.items():
        if digest(args.voice_dir / name) != expected:
            raise ValueError(f"Unexpected model or configuration: {name}")
    voice = PiperVoice.load(args.voice_dir / (VOICE + ".onnx"))
    voice.config.espeak_voice = "en-gb-x-rp"
    synth = SynthesisConfig(noise_scale=0, noise_w_scale=0)
    atlas = load_atlas(args.atlas)
    licenses = ASSETS / "licenses"
    report = json.loads((licenses / "coverage.json").read_text(encoding="utf-8"))
    ecdict_file = ROOT / "build/content-source/ecdict.csv"
    if digest(ecdict_file) != report["sources"]["ecdict.csv"]["sha256"]:
        raise ValueError("ECDICT does not match the recorded course source")
    rows = [{field: row[field] for field in BASE_FIELDS} for row in read_table(args.curriculum)]
    words = {row["word"] for row in rows}
    dictionary = {row["word"]: row["phonetic"] for row in read_table(ecdict_file, ",") if row["word"] in words}
    approved = {row["item_id"]: row for row in read_table(ROOT / "tools/illustrations.tsv")}
    decisions, generated = course_illustrations(ROOT, ASSETS, rows)
    overrides = {row["word"]: row for row in read_table(ROOT / "tools/pronunciation_overrides.tsv")}
    if overrides.keys() - words:
        raise ValueError("Pronunciation overrides must reference current words")
    if approved.keys() - {row["id"] for row in rows}:
        raise ValueError("Illustration approvals must reference current course items")

    jobs, media, attribution, names = {}, {}, [], {}
    atlas_ipa_count = 0
    for row in rows:
        word = row["word"]
        entry = atlas.get(word, {})
        if word not in media:
            override = overrides.get(word)
            if override is not None:
                ipa, phonemes = override["ipa"], override["phonemes"]
            else:
                phonemes = " ".join("".join(part) for part in voice.phonemize(word))
                phonemes = re.sub(r"[.!?,]+", "", phonemes).strip()
                candidates = re.split(r"\s*,\s*", entry.get("uk", ""))
                ipa = display_ipa(phonemes, [dictionary.get(word, ""), *candidates])
                if ipa != display_ipa(phonemes, [dictionary.get(word, "")]):
                    atlas_ipa_count += 1
            if not phonemes or set(phonemes) - voice.config.phoneme_id_map.keys():
                raise ValueError(f"Invalid pronunciation for {word}: {phonemes}")
            media[word] = (ipa, phonemes)
        row["ipa"], phonemes = media[word]
        # A raw course can share an audio file for differently capitalized words.
        original = row["audio"]
        if not re.fullmatch(r"audio/[a-f0-9]{16}\.mp3", original):
            raise ValueError("Use the base curriculum from generate_curriculum.py")
        by_pronunciation = names.setdefault(original, {})
        if phonemes not in by_pronunciation:
            by_pronunciation[phonemes] = original if not by_pronunciation else original.removesuffix(".mp3") + "-" + row["id"] + ".mp3"
        row["audio"] = by_pronunciation[phonemes]
        jobs[row["audio"]] = phonemes
        row["illustration"] = ""
        approval = approved.get(row["id"])
        generated_source = generated.get(row["id"])
        if generated_source:
            row["illustration"] = generated_source["asset"]
            attribution.append(generated_source)
        elif approval is not None and decisions.get(row["id"], {}).get("action") != "skip":
            if approval["word"] != word or approval["meaning"] != row["meaning"] or approval["atlas_id"] != entry.get("id"):
                raise ValueError(f"Recheck the illustration for {row['id']}")
            image = f"{entry['id']}.webp"
            row["illustration"] = f"{WORD_ATLAS_DIRECTORY}/{image}"
            source = args.atlas / "public/atlas/img" / image
            attribution.append({"item_id": row["id"], "asset": row["illustration"], "sha256": digest(source),
                                "source": f"https://github.com/designfuchen/word-atlas/blob/{ATLAS_REVISION}/public/atlas/img/{image}"})

    # The committed assets stay usable until every new clip has been prepared.
    clips = args.voice_dir / "clips"
    clips.mkdir(exist_ok=True)

    def encode_clip(source, destination):
        encode_wav(source, destination.with_suffix(".tmp.mp3"))
        destination.with_suffix(".tmp.mp3").replace(destination)
        source.unlink()

    completed = {}
    with ThreadPoolExecutor(max_workers=4) as encoding:
        for n, (relative, phonemes) in enumerate(sorted(jobs.items()), 1):
            key = hashlib.sha256((VOICE_FILES[VOICE + ".onnx"] + PIPER_VERSION + phonemes).encode()).hexdigest()
            mp3 = clips / (key + ".mp3")
            if not mp3.is_file() and key not in completed:
                wav = mp3.with_suffix(".wav")
                with wave.open(str(wav), "wb") as output:
                    voice.synthesize_wav(f"[[{phonemes}]]", output, syn_config=synth)
                completed[key] = encoding.submit(encode_clip, wav, mp3)
            jobs[relative] = mp3
            if n % 500 == 0:
                print(f"Prepared {n} / {len(jobs)} clips", flush=True)
        for future in completed.values():
            future.result()
    for relative, source in jobs.items():
        output = ASSETS / relative
        output.parent.mkdir(exist_ok=True)
        shutil.copyfile(source, output)
    for relative in sorted({row["asset"] for row in attribution if not GENERATED.fullmatch(row["asset"])}):
        output = ASSETS / relative
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(args.atlas / "public/atlas/img" / output.name, output)

    write_table(ASSETS / "curriculum.tsv", (*BASE_FIELDS, "illustration", "ipa"), rows)
    write_table(licenses / "illustration-attribution.tsv", ("item_id", "asset", "sha256", "source"), attribution)
    report["version"] = "2026.11.29"
    report["audio_files_expected"] = len(jobs)
    report["pronunciation"] = {"accent": "en-GB", "model": VOICE, "model_revision": "v1.0.0",
                               "model_sha256": VOICE_FILES[VOICE + ".onnx"], "piper": PIPER_VERSION,
                               "ipa_items": len(rows), "atlas_ipa_words": atlas_ipa_count}
    report["illustrations"] = {"source_revision": ATLAS_REVISION, "items": len(attribution),
                               "files": len({row["asset"] for row in attribution})}
    (licenses / "coverage.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Built {len(rows)} IPA entries, {len(jobs)} British MP3s and {report['illustrations']['files']} illustrations.")


if __name__ == "__main__":
    main()
