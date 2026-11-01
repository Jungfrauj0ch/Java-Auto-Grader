# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It unzips and
tidies each submission, compiles and runs every tester with a time limit, turns the results
into marks, and shows how the class did. Everything happens in one browser app built with
[Javelit](https://javelit.io): upload two folders, run the batch, then review the performance
dashboard, the score report, code similarity and optional AI feedback.

The optional AI assistant offers class review and descriptive student feedback. Student
feedback reviews complete retained Java files for one selected question, explaining supported
strengths and useful improvements without numerical AI ratings. It never changes course marks.

AI generation uses Groq. Grading never needs it; to try the AI review, create a free API key
in the [Groq Console](https://console.groq.com/keys), set it as the `GROQ_API_KEY` environment
variable, and start the app again. The free tier allows only a few reviews, so each teammate
should use their own key. See [AI setup, usage and verification](docs/AI_ASSISTANCE.md) and
the [professor's Groq evaluation walkthrough](docs/GROQ_EVALUATION.md).

## Quick start

Needs a JDK 21 or newer, with `java` and `javac` on the PATH. Run from the project folder:

|                         | Windows       | macOS / Linux  |
| ----------------------- | ------------- | -------------- |
| Compile and start the app | `run.bat`     | `./run.sh`     |
| Compile only            | `compile.bat` | `./compile.sh` |

`run` compiles the backend first, then starts the app and prints its address, normally
<http://localhost:8080>. Press Ctrl+C in the terminal to stop it. Sample inputs to try are in
`data/student-submission` (seven student ZIPs) and `data/Tester-Files`.

These two launchers are the whole program. Developer tools (the test runner and the
submission packager) live in `tools/`. After editing backend code in `app/backend/src`, stop
the app with Ctrl+C and start it again with `run`: reloading the page only reloads the
frontend, while the launcher rebuilds the backend. If a new helper method reports
`cannot find symbol`, restart through the launcher.

Always start the app with `run`. If the page only says **This app seems empty!** and the
terminal shows `NoClassDefFoundError ... (wrong name: App)`, Javelit was started from a folder
path spelled differently from the disk (for example `c:\` instead of `C:\`, which some terminals
use). Javelit 0.86 then cannot load the app, so `run` first switches to the folder's exact
spelling (`ui.javelit.RealPath`).

## Using the app

The sidebar has two pages:

- **Run grading** (home): choose the folders under **Step 1: Student submissions** and
  **Step 2: Tester files**, leave **Check plagiarism** on or off, then click
  **Run Batch Grading**. The button becomes available once both folders are chosen, and each
  step folds away once its folder is selected. If the selected folder holds more than one copy
  of the same student's submission, the page says so (suggesting the original ZIP subfolder when
  that is the likely fix) and grading stays disabled until the selection is corrected. Grading runs in the background with a progress
  bar that counts the students as they are graded; **Cancel grading** stops the batch. When it
  finishes, the batch's results appear below.
- **Past gradings**: reopen any earlier run. Its banner says the marks are historical;
  opening a run never grades it again.

A run's results have four tabs:

| Tab | What it shows |
| --- | --- |
| **Performance dashboard** | Summary cards and class-level charts for the run (see below) |
| **Score Report** | The marks table with flags coloured by severity and a class summary, the `scores.csv` and `arrangement-report.csv` downloads, the optional course scoresheet export and the backend log |
| **Code similarity** | Pairs of students whose code reached the similarity threshold, with a side-by-side HTML report |
| **AI review** | Optional AI feedback for one student, a class review or extra test ideas; see [docs/AI_ASSISTANCE.md](docs/AI_ASSISTANCE.md) |

Uploads stay selected when you switch pages; removing one disables grading until both folders
are chosen again. There is no deadline for the whole batch, but every compile and every tester
run has its own time limit. A batch is not recovered after a crash.

### Performance dashboard

The first results tab reads the complete saved run without running student code again. The
summary cards show the class average (with the median), the **Minimum score**, the
**Maximum score**, and how many students **Meet benchmark** as "x out of y". Three class-level
charts show the **score distribution** as a line graph, the **students who scored full marks**
on each question, and the **question averages**; hover over a chart to inspect its values.
Missing question data is explained instead of showing misleading empty charts.

Final scores include question weights and penalties; question scores are shown before the final
penalty deduction. The benchmark is `analytics.pass.percent` (50% by default) and is shown
separately from review flags. Students with no available marks are left out of the score
statistics and are not counted as earning full marks. Question averages are the mean share of
the available marks earned, before penalties: for example, 10/10, 5/10 and 0/10 give 50%.

### `scores.csv`

New `scores.csv` files begin with course identity columns (`OrgDefinedId`, `Username`,
`Last Name`, `First Name`, `Email`) and `Calculated Final Grade Numerator` / `Denominator`,
followed by part and question marks, penalties, status and review flags. Usernames have a
leading `#` and lose any academic-year upload prefix. Header names and email IDs are read
from the submission before missing headers are repaired; missing names are derived from the
account name and emails use the configured `email.domain`. `OrgDefinedId` is a stable
application-generated UUID, not a school-issued ID. No student sections are assumed: the
supplied project materials contain none.

Downloads stream the saved file from disk; on-screen previews stop at 2 MiB and larger reports
show a download notice instead. A legacy `section` column is left out of downloads, while the
saved file stays untouched. Download links expire after 30 minutes and can be refreshed. The
**Backend output** preview hides workspace and saved-file location notices; the full log stays
unchanged on disk.

### Optional course scoresheet export

Open **Optional: export using an existing course scoresheet** in **Score Report** (or on
**Run grading** before the first batch), upload the course template (one CSV, up to 2 MiB), then
click **Fill course scoresheet for selected run**. A template uploaded before grading is filled
automatically when the batch finishes. Filling a template never runs student code again; the
template and the saved marks stay unchanged. See [Course scoresheet export](#course-scoresheet-export)
for the rules.

### Code similarity

With **Check plagiarism** on, the arranged submissions are compared after grading using
token fingerprints; no AI key is needed. The HTML report shows matched regions side by side
and `pairs.csv` lists the compared pairs. Tester files and the configured starter code are
excluded. Similarity is evidence for an instructor to review, not a plagiarism verdict, and it
never changes marks. The `plagiarism.*` settings control the threshold (60% by default), the
minimum student-written tokens (50) and the fingerprint size; reports go to `output/plagiarism`.

## Modules

| #   | Module                                   | Owner      | Package(s)                         |
| --- | ---------------------------------------- | ---------- | ---------------------------------- |
| 1   | Submission / ZIP processor               | Nhat Quang | `loader`, `validation` (arranging) |
| 2   | Validator + autocorrection               | Ashley     | `validation`                       |
| 3   | Compiler + tester manager                | Swee Min   | `compile`                          |
| 4   | Execution + timeout manager              | Eileen     | `execution`                        |
| 5   | Marking engine + analytics               | Kellysia   | `marking`, `analytics`             |
| 6   | Report + configuration + main controller | Tristan    | `report`, `config`, `grader`       |
| -   | Javelit frontend                         | Swee Min   | `app/frontend/App.java`, `ui.javelit` |
| -   | Code similarity                          | -          | `plagiarism`                       |
| -   | AI review assistant (Groq)               | -          | `ai`                               |

Shared data types live in `model`. `ExecutionResult` / `ExecutionStatus` are the contract
between execution (module 4) and marking (module 5).

```
Run grading page: uploaded submissions + testers
  -> grader.UploadedGradingJob   runs the controller in its own JVM
  -> loader + validation         arrange each student into Q1, Q2, ... folders          (modules 1, 2)
  -> execution                   javac + the tester for each part, with time limits     (3, 4)
  -> marking                     tester output -> marks, one StudentResult per student  (5)
  -> analytics                   class statistics and question difficulty              (5)
  -> ResultStore                 output/ui-runs/run-*/results/<run>/ (scores, metadata, diagnostics)
  -> Javelit pages               performance dashboard, score report, similarity, AI review
```

The frontend starts each backend task as a separate Java process: `grader.UploadedGradingJob`
(grading), `plagiarism.PlagiarismJob` (similarity), `ai.AiReviewJob` (AI review) and
`report.scoresheet.ScoresheetJob` (course export). The grading job reports its progress through
`grader.ProgressFile`. Saved results and AI reports are read back in-process.

### Frontend code responsibilities

The page layout and browser session state stay in `app/frontend/App.java`, together with its
nested `PerformanceDashboard`, which builds the dashboard's summaries and charts so Javelit
reloads them with the page. `app/frontend/compact-head.html` holds page-wide CSS (a wider column
and tighter spacing) that the launchers pass to Javelit. Classes under
`app/backend/src/ui/javelit` hold the rest, with no Javelit dependency, and are tested directly:

- `BackendRunner`: start a backend job, follow its progress, stop it on cancellation and preview its log.
- `GradingTask`: run a batch in the background so the page can show progress and cancel it.
- `AiReportView`: reopen and check a saved AI report for display.
- `ReportFiles`: read the saved scores report and prepare bounded previews.
- `ReportDownloads`: serve complete CSV files and similarity reports through local download links.
- `SavedRunCatalog`: find completed runs and their saved AI reports.
- `SubmissionUploads`: spot duplicate student submissions in an upload before grading starts.
- `ScoreTable`: interpret score CSV schemas and render escaped marks tables.
- `CourseScoresheetExporter`: validate an uploaded template, run the export job and clean up.
- `FrontendSettings`: load the frontend's `ui.*` options from the shared properties file.

## Grading rules

Each tester (`Q1aTester.java`) grades one sub-question (`Q1a`), and sub-questions add up to their
question (`Q1`). The maximum for a tester is read from its source (the sum of `score += n`), so
it is known even when a student's code does not compile.

| What happened                                     | Marks                                                       | Status                      |
| ------------------------------------------------- | ----------------------------------------------------------- | --------------------------- |
| Tester finished and printed its score             | that score, clamped to 0..max                               | Full marks / Partial / Zero |
| Score disagrees with the number of `Passed` lines | the printed score; flagged for review                       |                             |
| Timed out or crashed part-way                     | passed tests x (max / tests) with partial credit on, else 0 | Timed out / Runtime error   |
| Exited without printing a score (`System.exit`)   | as above                                                    | Runtime error               |
| Did not compile                                   | 0, first compiler error recorded                            | Compile error               |
| Question folder or source file missing            | 0                                                           | Missing                     |

Question marks are then multiplied by any configured weight, configured penalties for
submission problems are deducted, and the total never goes below 0. A student is flagged for
review when any sub-question was not graded normally, a score looked inconsistent, or the
arrangement step found a problem it could not fix.

## Analytics

The `analytics` package computes these measures; the summary printed when a batch finishes and
the AI review's locally calculated facts use them.

| Measure                                | Meaning                                                                                   |
| -------------------------------------- | ----------------------------------------------------------------------------------------- |
| Mean, median, std dev, quartiles, mode | of total marks; std dev is the population form                                            |
| Skewness                               | negative: a tail of low scores; positive: a tail of high scores                           |
| Facility                               | mean mark / max mark (0-1, higher is easier): Easy >= 0.85, Moderate >= 0.6, Hard >= 0.35 |
| Discrimination                         | facility in the top 27% of the class minus the bottom 27% (>= 0.4 good, < 0 suspicious)   |
| Test-case pass rate                    | share of students whose code reached a test and passed it                                 |
| Rank, percentile, z-score              | per student; tied totals share a rank                                                     |
| Pass rate / at risk                    | at or above / below `analytics.pass.percent`                                              |

## Configuration

Settings live in `app/backend/config/app.properties`; restart the app after changing them.
The JVM property `autograder.config` can select another file. Besides the arrangement settings
(question folders and files, username pattern, placeholder folder), the main keys are:

```properties
# Saved runs outside the frontend's own upload folders
results.dir=output/results
# Credit passed tests when a tester times out or crashes
grading.partial.credit=true
# Optional tester maximum, question weight and per-anomaly penalty:
# grading.max.Q1a=3
# grading.weight.Q3=2
# grading.penalty.MISSING_HEADER=0.5
# Time limit per tester, compile time limit and students graded in parallel
tester.timeout.seconds=3
compile.timeout.seconds=30
execution.threads=4
# Benchmark for the performance dashboard and the pass rate
analytics.pass.percent=50
# Frontend work folders and limits for auxiliary jobs
ui.runs.dir=output/ui-runs
ui.plagiarism.enabled=true
ui.command.timeout.seconds=30
```

The `ai.*` keys configure the optional AI review (Groq; the key is read from `GROQ_API_KEY`)
and the `plagiarism.*` keys the similarity check. Compiler and tester runs are child processes
with time limits, and each stdout/stderr stream is captured up to 1,000,000 bytes (the rest is
drained and discarded, and diagnostics record the truncation). This isolates grading, but it is
not an operating-system security sandbox.

`lib/javelit.jar` is bundled. To download it again:

```
curl -L -o lib/javelit.jar https://repo1.maven.org/maven2/io/javelit/javelit/0.86.0/javelit-0.86.0-all.jar
```

## Controller lifecycle

`GradingPipeline` is the single controller. It validates the settings, tester selection,
marking scheme, input manifest and output paths before arranging students. Folders may
contain unsupported files: these become submission anomalies. Ambiguous student identities,
conflicting tester copies and overlapping input/output roots fail before grading starts;
identical duplicate testers are reported and one copy is used.

The stages are **Preparing → Arranging → Testing → Saving → Completed**, with **Cancelled** or
**Failed** as the other outcomes. Compile errors, missing sources, timeouts and runtime errors
do not stop the batch. Each run works on its own copy of the inputs; cancellation or failure
removes only that run's private files after its workers stop. Cancellation is accepted up to
the saving step, which then finishes as one operation.

## Saved runs

Batches graded in the app are saved under `output/ui-runs/run-*/results/<yyyyMMdd-HHmmss>/`;
runs in `results.dir` are listed too.

- `scores.csv`: the marks sheet, one row per student
- `raw/<user>/<part>.txt`: tester output kept for review
- `arrangement-report.csv`: arrangement diagnostics for that batch
- `diagnostics.txt` / `diagnostics.properties`: readable and structured anomaly and error records
- `evidence/<record>-<channel>.txt`: captured compiler/tester output and exception traces
- `run.properties`: run identity, storage version, per-part results and every test outcome

Runs are written to a private pending folder, then published with an atomic directory move,
so an incomplete run is never listed. Concurrent saves get distinct IDs. Text that looks like
a spreadsheet formula is prefixed with `'` so opening a CSV in Excel cannot run anything a
student printed. New runs use storage versions 6 and 7, which keep part and test results in
`run.properties` instead of separate CSV files. Saved history accepts complete runs in those
versions; the older CSV-based versions 1–5 are no longer supported. If a run's stored totals
disagree with totals rebuilt from its inputs, loading reports the discrepancy instead of
showing changed marks.

Every grading attempt also records arrangement anomalies and fixes, batch warnings, compiler
and tester outcomes with exit codes, durations and captured output, statuses, review flags and
penalty reasons. **COMPLETE** diagnostics include all evidence the attempt captured, each
stream bounded with explicit truncation; failed or cancelled attempts keep **PARTIAL**
diagnostics in a `.attempts/` folder beside the saved runs, outside the run history.

## Course scoresheet export

The export fills the course template from a saved run without running student code again. The
supported header is exactly these eight columns, in this order:

```csv
OrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,Calculated Final Grade Denominator,End-of-Line Indicator
```

Identity cells, row order, denominator text and the final `#` are preserved. Only matched blank
numerators are filled, using the engine's final total including penalties. Output is UTF-8 CSV
with CRLF records.

| Case                                                          | Export behaviour                                                                                                                                           |
| ------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Matching                                                      | Ignore surrounding whitespace/case for lookup, remove one template username `#` and only a leading `YYYY-YYYY-` submission prefix. No name/email guessing. |
| Existing mark equals computed mark                            | Preserve original text, including decimal places.                                                                                                          |
| Existing mark differs or is nonnumeric for a matched student  | Block; review the template and result. There is no automatic mark override.                                                                                |
| Template student has no result                                | Warn and preserve the existing mark or blank; do not invent zero.                                                                                          |
| Result has no template student, or identity is duplicated     | Block and list the conflict. Select the correct assessment/template or correct the source roster.                                                          |
| Denominator differs from result maximum at two decimal places | Block; no implicit mark rescaling or denominator rewriting.                                                                                                |
| Compile error, missing source, timeout or other review flag   | Preserve the engine's computed marks and display warnings.                                                                                                 |
| Incomplete grading, unknown maximum or invalid numerical data | Block; resolve configuration/grading and produce a complete result first.                                                                                  |

The export always covers the entire selected run. It never writes into the results folder, the
selected run or the template. `data/student-submission` also contains `T2.zip`; for a six-student
template demonstration, grade a folder containing only the six term-prefixed student ZIPs, since
an extra unmatched result correctly blocks the export.

## Tests

```powershell
.\tools\test.bat
```

On macOS/Linux use `sh tools/test.sh`. It compiles `app/backend/src` with `app/backend/test`, runs
every `*Test` class in its own JVM, then compiles the frontend and runs its checks, stopping at the
first failure. The suites cover tester parsing, marking rules and analytics; real JVM execution
(compile errors, infinite loops, `System.exit`); the controller's
preflight, workspaces, lifecycle, cancellation and atomic publication; diagnostics; the course
export; the similarity checker; the AI review against a fake Groq server; the backend jobs; and
the rendered Javelit pages, including the performance dashboard and duplicate-upload checks.
Tests use synthetic identities and temporary files.

Verified on Windows on 31 October 2026: all 36 backend suites and the 3 frontend suites
(237 checks) passed, and the merged app was checked in a browser against saved sample runs.

## Submission package

The course requires `src`, an empty `classes`, `media` and `lib`, plus the compile and run
scripts. `tools/package_submission.py` builds that ZIP from this repository, and
`tools/verify_submission.py` extracts it into a clean folder, compiles it, grades the seven
sample ZIPs and checks the expected marks and reports:

```powershell
python tools/package_submission.py --slides path/to/GX-TY.pptx --team GX-TY
python tools/verify_submission.py output/submission/Java-Auto-Grader-submission.zip
```

Replace `GX-TY` with your group/team identifier; add `--replace` to rebuild an existing ZIP.
Python is needed only for these tools, not for the app. Use the
[presentation guide](docs/PRESENTATION_GUIDE.md) for the timed demonstration and Q&A.

## Project layout

```
compile.bat / .sh     rebuild app/backend/classes from scratch (old classes are cleared)
run.bat / .sh         compile, then start the Javelit app
app/
  backend/src/        backend packages
    model/            shared types (Submission, Anomaly, ExecutionResult)
    config/           AppConfig
    loader/           zip extraction
    validation/       arrangement, structure checks, header fixes and naming
    compile/          tester discovery
    execution/        TestExecutor + ProcessTestExecutor
    marking/          mark calculations and result storage
    analytics/        class statistics, question difficulty and rankings
    grader/           GradingPipeline controller and the upload grading job
    report/           arrangement report, run diagnostics and course scoresheet export
    plagiarism/       token similarity and side-by-side HTML reports
    ai/               optional AI review, provider boundary and separate report storage
    csv/              raw CSV syntax
    filesystem/       file listing helpers
    ui/javelit/       frontend services (no Javelit dependency)
  backend/test/       automated tests, one *Test class per suite
  backend/config/     app.properties
  frontend/           App.java (the Javelit pages), compact-head.html (page CSS) and tests
lib/javelit.jar       Javelit 0.86.0 with its bundled dependencies
data/                 sample submissions and testers, starter code, robustness fixtures
docs/                 AI review guide, Groq evaluation, presentation guide, dependency
                      inventory, and the 22 October readiness review (a historical snapshot)
tools/                test runner and submission packaging
output/               created while running (git-ignored)
```

## AI use for course scoresheet export

OpenAI Codex assisted with this feature's design, code, tests and documentation. Major prompts
asked it to plan course-format export in small/medium commits, preserve existing grading/storage
behaviour, and then implement the approved sequence. The resulting design separates raw CSV
handling, template validation, immutable reconciliation previews and file writing; the interfaces
consume the same exporter. Saved numeric precision was corrected to keep reopened exports
consistent. AI assistance is recorded here and in commit history. Team members should review these
decisions and explain them in the presentation's AI Use appendix.

## AI use for main-controller consolidation

OpenAI Codex assisted with the approved controller plan, implementation, tests and documentation.
The prompt requested small/medium commits integrating the team's latest modules. The original
nine-step sequence gained a separate execution-adapter commit so Eileen's `ProcessRunner`
could serve the shared grading contract. Design decisions include injected execution/storage
boundaries, preflight before arrangement, per-run workspace ownership, typed lifecycle events,
cooperative cancellation with a saving boundary, atomic publication and thin launch adapters.
Grading rules and course-template reconciliation remain in their existing modules. Team
members should review the commit sequence and add the prompts, adopted decisions, verification
and remaining manual acceptance to the presentation's AI Use appendix.

## AI use for run diagnostics

OpenAI Codex assisted with the approved nine-commit plan, implementation, tests and documentation
for "Save a complete anomaly/error report with every run". The design uses immutable structured
records, bounded compiler/tester evidence, atomic publication with grades and separate
failed/cancelled attempt reports. Existing scoring and course-template rules remain unchanged.
Review found and corrected attempt-directory aliases, listener polling failures and damaged
bundles being mistaken for legacy runs. Team members should review the commits and include the
prompts, adopted design choices, test evidence and remaining manual checks in the presentation's
AI Use appendix.
