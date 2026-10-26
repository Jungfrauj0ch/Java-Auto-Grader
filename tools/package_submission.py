#!/usr/bin/env python3
"""Build the assessment ZIP from an explicit list of active project files.

AI-assisted with Codex. Uses only Python's standard library; the released app
itself needs a JDK, not Python. Never copies keys, generated output or old code.
"""

import argparse
from pathlib import Path
import re
import zipfile


ROOT = Path(__file__).resolve().parent.parent
SCRIPTS = [f"{name}.{suffix}" for name in ("compile", "run", "dashboard", "grade", "serve")
           for suffix in ("bat", "sh")]
CONFIG_FILES = ("app.properties", "dummy.properties", "roster.csv", "sections.csv", "users.csv")


def project_files():
    """Map existing working-tree files into the required release layout."""
    files = {}
    for source in sorted((ROOT / "app/backend/src").rglob("*.java")):
        files["src/backend/" + source.relative_to(ROOT / "app/backend/src").as_posix()] = source
    files["src/frontend/App.java"] = ROOT / "app/frontend/App.java"
    files["lib/javelit.jar"] = ROOT / "javelit.jar"
    for name in SCRIPTS + ["README.md"]:
        files[name] = ROOT / name
    for name in CONFIG_FILES:
        files["app/backend/config/" + name] = ROOT / "app/backend/config" / name
    # These are supplied assessment resources, including required exercise .class files.
    # Keep the native dashboard's static assets because its backend/CLI remains available.
    for folder in ("data/student-submission", "data/Tester-Files", "data/RenameToYourUsername",
                   "data/dummy", "app/web"):
        for source in sorted((ROOT / folder).rglob("*")):
            if source.is_file() and source.name != ".DS_Store" and "__MACOSX" not in source.parts:
                files[source.relative_to(ROOT).as_posix()] = source
    for source in sorted((ROOT / "docs").glob("*.md")):
        files[source.relative_to(ROOT).as_posix()] = source
    dependencies = ROOT / "docs/JAVELIT_DEPENDENCIES.txt"
    if dependencies.is_file():
        files[dependencies.relative_to(ROOT).as_posix()] = dependencies
    # Include the reviewable deck source, not transient render output.
    deck_source = ROOT / "docs/presentation/build-deck.mjs"
    if deck_source.is_file():
        files[deck_source.relative_to(ROOT).as_posix()] = deck_source
    return files


def release_readme(team, slides):
    return f"""JAVA AUTO-GRADER - RELEASE INSTRUCTIONS

Primary application: Javelit. Requires JDK 21 or newer with java and javac on PATH.
Extract the entire ZIP to one folder. Commands below run from that folder.

Windows:
    .\\compile.bat
    .\\run.bat
macOS/Linux (use sh even if executable permissions were not preserved):
    sh compile.sh
    sh run.sh

run compiles before opening the application. dashboard is an alias for run.
Upload data/student-submission and data/Tester-Files, then Run Batch Grading.
Results and CSV reports are saved under output/. No API key is needed for grading.
Optional AI generation reads its key from the environment; no credential is bundled.

Release layout:
    src/backend/       active Java packages
    src/frontend/      Javelit application source
    classes/           intentionally EMPTY in the ZIP; filled by compile
    lib/javelit.jar    bundled Javelit and its dependencies
    media/             empty; this UI needs no separate media assets
    app/backend/config external configuration, with no assumed student sections
    data/              assessment resources and synthetic robustness fixtures
    app/web/           retained legacy dashboard assets

All release Java sources, including the frontend, compile into classes/.
Javelit also compiles/reloads its source while running. The launch script supplies
classes/ as its backend classpath. No precompiled application classes are needed.

Optional command line: grade.bat run (Windows) or sh grade.sh run.
Optional legacy dashboard: serve.bat (Windows) or sh serve.sh.
These are compatibility tools; the presentation's primary application is Javelit.

Presentation: {slides or 'NOT INCLUDED - this is a development package'}
Team identifier: {team}
If GX-TY is shown, replace it with the actual group/team ID before submission.
The deck remains a team-review draft until rehearsed and its AI-use appendix checked.
README.md describes the development repository; use this file for release paths.

Excluded: obsolete root src/grader, app/dashboard, backup data, application .class
files, output runs, local credentials, and test build output. Required exercise
.class resources under data/ are intentionally retained.
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path,
                        default=ROOT / "output/submission/Java-Auto-Grader-submission.zip")
    parser.add_argument("--team", default="GX-TY", help="For example G1-T3; defaults to a visible placeholder")
    deck = parser.add_mutually_exclusive_group(required=True)
    deck.add_argument("--slides", type=Path, help="Team-reviewed .pptx or .pdf to include")
    deck.add_argument("--without-slides", action="store_true", help="Development package only")
    parser.add_argument("--replace", action="store_true", help="Replace an existing generated ZIP")
    args = parser.parse_args()
    if not re.fullmatch(r"(?:G\d+-T\d+|GX-TY)", args.team):
        parser.error("--team must look like G1-T3, or use the GX-TY placeholder")
    files = project_files()
    slide_name = None
    if args.slides:
        if not args.slides.is_file() or args.slides.suffix.lower() not in (".pptx", ".pdf"):
            parser.error("--slides must be an existing PowerPoint or PDF file")
        slide_name = args.team + args.slides.suffix.lower()
        files[slide_name] = args.slides.resolve()
    for name, source in files.items():
        if not source.is_file() or source.is_symlink():
            parser.error(f"Required source is missing or is a link: {source}")
    output = args.output.resolve()
    if output.exists() and not args.replace:
        parser.error(f"ZIP already exists: {output}; choose another path or use --replace")
    if output in (source.resolve() for source in files.values()):
        parser.error("The output ZIP must not replace an input file")
    output.parent.mkdir(parents=True, exist_ok=True)
    # Exclusive mode prevents accidental overwrite; --replace is explicit.
    with zipfile.ZipFile(output, "w" if args.replace else "x", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("classes/", "")
        archive.writestr("media/", "")
        for name, source in sorted(files.items()):
            archive.write(source, name)
        archive.writestr("SUBMISSION_README.txt", release_readme(args.team, slide_name))
    print(f"Created {output}")
    print(f"{len(files)} files; classes/ is empty; team {args.team}")
    if not slide_name:
        print("Development package only: presentation not included.")
    print("Verify a clean extraction with: python tools/verify_submission.py <zip-path>")


if __name__ == "__main__":
    main()
