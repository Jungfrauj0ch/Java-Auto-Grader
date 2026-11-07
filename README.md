# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It unzips and
tidies each submission, compiles and runs every tester with a time limit, turns the output
into marks, and shows how the class performed.

The optional AI assistant offers class review and descriptive student feedback. Student
feedback reviews complete retained Java files for one selected question, explaining supported
strengths and useful improvements without numerical AI ratings. It never changes course marks.

AI generation uses Groq. To try the AI review, create a free API key
in the [Groq Console](https://console.groq.com/keys), set it as the `GROQ_API_KEY` environment
variable, and start the app again.

## Quick start

Needs a JDK 21 or newer, with `java` and `javac` on the PATH. Run from the project folder:

|                           | Windows       | macOS / Linux  |
| ------------------------- | ------------- | -------------- |
| Compile and start the app | `run.bat`     | `./run.sh`     |
| Compile only              | `compile.bat` | `./compile.sh` |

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
  bar that counts the students as they are graded;
- **Past gradings**: reopen any earlier run.

A run's results have four tabs:

| Tab                       | What it shows                                                                                                                                                                      |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Performance dashboard** | Summary cards and class-level charts for the run (see below)                                                                                                                       |
| **Score Report**          | The marks table with flags coloured by severity and a class summary, the `scores.csv` and `issues-report.csv` downloads, the optional course scoresheet export and the backend log |
| **Code similarity**       | Pairs of students whose code reached the similarity threshold, with a side-by-side HTML report                                                                                     |
| **AI review**             | AI feedback for one selected student question or a class review; see [docs/AI_ASSISTANCE.md]                                                                              |

### Performance dashboard

The first results tab reads the complete saved run without running student code again. The
summary cards show the class average (with the median), the **Minimum score**, the
**Maximum score**, and how many students **Meet benchmark**. Three class-level
charts show the **score distribution** as bars at actual scores on a continuous percentage axis,
the **students who scored full marks**
on each question, and the **question averages**; hover over a chart to inspect its values.
Missing question data is explained instead of showing misleading empty charts.

Final scores include question weights and penalties; question scores are shown before the final
penalty deduction. The benchmark is `analytics.pass.percent` (50% by default) and is shown
separately from review flags.

### `scores.csv`

New `scores.csv` files begin with course identity columns (`OrgDefinedId`, `Username`,
`Last Name`, `First Name`, `Email`) and `Calculated Final Grade Numerator` / `Denominator`,
followed by part and question marks, penalties, status and review flags. Usernames have a
leading `#` and lose any academic-year upload prefix. Header names and email IDs are read
from the submission before missing headers are repaired; missing names are derived from the
account name and emails use the configured `email.domain`. `OrgDefinedId` is a stable
application-generated UUID, not a school-issued ID. No student sections are assumed: the
supplied project materials contain none.

Downloads serve the saved file from disk; on-screen previews stop at 2 MiB by default and larger reports
show a download notice instead. A legacy `section` column is left out of downloads, while the
saved file stays untouched. Download links expire after 30 minutes by default and can be refreshed. The
**Backend output** preview hides workspace and saved-file location notices; the full log stays
unchanged on disk.

### Optional course scoresheet export

Open **Optional: export using an existing course scoresheet** in **Score Report** (or on
**Run grading** before the first batch), upload the course template (one CSV, up to 2 MiB by default), then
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

| #   | Module                                   | Owner      | Package(s)                            |
| --- | ---------------------------------------- | ---------- | ------------------------------------- |
| 1   | Submission / ZIP processor               | Nhat Quang | `loader`, `validation` (arranging)    |
| 2   | Validator + autocorrection               | Ashley     | `validation`                          |
| 3   | Compiler + tester manager                | Swee Min   | `compile`                             |
| 4   | Execution + timeout manager              | Eileen     | `execution`                           |
| 5   | Marking engine + analytics               | Kellysia   | `marking`, `analytics`                |
| 6   | Report + configuration + main controller | Tristan    | `report`, `config`, `grader`          |
| -   | Javelit frontend                         | Swee Min   | `app/frontend/App.java`, `ui.javelit` |
| -   | Code similarity                          | -          | `plagiarism`                          |
| -   | AI review assistant (Groq)               | -          | `ai`                                  |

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
reloads them with the page.

- `BackendRunner`: start a backend job, follow its progress, stop it on cancellation and preview its log.
- `GradingTask`: run a batch in the background so the page can show progress and cancel it.
- `UploadPreparer`: inspect ZIPs through Java's ZIP filesystem and prepare uploaded files for the backend.
- `AiReportView`: reopen and check a saved AI report for display.
- `ReportFiles`: read the saved scores report and prepare bounded previews.
- `ReportDownloads`: serve complete CSV files and similarity reports through local download links.
- `SavedRunCatalog`: find completed runs and their saved AI reports.
- `ScoreTable`: interpret score CSV schemas and render escaped marks tables.
- `CourseScoresheetExporter`: validate an uploaded template, run the export job and clean up.
- `FrontendSettings`: load the frontend's `ui.*` options from the shared properties file.
- `ReportSettings`: validate report preview, scoresheet upload and download-link limits separately.

## Grading rules

Upload a tester ZIP or the whole tester folder, including question subfolders and helper Java files.
ZIPs are inspected for runnable Java classes, including nested question ZIPs, and extracted with
their folder structure intact. ZIPs inside an uploaded tester folder are also expanded automatically.
Tester names are unrestricted:
the app finds classes declaring `public static void main(String[] args)` (including varargs).

Each runnable tester produces one report part. Student answer files are found from the
classes it references, including references through helpers.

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

| Measure                   | Meaning                                         |
| ------------------------- | ----------------------------------------------- |
| Count                     | Students with an assessable maximum             |
| Class average and median  | Summary of final percentages, after penalties   |
| Minimum and maximum score | Lowest and highest final marks, after penalties |
| Meet benchmark            | Students at or above `analytics.pass.percent`   |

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
# Report previews and template uploads have separate byte limits
ui.report.preview.bytes=2097152
ui.scoresheet.max.upload.bytes=2097152
# Download-link lifetime and capacity per category
ui.download.lifetime.seconds=1800
ui.download.max.links=64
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
contain unsupported files: these become submission anomalies.

The stages are **Preparing → Arranging → Testing → Saving → Completed**, with **Cancelled** or
**Failed** as the other outcomes. Compile errors, missing sources, timeouts and runtime errors
do not stop the batch.

## Saved runs

Batches graded in the app are saved under `output/ui-runs/run-*/results/<yyyyMMdd-HHmmss>/`;
runs in `results.dir` are listed too.

- `scores.csv`: the marks sheet, one row per student
- `issues-report.csv`: submission issues and automatic fixes for that batch
- `diagnostics.properties`: structured anomaly and error records used by AI review
- `evidence/<record>-<channel>.txt`: captured compiler/tester output and exception traces

## Course scoresheet export

The export fills the course template from a saved run without running student code again. The
supported header is exactly these eight columns, in this order:

```csv
OrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,Calculated Final Grade Denominator,End-of-Line Indicator
```

Identity cells, row order, denominator text and the final `#` are preserved. Only matched blank
numerators are filled, using the engine's final total including penalties. Output is UTF-8 CSV
with CRLF records.

## Project layout

```
compile.bat / .sh     run compile.bat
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
