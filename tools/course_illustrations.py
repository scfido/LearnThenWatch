"""Apply reviewed generated illustrations to one course's packaged assets."""

import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
from tempfile import NamedTemporaryFile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
COURSES = ("ket", "pet")
APPROVAL_FIELDS = ("item_id", "image_id", "input_sha256", "sha256")
SOURCE_FIELDS = ("item_id", "asset", "sha256", "source")
SHA256 = re.compile(r"[a-f0-9]{64}")
WORD_ATLAS_DIRECTORY = "illustrations/word-atlas"
GENERATED = re.compile(r"illustrations/generated/(ket|pet)/(\1_[a-z0-9][a-z0-9_-]*)\.webp")


def table(path, fields=None):
    with path.open(encoding="utf-8-sig", newline="") as file:
        reader = csv.DictReader(file, delimiter="\t", quoting=csv.QUOTE_NONE)
        if fields is not None and reader.fieldnames != list(fields):
            raise ValueError(f"{path}: unexpected TSV fields")
        return list(reader)


def recipe_for(folder):
    return json.loads((folder / "recipe.json").read_text(encoding="utf-8"))


def generation_inputs(task, recipe):
    return {field: task[field] for field in ("image_id", "sense", "scene")} | {"recipe": recipe}


def input_fingerprint(inputs):
    encoded = json.dumps(inputs, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


def export_jobs(root, assets, course, path):
    folder = root / "tools/course_illustrations" / course
    curriculum = {row["id"]: row for row in table(assets / "curriculum.tsv") if row["stage"].lower() == course}
    recipe = recipe_for(folder)
    jobs, seen = {}, set()
    for task in table(folder / "tasks.tsv"):
        item_id = task["item_id"]
        current = curriculum.get(item_id)
        if (item_id in seen or current is None
                or (current["word"], current["meaning"]) != (task["word"], task["meaning"])):
            raise ValueError(f"{course.upper()}: recheck task for {item_id}")
        seen.add(item_id)
        if task["action"] in ("reuse", "skip"):
            continue
        image_id = task["image_id"]
        owner = image_id.partition("_")[0]
        if (task["action"] != "generate" or not all(task[field] for field in ("sense", "scene", "criterion"))
                or not GENERATED.fullmatch(f"illustrations/generated/{owner}/{image_id}.webp")):
            raise ValueError(f"{course.upper()}: invalid generation task for {item_id}")
        inputs = generation_inputs(task, recipe)
        data = {**inputs, "criterion": task["criterion"], "input_sha256": input_fingerprint(inputs)}
        job = jobs.setdefault(image_id, {**data, "item_ids": []})
        if any(job[field] != value for field, value in data.items()):
            raise ValueError(f"{course.upper()}: conflicting tasks for {image_id}")
        job["item_ids"].append(item_id)
    for job in jobs.values():
        job["item_ids"].sort()
    payload = {"schema_version": 1, "jobs": [jobs[image_id] for image_id in sorted(jobs)]}
    path.parent.mkdir(parents=True, exist_ok=True)
    write_atomic(path, lambda file: file.write(json.dumps(payload, ensure_ascii=False, indent=2) + "\n"))
    return len(jobs)


def course_illustrations(root, assets, rows, selected=None):
    curriculum = {row["id"]: row for row in rows}
    decisions, sources, hashes = {}, {}, {}
    image_inputs = {}
    for course in (selected,) if selected else COURSES:
        folder = root / "tools/course_illustrations" / course
        decisions_path = folder / "tasks.tsv"
        for task in table(decisions_path):
            item_id = task["item_id"]
            if item_id in decisions or not item_id.startswith(course + "_"):
                raise ValueError(f"{decisions_path}: duplicate or wrong-course item {item_id}")
            decisions[item_id] = task

        approvals = table(folder / "approved.tsv", APPROVAL_FIELDS)
        recipe = recipe_for(folder) if approvals else None
        for approval in approvals:
            item_id = approval["item_id"]
            image_id = approval["image_id"]
            task = decisions.get(item_id)
            current = curriculum.get(item_id)
            if (not item_id.startswith(course + "_") or item_id in sources or task is None or current is None
                    or task["action"] != "generate" or task["image_id"] != image_id
                    or current["word"] != task["word"] or current["meaning"] != task["meaning"]):
                raise ValueError(f"{folder}: recheck generated illustration approval for {item_id}")
            owner = image_id.partition("_")[0]
            asset = f"illustrations/generated/{owner}/{image_id}.webp"
            if not GENERATED.fullmatch(asset) or not all(
                SHA256.fullmatch(approval[field]) for field in ("input_sha256", "sha256")
            ):
                raise ValueError(f"{folder}: invalid generated illustration approval for {item_id}")

            if asset not in hashes:
                data = (assets / asset).read_bytes()
                if data[:4] != b"RIFF" or data[8:12] != b"WEBP":
                    raise ValueError(f"{asset}: expected a WebP image")
                hashes[asset] = hashlib.sha256(data).hexdigest()
            if hashes[asset] != approval["sha256"]:
                raise ValueError(f"{asset}: generated illustration SHA-256 mismatch")
            fingerprint = approval["input_sha256"]
            if image_inputs.setdefault(asset, fingerprint) != fingerprint:
                raise ValueError(f"{asset}: shared illustration must use the same input fingerprint")
            if fingerprint != input_fingerprint(generation_inputs(task, recipe)):
                raise ValueError(f"{item_id}: generated illustration needs review for the current inputs")
            provenance = "generated:" + fingerprint
            sources[item_id] = {
                "item_id": item_id, "asset": asset, "sha256": hashes[asset], "source": provenance,
            }
    return decisions, sources


def write_atomic(path, write):
    file = NamedTemporaryFile(mode="w", dir=path.parent, encoding="utf-8", newline="", delete=False)
    temp = Path(file.name)
    try:
        with file:
            write(file)
        temp.chmod(path.stat().st_mode & 0o777 if path.exists() else 0o644)
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def write_table(path, fields, rows):
    def write(file):
        writer = csv.DictWriter(file, fields, delimiter="\t", quotechar=None, quoting=csv.QUOTE_NONE, lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)

    write_atomic(path, write)


def apply_course(root, assets, course, apply):
    curriculum_path = assets / "curriculum.tsv"
    source_path = assets / "licenses/illustration-attribution.tsv"
    report_path = assets / "licenses/coverage.json"
    rows = table(curriculum_path)
    decisions, approved = course_illustrations(root, assets, rows, selected=course)
    sources = {entry["item_id"]: entry for entry in table(source_path, SOURCE_FIELDS)}
    changed = 0
    for row in rows:
        item_id = row["id"]
        if row["stage"].lower() != course:
            continue
        source = approved.get(item_id)
        previous = sources.get(item_id)
        previous_asset = row["illustration"]
        if source:
            row["illustration"] = source["asset"]
            sources[item_id] = source
        elif decisions.get(item_id, {}).get("action") == "skip" or GENERATED.fullmatch(previous_asset):
            row["illustration"] = ""
            sources.pop(item_id, None)
        changed += previous_asset != row["illustration"] or previous != sources.get(item_id)

    if apply and changed:
        report = json.loads(report_path.read_text(encoding="utf-8"))
        report["illustrations"].update(items=len(sources), files=len({row["asset"] for row in sources.values()}))
        write_table(source_path, SOURCE_FIELDS, (sources[row["id"]] for row in rows if row["id"] in sources))
        write_atomic(report_path, lambda file: file.write(json.dumps(report, ensure_ascii=False, indent=2) + "\n"))
        write_table(curriculum_path, rows[0].keys(), rows)
    return changed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--course", type=str.lower, choices=COURSES, required=True)
    operation = parser.add_mutually_exclusive_group()
    operation.add_argument("--apply", action="store_true", help="Update packaged curriculum and attribution")
    operation.add_argument("--export-jobs", action="store_true", help="Export generation jobs for the selected course")
    args = parser.parse_args()
    if args.export_jobs:
        path = ROOT / "build/course-illustrations" / args.course / "jobs.json"
        count = export_jobs(ROOT, ASSETS, args.course, path)
        print(f"{args.course.upper()}: {count} jobs exported to {path}")
        return
    changed = apply_course(ROOT, ASSETS, args.course, args.apply)
    print(f"{args.course.upper()}: {changed} illustration mappings {'updated' if args.apply else 'to update'}")


if __name__ == "__main__":
    main()
