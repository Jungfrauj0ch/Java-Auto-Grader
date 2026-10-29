#!/usr/bin/env python3
"""Extract a release ZIP into a new folder, compile it, and grade its samples.

AI-assisted with Codex. Leaves logs and the extracted app for a manual UI rehearsal.
This does not claim that another teammate's machine or a browser has been tested.
"""

import argparse
import csv
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parent.parent


def run_checked(command, folder, log_name):
    with (folder / log_name).open("w", encoding="utf-8") as log:
        result = subprocess.run(command, cwd=folder, stdout=log, stderr=subprocess.STDOUT,
                                timeout=180, check=False)
    if result.returncode:
        raise RuntimeError(f"Command failed ({result.returncode}); inspect {folder / log_name}")


def sample_hashes(folder):
    return {path.relative_to(folder).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
            for name in ("data/student-submission", "data/Tester-Files")
            for path in (folder / name).rglob("*") if path.is_file()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip", type=Path)
    args = parser.parse_args()
    checks = ROOT / "output/submission-checks"
    checks.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix="clean-", dir=checks)).resolve()
    with zipfile.ZipFile(args.zip) as archive:
        names = archive.namelist()
        if any(name.startswith("classes/") and name != "classes/" for name in names):
            raise RuntimeError("The submission classes/ directory is not empty")
        for name in names:
            target = (folder / name).resolve()
            if not target.is_relative_to(folder):
                raise RuntimeError(f"Archive path leaves the clean extraction folder: {name}")
        archive.extractall(folder)
    if not (folder / "classes").is_dir() or any((folder / "classes").iterdir()):
        raise RuntimeError("The clean extraction must start with an empty classes/ directory")
    print(f"Clean extraction: {folder}", flush=True)
    compile_command = ["cmd.exe", "/c", "compile.bat"] if os.name == "nt" else ["sh", "compile.sh"]
    run_checked(compile_command, folder, "verification-compile.log")
    if not (folder / "classes/App.class").is_file():
        raise RuntimeError("The release compile did not build the frontend")
    before = sample_hashes(folder)
    run_checked(["java", "-cp", "classes", "grader.UploadedGradingJob",
                 "app/backend/config/app.properties", "data/student-submission", "data/Tester-Files",
                 "output/results"], folder, "verification-grading.log")
    if sample_hashes(folder) != before:
        raise RuntimeError("Grading changed the sample inputs")
    scores = list((folder / "output/results").glob("*/scores.csv"))
    if len(scores) != 1:
        raise RuntimeError(f"Expected one saved result; found {len(scores)}")
    with scores[0].open(encoding="utf-8-sig", newline="") as source:
        reader = csv.DictReader(source)
        rows = list(reader)
        if "section" in reader.fieldnames:
            raise RuntimeError("Generated scores still include section assignments")
    expected = {"#chee.teo.2022": 12, "#david.2024": 10, "#fen.lai.2022": 10,
                "#jing.lim.2021": 0, "#ping.lee.2023": 20, "#xing.yan.2023": 1,
                "#xing.yan.2023-2": 0}
    actual = {row["Username"]: float(row["Calculated Final Grade Numerator"]) for row in rows}
    if len(rows) != len(expected) or actual != expected or any(
            float(row["Calculated Final Grade Denominator"]) != 20 for row in rows):
        raise RuntimeError(f"Sample marks changed: {actual}")
    for filename in ("scores.csv", "arrangement-report.csv", "run.properties", "diagnostics.properties", "diagnostics.txt"):
        if not (scores[0].parent / filename).is_file():
            raise RuntimeError(f"Missing generated report: {filename}")
    for filename in ("parts.csv", "tests.csv", "diagnostics.csv"):
        if (scores[0].parent / filename).exists():
            raise RuntimeError(f"Removed report was generated: {filename}")
    print(f"PASS: compiled all release Java, graded {len(rows)} samples, generated scores and arrangement reports.")
    print(f"PASS: all {len(before)} sample input files unchanged.")
    print(f"Manual browser rehearsal still required: run the launcher inside {folder}")


if __name__ == "__main__":
    main()
