from base64 import b64decode
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from course_illustrations import (
    APPROVAL_FIELDS, SOURCE_FIELDS, apply_course, course_illustrations, export_jobs, table,
)

IMAGE = b64decode("UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoBAAEAAUAmJaQAA3AA/vmYAAA=")
IMAGE_ID = "ket_sample"
ASSET = f"illustrations/generated/ket/{IMAGE_ID}.webp"
FIELDS = "item_id\tword\tmeaning\taction\timage_id\tsense\tscene\tcriterion\n"


class IllustrationCoursesTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.assets = self.root / "assets"
        sources = self.assets / "licenses"
        sources.mkdir(parents=True)
        (sources / "illustration-attribution.tsv").write_text("\t".join(SOURCE_FIELDS) + "\n")
        (sources / "coverage.json").write_text('{"illustrations":{"items":0,"files":0}}')
        (self.assets / "curriculum.tsv").write_text(
            "id\tstage\tword\tmeaning\tillustration\texample\n"
            'ket_sample\tKET\tmonkey\t猴子\t\tShe said, "Look at the monkey!"\n'
            "pet_sample\tPET\tmonkey\t猴子\t\tThe monkey climbed the tree.\n",
            encoding="utf-8",
        )
        image = self.assets / ASSET
        image.parent.mkdir(parents=True)
        image.write_bytes(IMAGE)
        for course in ("ket", "pet"):
            folder = self.folder(course)
            folder.mkdir(parents=True)
            (folder / "tasks.tsv").write_text(
                FIELDS + f"{course}_sample\tmonkey\t猴子\tgenerate\t{IMAGE_ID}\t猴子\tA monkey.\t能认出猴子。\n",
                encoding="utf-8",
            )
            (folder / "recipe.json").write_text('{"model":"flux2-klein-4b","seed":42}')
            (folder / "approved.tsv").write_text("\t".join(APPROVAL_FIELDS) + "\n")

    def folder(self, course):
        return self.root / "tools" / "course_illustrations" / course

    def export(self, course):
        path = self.root / "build" / course / "jobs.json"
        self.assertEqual(export_jobs(self.root, self.assets, course, path), 1)
        return json.loads(path.read_text(encoding="utf-8"))["jobs"][0]

    def approve(self, course, fingerprint):
        digest = hashlib.sha256(IMAGE).hexdigest()
        with (self.folder(course) / "approved.tsv").open("a") as file:
            file.write(f"{course}_sample\t{IMAGE_ID}\t{fingerprint}\t{digest}\n")

    def test_courses_export_separately_and_apply_the_same_reviewed_asset(self):
        ket, pet = self.export("ket"), self.export("pet")
        self.assertEqual(ket["item_ids"], ["ket_sample"])
        self.assertEqual(pet["item_ids"], ["pet_sample"])
        self.assertEqual(ket["input_sha256"], pet["input_sha256"])
        for course in ("ket", "pet"):
            self.approve(course, ket["input_sha256"])

        self.assertEqual(apply_course(self.root, self.assets, "ket", apply=False), 1)
        self.assertEqual([row["illustration"] for row in table(self.assets / "curriculum.tsv")], ["", ""])
        self.assertEqual(apply_course(self.root, self.assets, "ket", apply=True), 1)
        self.assertEqual([row["illustration"] for row in table(self.assets / "curriculum.tsv")], [ASSET, ""])
        self.assertEqual(apply_course(self.root, self.assets, "pet", apply=True), 1)
        rows = table(self.assets / "curriculum.tsv")
        self.assertEqual([row["illustration"] for row in rows], [ASSET, ASSET])
        self.assertEqual(rows[0]["example"], 'She said, "Look at the monkey!"')
        coverage = json.loads((self.assets / "licenses/coverage.json").read_text())
        self.assertEqual(coverage["illustrations"], {"items": 2, "files": 1})

    def test_publish_rejects_stale_input_or_changed_webp(self):
        self.approve("ket", "0" * 64)
        rows = table(self.assets / "curriculum.tsv")
        with self.assertRaisesRegex(ValueError, "current inputs"):
            course_illustrations(self.root, self.assets, rows)
        approval = self.folder("ket") / "approved.tsv"
        approval.write_text(approval.read_text().replace("0" * 64, self.export("ket")["input_sha256"]))
        image = self.assets / ASSET
        image.write_bytes(IMAGE + b"x")
        with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
            course_illustrations(self.root, self.assets, rows)


if __name__ == "__main__":
    unittest.main()
