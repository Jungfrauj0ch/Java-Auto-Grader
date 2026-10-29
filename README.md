# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It
unzips and tidies each submission, compiles and runs every tester with a time
limit, turns the results into marks, and reports class analytics. It runs from
the command line, the local web dashboard, or the Javelit web frontend.

The web frontend also includes an optional **AI Review Assistant** for student feedback,
class review and additional test ideas. It works from saved results, previews the evidence
before sending, and keeps AI reports separate from authoritative marks.
AI generation uses Groq. See
[AI setup, usage and verification](docs/AI_ASSISTANCE.md) and the
[professor's Groq evaluation walkthrough](docs/GROQ_EVALUATION.md).

## Modules

| #   | Module                                   | Owner        | Package(s)                         | State on this branch                                                |
| --- | ---------------------------------------- | ------------ | ---------------------------------- | ------------------------------------------------------------------- |
| 1   | Submission / ZIP processor               | Nhat Quang   | `loader`, `validation` (arranging) | from `feat/sm-testing`                                              |
| 2   | Validator + autocorrection               | Ashley       | `validation`                       | from `feat/sm-testing`                                              |
| 3   | Compiler + tester manager                | Swee Min     | `compile`                          | from `feat/sm-testing`                                              |
| 4   | Execution + timeout manager              | Eileen       | `execution`                        | `ProcessRunner` integrated through `TestExecutor`                   |
| 5   | **Marking engine + analytics**           | **Kellysia** | **`marking`, `analytics`**         | **complete, with self-test**                                        |
| 6   | Report + configuration + main controller | Tristan      | `report`, `config`, `grader`     | shared controller, saved diagnostics, atomic runs and course export |
| -   | User interfaces                          | -            | `ui.cli`, `ui.web`       | CLI and local web dashboard over the shared controller            |
| -   | Access control                           | -            | `auth`, `rbac`                     | sign-in, roles, section scope and audit log (web dashboard)     |

Shared data types live in `model`. `ExecutionResult` / `ExecutionStatus` are the
contract between execution (module 4) and grading (module 5).

```
student .zip files
  -> loader + validation   arrange into output/arranged/run-<unique>/<user>/Q1, Q2, ...   (modules 1, 2)
  -> execution             copy each question folder to scratch, javac, run tester with timeout   (3, 4)
  -> marking               parse tester output, apply marking rules, StudentResult per student      (5)
  -> analytics             class statistics, distribution, question difficulty                     (5)
  -> ResultStore           output/results/<run>/scores.csv, run.properties, raw/                    (5)
  -> CLI / web dashboard / CSV
```

## Running it

Needs a JDK 17 or newer (`javac` on the PATH). Run everything from the project folder.

|                              | Windows            | macOS / Linux       |
| ---------------------------- | ------------------ | ------------------- |
| Javelit frontend (JDK 21+)    | `run.bat`          | `./run.sh`          |
| Compile backend              | `compile.bat`      | `sh compile.sh`     |

Only the compile and UI startup scripts are retained. `run.bat` / `run.sh` compile
the backend and open the Javelit frontend. The launchers
pass the compiled backend on Javelit's classpath; use them instead of launching `App.java` alone.
After editing backend helpers in `app/backend/src`, stop Javelit with `Ctrl+C` and
restart with `run.bat` / `./run.sh`. Reloading the page only reloads the frontend;
the launcher rebuilds the backend. If a new helper method reports `cannot find symbol`,
restart through the launcher so the frontend uses the updated compiled classes.
After compiling, use `java -cp app/backend/classes ui.cli.GraderCli run --config "path with spaces/app.properties"` for a command-line batch;
the legacy `Main` class also remains available for CLI, AI and export integrations.
CLI options include `--config custom.properties --submissions inputs --testers testers`.
`ui.cli.ServeLauncher` accepts a config path or named options too.
The legacy Swing GUI was removed in the latest team update; use one of the web interfaces below.

### Command line

```
java -cp app/backend/classes ui.cli.GraderCli [command] [options]

  menu                 interactive menu (default)
  run                  arrange, compile, test and grade every submission, then show the summary
  report               class overview for a saved run
  questions            per-question difficulty, discrimination and hardest test cases
  ranking              students ranked by total, with percentile and z-score
  student <username>   one student's marks, test by test (part of a name is enough)
  runs                 list saved runs
  diagnostics          inspect saved anomalies, errors and captured evidence
  export <file.csv>    write a run's marks sheet
  export-scoresheet <file.csv>  fill the course template from a saved run
  serve                start the local web dashboard (sign in from a browser)

  -c, --config <file>       config file (default app/backend/config/app.properties)
  -s, --submissions <path>  folder of student .zip files, or one .zip containing them
  -t, --testers <path>      tester folder or .zip (default: search for tester.folder)
  -r, --results <dir>       where runs are saved
      --run <id>            saved run to read (default: latest)
      --section <name>      only include this section in analytics
      --student <username>  exact username filter for diagnostics (case insensitive)
      --details             include captured evidence text (diagnostics only)
      --attempt <dir>       read attempt diagnostics directly, without loading config
      --host <address>      dashboard address (serve only; default web.host, normally 127.0.0.1)
      --port <n>            dashboard port (serve only; default web.port; 0 picks a free port)
  -v, --verbose             show every sub-question while grading
```

Exit codes: 0 success, 1 failure, 2 bad usage.

### Web dashboard

After compiling, `java -cp app/backend/classes ui.cli.ServeLauncher` starts the alternative browser dashboard and
prints its address, normally `http://127.0.0.1:8090/`. Open it, sign in, and press Ctrl+C in the
terminal to stop it. `--port <n>` picks another port (`--port 0` takes any free one) and
`--config <file>` another config. Each person sees only what their role and sections allow:

- **Overview, Students, Questions**: class analytics and a student page with
  every test case; a section filter in the top ribbon applies to all of them. Students has
  **Export CSV** (the marks sheet for the sections shown) and, for staff covering every
  section, **Course scoresheet** (see [Course scoresheet export](#course-scoresheet-export)).
- **Runs**: choose which saved run the other pages show; professors and admins can start a
  grading job (the configured submissions and testers) and follow or cancel it.
  Whole-class job controls require access to all sections; section-limited staff retain
  their permitted saved results but cannot list, inspect, start or cancel these jobs.
- **Diagnostics**: the saved run's records, with captured evidence for professors and admins.
- **Sections**: each course section with its professors, TAs and latest class mean.
- **My results** (students): their own marks and test outcomes against the class mean and
  median. Students never receive expected/actual values or raw tester output.
- **Admin**: create accounts, change roles, sections and passwords, view the permission
  matrix and the audit log.

The server is the JDK's built-in HTTP server with no other dependencies; the browser app
(`app/web`) is plain HTML, CSS and JavaScript modules. `app/web/API.md` describes every endpoint.
It binds to `127.0.0.1` by default, so only this computer can reach it. Binding another address
(`--host` / `web.host`) prints a warning, because the dashboard speaks plain HTTP.

### Web frontend

Use JDK 21 or newer for Javelit 0.86.0, and run from the repository root:

```powershell
.\run.bat
```

1. Open **Run grading** in the sidebar and upload the **Step 1: Student submissions** and **Step 2: Tester files** folders.
2. Check the file counts and similarity option, then click **Run Batch Grading**. The button becomes
   available once both folders are selected. The completed run automatically saves its CSV reports.
3. Review the completed batch under **Performance dashboard**. The summary cards show the
   class average (with median), **Minimum score**, **Maximum score**, and **Meet benchmark**
   as “x out of y”. Three class-level charts show the **score distribution as a line graph**,
   **students who scored full marks**, and
   **Question averages**. Hover over the graphs to inspect values.
   Missing question data is explained instead of showing
   misleading empty graphs.
4. Open **Score Report** to download the CSV reports you need. No scoresheet upload is
   required. **Code similarity** and **AI review** remain available in their own tabs.

The dashboard reads the complete saved grading results without running student code again.
Final scores include question weights and penalties; question scores are shown before the
final penalty deduction. All graphs use the whole selected run. The benchmark uses the current `analytics.pass.percent`
configuration (50% by default), and is labelled separately from review flags. Students with
no available marks are excluded from score statistics.

The full-marks chart shows the percentage of students in the run earning all available
marks for each question. Bar labels show percentages, such as 85.71% for 6 out of 7 students;
hover over a bar to see the student count. Students without an
assessable result are not counted as earning full marks. Final penalties do not affect
question completion. Minimum and maximum scores are final marks
after weights and penalties, among students with available marks; actual zero scores are included.

Question averages show the mean percentage of available marks earned for each question,
before final penalties. For example, scores of 10/10, 5/10 and 0/10 give a 50% average.
Students without an assessable result for a question are excluded from that question's
average. This chart replaces the student-results breakdown.

The **Backend output** preview hides workspace, arranged-submission, arrangement-report,
saved-results and saved-diagnostics location notices. Grading messages remain visible.
The full backend log remains unchanged on disk.

The initial **Run grading** page shows no marks until a batch completes in the current browser session.
Use **Past gradings** in the sidebar to reopen a previous run; its banner identifies those marks as
historical. Changing uploaded files does not recalculate a completed batch.
Uploads remain available when switching sidebar pages;
removing an upload clears its selected files and disables grading until both folders are selected again.

| Download | Contents |
| --- | --- |
| `scores.csv` | Per-part and per-question marks, penalties, final totals, maximum marks and review flags |
| `arrangement-report.csv` | Submission arrangement issues and fixes saved for the selected run |

New `scores.csv` files begin with course identity columns (`OrgDefinedId`, `Username`,
`Last Name`, `First Name`, `Email`) and `Calculated Final Grade Numerator` / `Denominator`.
The remaining columns include part/question marks, penalties and review details. Student
sections are not included in the marks overview or generated scoresheets: the supplied
project materials contain no student section assignments, so none are assumed.
Usernames have a leading `#` in this CSV; an academic-year upload prefix is removed.
Header names and email IDs are read before missing headers are repaired. Missing names
are derived from the account name; emails use the configured `email.domain`.
`OrgDefinedId` is a stable application-generated UUID, not a school-issued ID.
Saved runs in the previous CSV format can still be
reopened, exported and used with the AI Review Assistant.

The same downloads are available under **Past gradings** when selecting an existing **Saved grading run**. A legacy
`section` column is omitted from downloaded `scores.csv` files; the original saved files
remain untouched, and other field values and formula guards are preserved. Scores that
do not need this compatibility adjustment are served as saved. A missing or unreadable
scores report is explained instead of offering an empty download.
Saved CSV reports stream directly from disk without a 2 MiB download limit. On-screen
previews remain bounded at 2 MiB; larger scoresheets show a download notice instead of a
partial marks table or partial AI student selection. Legacy section removal also streams
one CSV record at a time. Download links expire after 30 minutes and can be refreshed.

There is no fixed deadline for the whole grading batch. Individual compilation and tester
timeouts still apply. The backend compiles once when the application launches, rather than
on each grading click. Full backend logs stay on disk; only their last 2 MiB are shown when
they exceed the preview limit. Auxiliary AI/export/similarity commands keep their own limits.
This remains a synchronous grading flow with stage messages; it does not promise live
per-student progress, a cancel button, or crash recovery.

**Optional roster export:** open the collapsed **Optional: export using an existing course
scoresheet** section in **Score Report**, or on **Run grading** before the first batch. Upload `IS442-ScoreSheet.csv` (one CSV, up
to 2 MiB), then click **Fill course scoresheet for selected run**. The template, validation
messages and **Download course-scoresheet.csv** link all stay inside this section. This
section starts collapsed and stays open through actions while a template is uploaded.
Filling a template does not execute student code again. If a template is uploaded before starting a new batch,
its completed copy is prepared automatically afterward in the same optional section.
Changing the run, replacing/removing the upload, or starting a new attempt clears the displayed course download.
Previously issued links keep their original contents until they expire.

The original template and saved grading results remain unchanged. Identity cells, row order,
denominators and the final `#` are preserved; only matched blank final marks are filled.
Conflicting marks, duplicate identities, incompatible maxima or graded students missing
from the template block the export and show an explanation. Unmatched roster students
retain their existing mark or blank and produce a warning. An export error leaves grading
results available. After a browser session ends, upload the template again to export a
saved run. See [course export rules](#course-scoresheet-export) for the full validation policy.

Frontend test sources remain in `app/frontend/test` and can be run from the IDE with
`javelit.jar` and the compiled backend on the classpath. They check frontend state,
report downloads, real saved-run course exports and performance charts. Development
launchers `test-frontend.bat` / `test-frontend.sh` run all three frontend suites.

### Frontend code responsibilities

The dashboard layout and browser session state stay in `app/frontend/App.java`.
Its nested `PerformanceDashboard` builds class summaries and the three charts, so Javelit
reloads the chart code together with the page. This avoids linking a new page to an old
dashboard class cached in the backend class loader. Both question charts share one set
of question summaries and the same percentage-bar options. Dashboard styles cover the
visible score cards and are kept in a readable CSS text block.
Classes under `app/backend/src/ui/javelit` separate the remaining responsibilities:

- `BackendRunner`: launch the compiled backend, wait, clean up interrupted processes and preview logs.
- `ReportFiles`: read the saved scores report and prepare bounded text previews.
- `ReportDownloads`: serve complete CSV files and similarity reports through local download links.
- `SavedRunCatalog`: find completed grading runs and their saved AI reports.
- `ScoreTable`: interpret score CSV schemas and render escaped marks tables.
- `CourseScoresheetExporter`: validate an uploaded template, call the existing exporter and clean temporary files.
- `FrontendSettings`: load and validate frontend runtime options from the shared properties file.

The existing `CsvCodec` handles CSV syntax. These services have no Javelit dependency and
are tested directly; `App` no longer contains duplicate export, discovery or score-formatting
implementations. Upload state belongs to Javelit's widgets rather than a second session cache.

The `ui.*` settings in `app/backend/config/app.properties` control frontend work directories,
auxiliary command timeouts and the initial plagiarism option. The frontend offers
`scores.csv` and `arrangement-report.csv` downloads from the selected saved run.
New runs use metadata-based storage versions 6 and 7 without generating `diagnostics.csv`,
`parts.csv` or `tests.csv`. Read-only compatibility with older saved runs is retained, so
existing grades, diagnostics and AI comparisons can still be reopened without regrading.
Backend diagnostics metadata and evidence still validate saved results and record grading failures.
Tester folder and suffix settings use the existing
`tester.folder` and `tester.suffix` keys. Settings are loaded at startup; restart the frontend
after changing them. Older configuration files retain the previous defaults. Invalid timeout,
and boolean settings fail with a configuration error. The JVM property
`autograder.config` can select another properties file.

This separates runtime configuration from implementation, following the
[external configuration guidance](https://reflectoring.io/externalize-configuration/).
Touched Java sources retain wildcard imports where appropriate, four-space indentation, descriptive names and
class/method documentation following the relevant
[Java code conventions](https://www.oracle.com/technetwork/java/codeconventions-150003.pdf).

Verification on Windows, 26 October 2026: all 41 backend suites and 107 frontend checks
passed. The optional `ui.javelit.BackendRunnerTest --long-run` check also completed a
125-second process through the unrestricted grading wait. This proves the process wait
exceeds the old cutoff; it is not a claim that a large real cohort was manually tested.
The HTTP checks include complete CSV downloads above 2 MiB, legacy section removal and
job-access restrictions. Evidence is under `output/final-readiness-2026-10-26/` and
`output/section-removal-2026-10-26/` (ignored local outputs).

### Clean submission and rehearsal

Build a release ZIP from the active source files after reviewing the presentation draft:

```powershell
python tools/package_submission.py --slides output/presentation/deliverables/presentation-draft.pptx --team GX-TY
python tools/verify_submission.py output/submission/Java-Auto-Grader-submission.zip
```

Replace `GX-TY` with your actual group/team identifier. Add `--replace` only when deliberately
rebuilding an existing ZIP. Python is a packaging tool; the released application needs only
JDK 21 or newer. The ZIP contains `src/backend`, `src/frontend`, empty `classes` and `media`
directories, `lib/javelit.jar`, configuration, sample resources and the presentation. It
excludes obsolete applications, backups, generated application binaries and local results.
Provided exercise `.class` dependencies remain included. Nothing is deleted from the development repository.

`verify_submission.py` extracts into a new directory, compiles every release Java source,
grades the seven local sample ZIPs, checks expected marks and five reports, and verifies the
input hashes are unchanged. It does not substitute for another teammate's installation or
a presentation rehearsal. Follow `SUBMISSION_README.txt` inside the ZIP for its paths.
Use [the presentation guide](docs/PRESENTATION_GUIDE.md) for the timed demonstration,
class map, library inventory, Q&A and the remaining manual checks. The deck remains a draft
until the team reviews its content, fills in presenters/team ID, and rehearses.

### Similarity reports

The frontend can also check the arranged submissions for similar Java code after grading.
This is a deterministic token comparison and needs no AI API key. Its HTML report contains
side-by-side matched regions; `pairs.csv` lists the compared pairs. Similarity is evidence
for instructor review, not a plagiarism verdict, and never changes marks.

The settings in `app/backend/config/app.properties` control the threshold (60% by default),
minimum student-authored token count (50), fingerprint size/window and starter-code folder.
Tester files and configured starter code are excluded. Reports are saved under
`output/plagiarism`, with a separate folder for each check.

## Grading rules

Each tester (`Q1aTester.java`) grades one sub-question (`Q1a`), and sub-questions add up to
their question (`Q1`). The maximum for a tester is read from its source (the sum of
`score += n`), so it is known even when a student's code does not compile.

| What happened                                     | Marks                                                       | Status                      |
| ------------------------------------------------- | ----------------------------------------------------------- | --------------------------- |
| Tester finished and printed its score             | that score, clamped to 0..max                               | Full marks / Partial / Zero |
| Score disagrees with the number of `Passed` lines | the printed score; flagged for review                       |                             |
| Timed out or crashed part-way                     | passed tests x (max / tests) with partial credit on, else 0 | Timed out / Runtime error   |
| Exited without printing a score (`System.exit`)   | as above                                                    | Runtime error               |
| Did not compile                                   | 0, first compiler error recorded                            | Compile error               |
| Question folder or source file missing            | 0                                                           | Missing                     |

Then question marks are multiplied by any configured weight, configured penalties for
submission problems are deducted, and the total never goes below 0. A student is flagged for
review when any sub-question was not graded normally, a score looked inconsistent, or the
arrangement step found a problem it could not fix.

## Analytics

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

`app/backend/config/app.properties` holds the arrangement settings plus:

```properties
# One folder per graded run; no student section assignments by default.
results.dir=output/results
# Credit passed tests when a tester times out or crashes.
grading.partial.credit=true
# Optional tester maximum, question weight and per-anomaly penalty:
# grading.max.Q1a=3
# grading.weight.Q3=2
# grading.penalty.MISSING_HEADER=0.5
# Timeout per tester, compile timeout, and parallel student count.
tester.timeout.seconds=3
compile.timeout.seconds=30
execution.threads=4
analytics.pass.percent=50
```

Compiler and tester execution run in child processes with timeouts. Their output is
captured up to 1,000,000 bytes per stdout/stderr stream. Excess output is drained and
discarded so the child can continue, and diagnostics explicitly record truncation.
Compile/runtime failures remain review diagnostics. This is process
isolation for grading, not an operating-system security sandbox.

Option 2: Download JAR directly
Open a terminal and download the Javelit JAR:

# Download Javelit JAR

curl -L -o javelit.jar https://repo1.maven.org/maven2/io/javelit/javelit/0.86.0/javelit-0.86.0-all.jar
Verify the installation by running:

java -jar javelit.jar --version

## Access control

The web dashboard always asks for a sign-in. A role
decides what someone may do, and their sections decide whose results it applies to:

| Role               | Sections                                        | May                                                                                                                  |
| ------------------ | ----------------------------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| Administrator      | all                                             | everything, plus user accounts and the audit log                                                                     |
| Professor          | their sections, or `*` for a course coordinator | results, analytics, test details, diagnostics with evidence, exports, grading runs                                   |
| Teaching assistant | only those assigned                             | results, analytics, test details and diagnostics (without evidence) for those sections, plus a marks export for them |
| Student            | none                                            | their own marks and test outcomes, and the class mean/median                                                         |

Students with an `Unassigned` section are visible only to all-sections staff, as are
batch-level diagnostics and failed-attempt reports. The server checks every request, so
hiding a button is never the only protection.

```properties
rbac.users.file=app/backend/config/users.csv       # accounts (PBKDF2 password hashes)
rbac.sections.file=app/backend/config/sections.csv # section,course,title
rbac.audit.file=output/audit/access-log.csv        # keep outside results.dir
rbac.session.minutes=60                            # idle minutes before signing out
web.host=127.0.0.1
web.port=8090
web.static.dir=app/web
web.demo.logins=true                               # LOCAL DEMO ONLY
web.demo.password=Grader!Demo442
```

- **Sections (legacy web dashboard)**: new grading runs leave student sections `Unassigned`.
  Older saved runs retain their original access scopes. The sample section catalogue and
  staff scopes are demonstration access-control settings, not student section assignments.
- **Accounts** live in `users.csv` (`username,name,role,sections,active,password_hash`, with
  sections separated by `;` or `*` for all). Administrators manage them from the dashboard's
  Admin page; edits are written atomically. To set a hash by hand, run
  `java -cp app/backend/classes auth.PasswordHasher` in a terminal and paste its output.
  The last active administrator cannot be deactivated or demoted, and nobody can deactivate themselves.
- **Sign-in**: passwords are PBKDF2-SHA256 hashes and are never logged. After 5 failed
  attempts within 15 minutes an account is locked for 5 minutes. Dashboard sessions use an
  `HttpOnly`, `SameSite=Strict` cookie plus a CSRF token, and end after the idle timeout.
  Role and section changes apply on the user's next request.
- **Audit log**: sign-ins, refusals, exports, grading jobs and account changes are appended to
  `rbac.audit.file`; administrators can read it on the dashboard.
- **Sample accounts**: the checked-in `users.csv` has one account per role (`admin`, `prof.lim`,
  `prof.tan`, `ta.g1`, `ta.g2` and two students), all with the sample password in
  `web.demo.password`. With `web.demo.logins=true` the sign-in page lists them as one-click
  buttons. **Before real use, set `web.demo.logins=false` and give every account its own password.**

## Controller lifecycle

`GradingPipeline` is the single controller. It validates the settings, tester selection,
marking scheme, input manifest and output paths before arranging students.
Folders may contain unsupported files: these become submission anomalies. A submissions
ZIP must contain student ZIPs; a single student's ZIP belongs in a submissions folder.
Ambiguous student identities, conflicting tester copies and overlapping input/output roots
fail preflight. Identical duplicate testers are reported and one copy is selected.

The stages are **Preparing → Arranging → Testing → Saving → Completed**, with **Cancelled**
or **Failed** as alternate terminal outcomes. Student compilation errors, missing sources,
timeouts and runtime errors do not abort the batch. Infrastructure errors include the stage
and original cause.

Each run copies its input manifest into a fresh `work.dir/run-*` folder and arranges into
`arranged.dir/run-*`. Successful workspaces remain available for inspection; remove old
run folders when no grading is active if disk space is needed. Cancellation/failure removes
only that run's private files after workers stop. If workers cannot stop within the cleanup
deadline, the run fails and retains their files for diagnosis instead of reporting completion.
Cancellation is accepted up to the saving boundary; saving then finishes as one operation.

The shared `report.file` setting is retained for legacy configuration compatibility. The
controller writes its arrangement report inside its own workspace and includes it in the
saved run. Relative paths still resolve from the project working directory. The CLI
uses the same config/override precedence, and post-run summaries use the run's settings snapshot.

## Saved runs

`output/results/<yyyyMMdd-HHmmss>/`

- `scores.csv`: the marks sheet, one row per student (sub-questions, question totals, penalty, total, %, flags)
- `raw/<user>/<part>.txt`: tester output kept for review
- `arrangement-report.csv`: arrangement diagnostics for that batch
- `diagnostics.txt`: readable summary, record details and links to evidence
- `diagnostics.properties`: structured diagnostic records, attempt/outcome/coverage and artifact checksums
- `evidence/<record>-<channel>.txt`: separate original captured compiler/tester streams and exception traces
- `run.properties`: run identity, storage version, per-part results and individual test outcomes

New runs are written to a private pending folder, then published with an atomic directory
move. Incomplete pending data is neither listed nor loadable as a run. Concurrent saves get
distinct IDs without replacing existing results. This requires a filesystem supporting
atomic moves within the results directory; failures report an error without exposing a
partially completed run. The `.publication.lock` file coordinates writers and should remain
in place. Saved history accepts complete metadata-based runs in storage versions 6 and 7.

Controller runs use storage version 7: diagnostics and evidence are validated before the
same atomic publication as marks. Missing or altered diagnostic artifacts invalidate that
bundle; they do not silently become an empty report. Earlier save overloads still create
version 6 runs. Part and test results are stored in run metadata; structured diagnostics are
stored in `diagnostics.properties`. New runs do not create `parts.csv`, `tests.csv` or `diagnostics.csv`.
CSV-based storage versions 1–5 and diagnostic schema 1 are no longer supported.
Version 6 runs without diagnostic capture say
**UNAVAILABLE**, since the missing original capture cannot be reconstructed honestly.

Text that looks like a spreadsheet formula is prefixed with `'` so opening the CSV in Excel
cannot run anything a student printed.

## Anomaly and error reports

Every attempt that enters `GradingPipeline.run` collects arrangement anomalies and fixes,
batch warnings, compiler and tester phase outcomes, exit codes, durations, captured stdout
and stderr, grading statuses, review flags and penalty reasons. Successful compilation
output is retained too. Reports are separate from the grading calculations; they preserve
existing marks and course-export behaviour. The arrangement CSV and grading raw output
remain available for compatibility.

**COMPLETE** means all evidence captured by the finished attempt is included. It does not
mean unlimited process output: each stream is bounded by the fixed 1,000,000-byte capture limit,
and truncation is explicit. Separate compiler/tester streams bypass the grading module's
64 KiB raw-output limit. Older/custom executors can supply aggregate results without phase
metadata; these records explicitly state that phase metadata is unavailable. Null metadata
means unknown or not applicable, never an invented successful exit or zero duration.
Exception traces are capped at 131,072 characters plus a truncation marker. Record totals
count observations; a compiler error and its grading review flag can describe the same cause.

Failed and cancelled attempts retain **PARTIAL** diagnostics after bounded worker shutdown
and cleanup are attempted. If workers cannot stop within the deadline, their workspace is
retained and the snapshot cannot include later output. Reports are saved under
`results.dir/.attempts/<unique-folder>/`, outside completed
run history, analytics and course export. If results storage was not safely validated, or
writing there fails, a private `autograder-attempt-*` directory in system temporary storage
is used and its location is printed. Copy fallback reports somewhere durable before system
temporary files are cleaned. If both destinations fail, the original grading error remains
primary and the reporting failure is displayed; no completed run is announced. Errors before
the controller starts, such as an unreadable config file or invalid CLI syntax, are displayed
by the interface and do not create an attempt report.

A successful saved bundle is frozen at publication. Any captured operational warning after
publication goes into a separate report under `.attempts`, with outcome **COMPLETED** and a
link to the saved run ID. This preserves the completed marks and their original evidence.

```powershell
# After compiling, inspect the latest completed run or select an ID from the runs command.
java -cp app/backend/classes ui.cli.GraderCli diagnostics
java -cp app/backend/classes ui.cli.GraderCli diagnostics --run <run-id>
# Use the exact archive username shown in the report, including any year prefix.
java -cp app/backend/classes ui.cli.GraderCli diagnostics --run <run-id> --student "2023-2024-example.student" --details
# Inspect the folder printed after a failed/cancelled attempt, even with an invalid config.
java -cp app/backend/classes ui.cli.GraderCli diagnostics --attempt "output/results/.attempts/<unique-folder>" --details
```

These Java commands also work on macOS/Linux. Replace placeholders with actual IDs or paths. `--attempt`
and `--run` are mutually exclusive. `--student`, `--details` and `--attempt` apply only to
`diagnostics`. Filters change the displayed records; summary totals still describe the whole
report. The analytics section filter does not restrict diagnostics. Menu option **10** opens
the saved report. None of these commands reruns student code or edits stored files.

## Course scoresheet export

`export` remains the detailed marks report. `export-scoresheet` fills the supplied course
template from an existing run without executing student code again. The same exporter is
available through menu option 9, the web
dashboard's **Course scoresheet** button, and the
[web frontend](#web-frontend). The web frontend automatically exports when a template is
uploaded before grading, and also supports exporting a selected saved run afterward.

```powershell
# Select a saved run from the IDs printed here.
java -cp app/backend/classes ui.cli.GraderCli runs
# Check the template and proposed changes without writing a file.
java -cp app/backend/classes ui.cli.GraderCli export-scoresheet output/course-marks.csv --template "path/to/IS442-ScoreSheet.csv" --run <run-id> --check
# Export once the preview has no blocking conflicts.
java -cp app/backend/classes ui.cli.GraderCli export-scoresheet output/course-marks.csv --template "path/to/IS442-ScoreSheet.csv" --run <run-id>
```

Replace `<run-id>` with an actual ID (omit `--run` to use the latest saved run).
The same Java commands work on macOS/Linux. Paths containing spaces must be
quoted. `scoresheet.template` in `app/backend/config/app.properties` provides an optional
template default; `--template` overrides it. Relative paths use the project working directory.
The template is only read when this export is requested. Keep the original template separately.

The supported header is exactly these eight columns, in this order:

```csv
OrgDefinedId,Username,Last Name,First Name,Email,Calculated Final Grade Numerator,Calculated Final Grade Denominator,End-of-Line Indicator
```

Identity cells, row order, denominator text and the final `#` are preserved. Only matched blank
numerators are filled, using the engine's final total including penalties. Output is UTF-8 CSV
with CRLF records. Quoting may change, but parsed cell text is preserved, including apostrophes
and formula-like text already present in the instructor's template. Unlike diagnostic reports,
this template export does not add spreadsheet formula guards to those existing cells.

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

All interfaces export the **entire selected run**, regardless of the analytics section filter.
CLI output identifies the run, template, matches, changes and warnings/conflicts. `--check`
checks content only: it does not test destination permissions or create output. Usage errors
exit 2; conflicts/file failures exit 1; a successful content check or write exits 0.
Existing destinations require `--overwrite` in the CLI or explicit replacement in the interactive menu.
That option replaces the output file, not conflicting marks in the template. Export never writes
into the configured results storage, the selected run folder, or the source template.
Replacement requires filesystem support for atomic moves; otherwise choose a new filename.

In the interactive menu, select the template and review the preview before choosing the output
path. The CLI can preview without writing by using `--check`.

In the web dashboard, open **Students** for the run and click **Course scoresheet**. It uses the
template named by `scoresheet.template` on the server (there is no upload) and is offered only
to administrators and professors covering every section, since the sheet spans the whole course.
The preview lists the marks to fill, warnings and conflicts; **Download CSV** appears only when
there are no conflicts and saves the filled copy through the browser. The server keeps no copy
and never changes the template, and downloads and blocked attempts are recorded in the audit log. The template is
read again for each preview and download, so edits to it apply when the preview is reopened.

Saved numerical inputs now retain full precision. If an older run's stored totals disagree
with totals reconstructed from rounded/edited inputs, loading reports the discrepancy instead
of exporting changed marks. Regrade from the original inputs; the lost precision cannot be
recovered from that historical file.

The repository's default submission directory also contains `T2.zip`. For a six-student course
template demonstration, select a folder containing only the corresponding six term-prefixed
student ZIPs. Additional unmatched results correctly block this export.

## Tests

Run `test-grading.bat` and `test-frontend.bat` on Windows, or `sh test-grading.sh` and
`sh test-frontend.sh` on macOS/Linux. These development launchers are excluded from the
submission package. The standalone test entry points can also run from the IDE with the
backend sources compiled. Existing grading tests cover tester parsing,
marking rules, analytics and real JVM execution (compile error, infinite loop, `System.exit`).
Additional suites cover saved-run precision/corruption, raw CSV syntax, template validation,
matching and eligibility, protected writes, six-student save/reopen/export consistency and CLI
behaviour. Controller suites cover preflight, input collisions, private workspaces, lifecycle,
active cancellation, real compiler/tester child processes, concurrent/failing publication,
launcher argument handling. A mixed batch (success, missing source,
compile error, timeout with partial credit) runs through grading, saving, reopening and course
export. Tests use synthetic identities and temporary files; no real roster is checked into
the new fixtures.

Diagnostic suites cover immutable records, compiler/tester evidence (including cancellation,
timeouts), UTF-8/CSV round trips, large separate streams, evidence corruption,
atomic bundle publication, failed/cancelled attempt storage and temporary fallback, listener
failures and CLI filtering. The mixed workflow deletes
scratch inputs before reopening diagnostics and verifies unchanged fresh/reopened course exports.
Both harnesses retain the platform's standard temporary directory for test fixtures.

Access-control and dashboard suites cover password hashing, lockout and session expiry, the
users/sections files (validation, edits and round trips), the role and section policy for
every permission, JSON encoding, and the web server over real HTTP: sign-in, cookies and CSRF,
Host/Origin checks, scoped responses for each role, answer-key hiding for students, grading
jobs, the course scoresheet preview and download (missing, malformed, clean and conflicting
templates), admin endpoints with last-admin protection, path traversal and the audit log.
Further suites cover the `serve` command and shared launch options.

Verification after the 2026-10-26 team integration: all **39 backend suites** and
**95 frontend checks** passed, including the new similarity checks, both saved CSV schemas
and Javelit selector refresh behavior. The seven-submission smoke run preserved the six
established sample totals and all 13 input/tester hashes. `T2.zip` was identified from its
header and retained separately with a duplicate-username review flag. Local AI previews
passed for class review, student feedback and test ideas; no live AI request was made.
Evidence is in `output/team-sync-2026-10-26/` (ignored generated files).

Verification after the 2026-10-23 team integration: all **38 backend suites** and
**75 frontend checks** passed after adapting the menu fixtures. The default-config
sample run saved all five CSV reports, retained compiler/runtime evidence and the six
course-sample totals (12, 10, 10, 0, 20 and 1 out of 20), and left all 13 input files unchanged.
The bundled additional `T2.zip` also received a result. The old Swing GUI and its two
GUI-only suites have been removed; the Javelit frontend and native web dashboard remain.

Verification on Windows (2026-10-15): **2,719 checks across 36 suites passed** (Java 27 JDK,
`--release 17`). The dashboard was also checked in a browser against the sample data: admin,
`ta.g1` and `chee.teo.2022` each saw only their scope, a grading job started from the dashboard
saved a run with 184 diagnostic records, and students received no expected/actual values. A
course scoresheet for that run was previewed and downloaded through the dashboard with an
eight-row sample template; a conflicting mark removed the download, and a professor or TA
limited to some sections got neither the button nor the endpoint.

Earlier verification on Windows (2026-10-14): **1,238 checks across 28 suites passed** with Java 17
source compatibility. The isolated six-student course regression preserved marks of
20, 12, 10, 10, 0 and 1 out of 20, saved 160 diagnostic records with 112 evidence files,
and preserved 441 input SHA256 hashes. Reopened course exports were byte-identical.
Shell script syntax was checked through WSL; Linux/macOS JVM execution remains a separate acceptance check. The diagnostics codec's native symlink case was unavailable
on this Windows account; the attempt-directory Windows junction regression did run and pass.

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
records, bounded compiler/tester evidence, atomic publication with grades, separate failed/cancelled
attempt reports and read-only CLI presentation. Existing scoring and course-template
rules remain unchanged. Review found and corrected attempt-directory aliases, listener polling
failures and damaged bundles being mistaken for legacy runs. Team members should review the
commits and include the prompts, adopted design choices, test evidence and remaining manual checks
in the presentation's AI Use appendix.

## AI use for access control and web dashboard

AI coding agents assisted with the design, code, tests and documentation of sign-in, roles and
section-scoped access (`auth`, `rbac`), the `serve` command and the web
dashboard (`ui.web`, `app/web`). Design decisions include a single server-side `AccessPolicy`
used by the dashboard, per-request user lookup so role changes apply at once, PBKDF2 hashes
with lockout, cookie sessions with CSRF tokens bound to loopback by default, scoped JSON views
that never send students the answer key, and one grading job at a time on its own thread.
Team members should review these decisions and add the prompts, verification and remaining
manual checks to the presentation's AI Use appendix.

## Layout

```
app/backend/src/
  model/        shared types (Submission, Anomaly, ExecutionResult)
  config/       AppConfig
  loader/       zip extraction
  validation/   arrangement, structure checks, header fixes
  compile/      tester discovery helpers
  execution/    TestExecutor + ProcessTestExecutor
  marking/      mark calculations and result storage
  analytics/    class analytics
  ai/           optional evidence-based assistance, provider boundary and separate report storage
  plagiarism/   token similarity, starter-code exclusion and side-by-side HTML reports
  grader/       GradingPipeline controller
  csv/          raw CSV syntax (marking adds its own spreadsheet guards)
  report/       arrangement report, run diagnostics and course scoresheet export
  auth/         password hashing, sessions, sign-in and lockout
  rbac/         roles, permissions, users, sections, access policy and audit log
  ui/cli/       command line
  ui/web/       web dashboard server and JSON API
app/web/        dashboard browser app (index.html, css/, js/) and API.md
app/backend/test/marking/GradingSelfTest.java
app/backend/config/app.properties, sections.csv, users.csv
data/           sample submissions and testers
output/         generated (git-ignored)
```
