# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It unzips and
tidies each submission, compiles and runs every tester with a time limit, turns the results
into marks, and shows how the class did. Everything happens in one browser app built with
[Javelit](https://javelit.io): upload student ZIPs and a tester ZIP (or folders), run the batch,
then review the performance dashboard, the score report, code similarity and optional AI feedback.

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

These two launchers are the whole program. Developer tools (the submission packager and
release verifier) live in `tools/`. After editing backend code in `app/backend/src`, stop
the app with Ctrl+C and start it again with `run`: reloading the page only reloads the
frontend, while the launcher rebuilds the backend. If a new helper method reports
`cannot find symbol`, restart through the launcher.

Always start the app with `run`. If the page only says **This app seems empty!** and the
terminal shows `NoClassDefFoundError ... (wrong name: App)`, Javelit was started from a folder
path spelled differently from the disk (for example `c:\` instead of `C:\`, which some terminals
use). Javelit 0.86 then cannot load the app, so `run` first switches to the folder's exact
spelling (through the shared `filesystem.FileTree` utility).

## Using the app

The sidebar has two pages:

- **Run grading** (home): drop ZIP files or folders under **Student submissions** and **Tester files**,
  or use the single **Browse folders** button to select a normal folder. ZIP files can be dropped
  directly into the same upload area. Files, folders and ZIPs inside folders are detected
  automatically, with no upload mode to select. Tester ZIPs can contain question folders or question ZIPs;
  keep helper files beside their tester classes. Leave **Check plagiarism** on or off, then click **Run Batch Grading**.
  The button becomes available once both inputs are chosen, and each
  step folds away once its files are selected. Duplicate student submissions are rejected when
  grading starts. Grading runs in the background with a progress
  bar that counts the students as they are graded; **Cancel grading** stops the batch. When it
  finishes, the batch's results appear below.
- **Past gradings**: reopen any earlier run. Its banner says the marks are historical;
  opening a run never grades it again.

A run's results have four tabs:

| Tab | What it shows |
| --- | --- |
| **Performance dashboard** | Summary cards and class-level charts for the run (see below) |
| **Score Report** | The marks table with flags coloured by severity and a class summary, the `scores.csv` and `issues-report.csv` downloads, the optional course scoresheet export and the backend log |
| **Code similarity** | Pairs of students whose code reached the similarity threshold, with a side-by-side HTML report |
| **AI review** | Optional AI feedback for one student, a class review or extra test ideas; see [docs/AI_ASSISTANCE.md](docs/AI_ASSISTANCE.md) |

Uploads stay selected when you switch pages; removing one disables grading until both inputs
are chosen again. There is no deadline for the whole batch, but every compile and every tester
run has its own time limit. A batch is not recovered after a crash.

### Performance dashboard

The first results tab reads the complete saved run without running student code again. The
summary cards show the class average (with the median), the **Minimum score**, the
**Maximum score**, and how many students **Meet benchmark** as "x out of y". Three class-level
charts show the **score distribution** as bars at actual scores on a continuous percentage axis,
the **students who scored full marks**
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
and tighter spacing) that the launchers pass to Javelit. `app/frontend/folder-upload.html` is registered
by the app itself and reads folder drops before the framework's native file uploader. It uploads
all files together while preserving their relative paths. Classes under
`app/backend/src/ui/javelit` hold the rest, with no Javelit dependency, and are tested directly:

- `BackendRunner`: start a backend job, follow its progress, stop it on cancellation and preview its log.
- `GradingTask`: run a batch in the background so the page can show progress and cancel it.
- `AiReportView`: reopen and check a saved AI report for display.
- `ReportFiles`: read the saved scores report and prepare bounded previews.
- `ReportDownloads`: serve complete CSV files and similarity reports through local download links.
- `SavedRunCatalog`: find completed runs and their saved AI reports.
- `ScoreTable`: interpret score CSV schemas and render escaped marks tables.
- `CourseScoresheetExporter`: validate an uploaded template, run the export job and clean up.
- `FrontendSettings`: load the frontend's `ui.*` options from the shared properties file.

## Grading rules

Upload a tester ZIP or the whole tester folder, including question subfolders and helper Java files.
ZIPs are inspected for runnable Java classes, including nested question ZIPs, and extracted with
their folder structure intact. ZIPs inside an uploaded tester folder are also expanded automatically.
Tester names are unrestricted:
the app finds classes declaring `public static void main(String[] args)` (including varargs).
Files without that entry point are helpers, rather than separate grading jobs. The current
runner uses classes in the default package.

Each runnable tester produces one report part. Student answer files are found from the
classes it references, including references through helpers. Keep question subfolders such
as `q2` when uploading: a tester there that calls `Part1` grades `Q2/Part1.java`, regardless
of whether the tester is named `GradePart1.java`, `BoardChecks.java`, or something else.
Configured question files disambiguate supplied reference answers from helpers. Helpers
are compiled with each tester; official answer copies never replace the mapped student files.

Maximum marks are read from literal `score += n` increments, a `Total:n/max` source format,
or a CSV header such as `Total(5.0)`. Use `grading.max.<report-part>` when the source does not
declare a readable maximum. Existing suffix-based report names such as `Q1a` are preserved;
other testers use their class name as the report part. `tester.suffix` no longer filters uploads.

Output supports the existing `Test` / `Passed` / `Failed` format and uppercase `TEST` /
`PASS` / `FAIL`. A final numeric total or a CSV row such as `,2.0,2.0,1.0,5.0` supplies the mark;
CSV component marks must add up to the final total. Unknown output formats still need an adapter.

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

`analytics.Statistics` provides the small set of summaries used by the performance dashboard
and the backend completion log:

| Measure | Meaning |
| --- | --- |
| Count | Students with an assessable maximum |
| Class average and median | Summary of final percentages, after penalties |
| Minimum and maximum score | Lowest and highest final marks, after penalties |
| Meet benchmark | Students at or above `analytics.pass.percent` |

The dashboard builds its score distribution, full-mark percentages and question averages
directly from saved results in `App.PerformanceDashboard`. AI review calculates its own
factual counts from retained grading evidence.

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
# Time limit per tester and compile time limit
tester.timeout.seconds=3
compile.timeout.seconds=30
# Number of students graded simultaneously (testers stay in order per student)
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
removes only that run's private files after the current tester stops. Students are graded one
at a time, with each student's testers run in order. Cancellation is accepted up to
the saving step, which then finishes as one operation.

## Saved runs

Batches graded in the app are saved under `output/ui-runs/run-*/results/<yyyyMMdd-HHmmss>/`;
runs in `results.dir` are listed too.

- `scores.csv`: the marks sheet, one row per student
- `raw/<user>/<part>.txt`: tester output kept for review
- `issues-report.csv`: submission issues and automatic fixes for that batch
- `diagnostics.properties`: structured anomaly and error records used by AI review
- `evidence/<record>-<channel>.txt`: captured compiler/tester output and exception traces
- `run.properties`: run identity, storage version, per-part results and every test outcome

Each save claims a new folder, writes its reports, then makes the complete `run.properties`
file available in one atomic move. Incomplete runs are never listed. Concurrent saves get
distinct IDs. Text that looks like
a spreadsheet formula is prefixed with `'` so opening a CSV in Excel cannot run anything a
student printed. New runs use storage versions 6 and 7, which keep part and test results in
`run.properties` instead of separate CSV files. Saved history accepts complete runs in those
versions and older CSV-based formats. If a run's stored totals
disagree with totals rebuilt from its inputs, loading reports the discrepancy instead of
showing changed marks.

Every saved grading run also records arrangement anomalies and fixes, batch warnings, compiler
and tester outcomes with exit codes, durations and captured output, statuses, review flags and
penalty reasons. **COMPLETE** diagnostics include all evidence the attempt captured, each
stream bounded with explicit truncation. New runs do not generate the unused text diagnostics
or separate failed-attempt reports. Only the current structured diagnostics format is supported;
saved runs that require older diagnostic CSV or text reports must be graded again.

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
| Result has no template student                               | Warn and exclude that result from this export. Do not add a row or invent student details.                                                                 |
| Identity is duplicated                                       | Block and list the conflict. Correct the source roster or grading results.                                                                                 |
| Denominator differs from result maximum at two decimal places | Block; no implicit mark rescaling or denominator rewriting.                                                                                                |
| Compile error, missing source, timeout or other review flag   | Preserve the engine's computed marks and display warnings.                                                                                                 |
| Incomplete grading, unknown maximum or invalid numerical data | Block; resolve configuration/grading and produce a complete result first.                                                                                  |

The export fills only matching existing scoresheet rows. Unmatched students are listed prominently
beside the download; no rows are added or removed. It never writes into the results folder, the
selected run or the template. For example, a run containing the six term-prefixed student ZIPs and
`T2.zip` can fill the six-student template, with a warning that `T2` was excluded. The ordinary
`scores.csv` report still contains every graded student.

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
    analytics/        summary statistics for the dashboard
    grader/           GradingPipeline controller and the upload grading job
    report/           arrangement report, run diagnostics and course scoresheet export
    plagiarism/       token similarity and side-by-side HTML reports
    ai/               optional AI review, provider boundary and separate report storage
    csv/              raw CSV syntax
    filesystem/       file listing helpers
    ui/javelit/       frontend services (no Javelit dependency)
  backend/config/     app.properties
  frontend/           App.java (the Javelit pages), compact-head.html and folder-upload.html
lib/javelit.jar       Javelit 0.86.0 with its bundled dependencies
data/                 sample submissions and testers, starter code, robustness fixtures
docs/                 AI review guide, Groq evaluation, presentation guide, dependency
                      inventory, and the 22 October readiness review (a historical snapshot)
tools/                submission packaging and release verification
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
cooperative cancellation with a saving boundary, complete saved-run metadata and thin launch adapters.
Grading rules and course-template reconciliation remain in their existing modules. Team
members should review the commit sequence and add the prompts, adopted decisions, verification
and remaining manual acceptance to the presentation's AI Use appendix.

## AI use for run diagnostics

OpenAI Codex assisted with the approved nine-commit plan, implementation, tests and documentation
for "Save a complete anomaly/error report with every run". The design uses immutable structured
records and bounded compiler/tester evidence saved with grades.
Existing scoring and course-template rules remain unchanged.
Review found and corrected attempt-directory aliases, listener polling failures and damaged
bundles being mistaken for legacy runs. Team members should review the commits and include the
prompts, adopted design choices, test evidence and remaining manual checks in the presentation's
AI Use appendix.
