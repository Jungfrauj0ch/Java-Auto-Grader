# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It unzips and
tidies each submission, compiles and runs every tester with a time limit, turns the output
into marks, and shows how the class performed.

The optional AI assistant offers class review and descriptive student feedback.

AI generation uses Groq. To try the AI review, create a free API key
in the [Groq Console](https://console.groq.com/keys), set it as the `GROQ_API_KEY` environment
variable, and start the app again.

## Quick start

Needs a JDK 21 or newer, with `java` and `javac` on the PATH. Run from the project folder:

|                           | Windows       | macOS / Linux  |
| ------------------------- | ------------- | -------------- |
| Compile and start the app | `run.bat`     | `./run.sh`     |
| Compile only              | `compile.bat` | `./compile.sh` |

### Setting the Groq API key (optional, for AI review)

Create a key in the [Groq Console](https://console.groq.com/keys). Set it in the terminal
you will start the app from, then launch the app from that same terminal. An app that is
already running does not see a key set later, so stop it and start it again.

macOS / Linux (zsh):

```sh
read -s "GROQ_API_KEY?Groq API key: " && export GROQ_API_KEY
./run.sh
```

Under bash, use `read -s -p "Groq API key: " GROQ_API_KEY && export GROQ_API_KEY` instead.

Windows (PowerShell):

```powershell
$aiCredential = Read-Host "Groq API key" -AsSecureString
$env:GROQ_API_KEY = [System.Net.NetworkCredential]::new("", $aiCredential).Password
Remove-Variable aiCredential
.\run.bat
```

The hidden prompt keeps the key out of your shell history. The key lives only in that
terminal session. When you are done, close the terminal or clear the variable
(`unset GROQ_API_KEY` / `Remove-Item Env:GROQ_API_KEY`). Never put the key in
`app.properties`, a script or GitHub. See [docs/GROQ_EVALUATION.md](docs/GROQ_EVALUATION.md)
for the full walkthrough.

## Using the app

The sidebar has two pages:

- **Run grading** (home): drop ZIP files or folders under **Student submissions** and **Tester files**,
  Tester ZIPs can contain question folders or question ZIPs;
  keep helper files beside their tester classes. Leave **Check code similarity** on or off, then click **Run Batch Grading**.
- **Past gradings**: allow users to view historical runs.

In **Past gradings**, open **Prepare feedback email** to choose a student and select AI
feedback from their saved reports. Compile the selected notes, review/edit the recipient,
subject and message, then open a draft in your email app. The message includes only question/part
labels and selected advice. Sending happens in the email app; no email credentials are needed
by the grader. A text download is available if the email app cannot open the complete draft.

A run's results have four tabs:

| Tab                       | What it shows                                                                                                                                                                      |
| ------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Performance dashboard** | Summary cards and class-level charts for the run (see below)                                                                                                                       |
| **Marks**                 | The marks table with flags coloured by severity and a class summary, the `scores.csv` and `issues-report.csv` downloads, the optional course scoresheet export and the backend log |
| **Code similarity**       | Pairs of students whose code reached the similarity threshold, with a side-by-side HTML report                                                                                     |
| **AI review**             | AI feedback for one selected student question or a class review;                                                                                                                   |

### Performance dashboard

The summary cards show the class median, the **Minimum score**, the
**Maximum score**, and how many students **Meet benchmark**. Three bar charts show the **score distribution** as bars at actual scores on a continuous percentage axis, the **students who scored full marks**
on each question, and the **question averages**; hover over a chart to inspect its values.

Final scores include question weights and penalties; question scores are shown before the final
penalty deduction. The benchmark is (50% by default) and is shown separately from review flags.

### `scores.csv`

New `scores.csv` files begin with course identity columns (`OrgDefinedId`, `Username`,
`Last Name`, `First Name`, `Email`) and `Calculated Final Grade Numerator` / `Denominator`,
followed by part and question marks, penalties, status and review flags.

The **Backend output** preview hides workspace and saved-file location notices; the full log stays
unchanged on disk.

### Optional course scoresheet export

Open **Optional: export using an existing course scoresheet** in **Marks** (or on
**Run grading** before the first batch), upload the course template (one CSV, up to 2 MiB by default), then
click **Fill course scoresheet for selected run**. A template uploaded before grading is filled
automatically when the batch finishes.

### Code similarity

With **Check code similarity** on, the arranged submissions are compared after grading using
token fingerprints; no AI key is needed. The HTML report shows matched regions side by side
and `pairs.csv` lists the compared pairs. Similarity is evidence for an instructor to review, not a plagiarism verdict, and it never changes marks. The `plagiarism.*` settings control the threshold (60% by default), the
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
and the `plagiarism.*` keys the similarity check.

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

Use the grade export from eLearn (Brightspace). The template is checked on upload, using the same rules as the export.

**Columns**

| Column | Rule |
| --- | --- |
| OrgDefinedId | Required, unique. Not used for matching. |
| Username | Required, unique. Matches each row to a graded student (case and leading `#` ignored). |
| Calculated Final Grade Numerator | Leave blank. The export fills it in. An existing value that differs from the computed mark is a conflict. |
| Calculated Final Grade Denominator | The run's total marks. Marks are not rescaled. |
| End-of-Line Indicator | `#` |

**File**

- Eight cells per row. Blank rows at the end are ignored; blank rows between students are rejected.
- UTF-8 encoding.
- Not `scores.csv`, which is grading output.

**Export**

- Graded students with no template row are skipped and listed. No rows are added.
- Any conflict stops the export, and no file is written. The reasons are shown above the technical details.

## Tests

Plain-Java test suites (no extra libraries) live in `app/backend/test`; each `*Test` class is its own
entry point. Run them from the project folder:

| Command (macOS / Linux) | Windows | Runs |
| --- | --- | --- |
| `sh tools/test.sh` | `tools\test.bat` | unit tests, then end-to-end tests |
| `sh tools/test.sh unit` | `tools\test.bat unit` | unit tests only (seconds) |
| `sh tools/test.sh e2e` | `tools\test.bat e2e` | end-to-end tests only (about a minute) |

- **Unit tests** check one part each against the IS442 exam rules: tester output parsing, marks
  and penalties, the 20-mark scheme read from `data/Tester-Files`, folder and header checks
  (rules 8 and 9), compiling and running testers (rule 7, timeouts, crashes), ZIP extraction,
  statistics and the course scoresheet template.
- **`e2e.SampleBatchE2ETest`** grades the six sample submissions through `UploadedGradingJob`,
  compares `scores.csv` with `app/backend/test/resources/groundtruth.txt`, then fills
  `IS442-ScoreSheet.csv` through `ScoresheetJob`.
- **`e2e.ExamRulesE2ETest`** breaks one exam rule at a time in copies of a full-marks submission
  (compile error, infinite loop, missing file, folder not renamed, missing header, stale `.class`)
  and checks that only the affected marks change.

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
output/               created while running (git-ignored)
```
