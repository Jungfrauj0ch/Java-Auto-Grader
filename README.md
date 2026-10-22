# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It
unzips and tidies each submission, compiles and runs every tester with a time
limit, turns the results into marks, and reports class analytics. It runs from
the command line, a desktop GUI, or the Javelit web frontend.

The web frontend also includes an optional **AI Review Assistant** for student feedback,
class review and additional test ideas. It works from saved results, previews the evidence
before sending, and keeps AI reports separate from authoritative marks.
See [AI setup, usage and verification](docs/AI_ASSISTANCE.md).

## Modules

| #   | Module                                   | Owner        | Package(s)                         | State on this branch                                                |
| --- | ---------------------------------------- | ------------ | ---------------------------------- | ------------------------------------------------------------------- |
| 1   | Submission / ZIP processor               | Nhat Quang   | `loader`, `validation` (arranging) | from `feat/sm-testing`                                              |
| 2   | Validator + autocorrection               | Ashley       | `validation`                       | from `feat/sm-testing`                                              |
| 3   | Compiler + tester manager                | Swee Min     | `compile`                          | from `feat/sm-testing`                                              |
| 4   | Execution + timeout manager              | Eileen       | `execution`                        | `ProcessRunner` integrated through `TestExecutor`                   |
| 5   | **Grading engine + analytics**           | **Kellysia** | **`grading`, `analytics`**         | **complete, with self-test**                                        |
| 6   | Report + configuration + main controller | Tristan      | `report`, `config`, `pipeline`     | shared controller, saved diagnostics, atomic runs and course export |
| -   | User interfaces                          | -            | `ui.cli`, `ui.gui`, `ui.web`       | CLI, Swing GUI and local web dashboard over the pipeline            |
| -   | Access control                           | -            | `auth`, `rbac`                     | sign-in, roles, section scope and audit log (GUI and dashboard)     |

Shared data types live in `model`. `ExecutionResult` / `ExecutionStatus` are the
contract between execution (module 4) and grading (module 5).

```
student .zip files
  -> loader + validation   arrange into output/arranged/run-<unique>/<user>/Q1, Q2, ...   (modules 1, 2)
  -> execution             copy each question folder to scratch, javac, run tester with timeout   (3, 4)
  -> grading               parse tester output, apply marking rules, StudentResult per student      (5)
  -> analytics             class statistics, distribution, question difficulty                     (5)
  -> ResultStore           output/results/<run>/scores.csv, parts.csv, tests.csv, raw/              (5)
  -> CLI / GUI / web dashboard / CSV
```

## Running it

Needs a JDK 17 or newer (`javac` on the PATH). Run everything from the project folder.

|                              | Windows            | macOS / Linux       |
| ---------------------------- | ------------------ | ------------------- |
| Interactive menu             | `grade.bat`        | `./grade.sh`        |
| Grade everything             | `grade.bat run`    | `./grade.sh run`    |
| Batch compatibility launcher | `run.bat`          | `./run.sh`          |
| GUI                          | `grade-gui.bat`    | `./grade-gui.sh`    |
| Web dashboard                | `serve.bat`        | `./serve.sh`        |
| Self-test                    | `test-grading.bat` | `./test-grading.sh` |

Each script compiles first. `run.bat` / `run.sh` and the legacy `Main` class now grade a
complete batch through the same controller as the CLI and GUI. A single config path is
still accepted, for example `.\run.bat "path with spaces/app.properties"`. Modern options
also work: `.\run.bat --config custom.properties --submissions inputs --testers testers`.
The GUI and web dashboard launchers accept a config path or named options too.

### Command line

```
grade [command] [options]

  menu                 interactive menu (default)
  run                  arrange, compile, test and grade every submission, then show the summary
  report               class overview and score distribution for a saved run
  questions            per-question difficulty, discrimination and hardest test cases
  ranking              students ranked by total, with percentile and z-score
  student <username>   one student's marks, test by test (part of a name is enough)
  runs                 list saved runs
  diagnostics          inspect saved anomalies, errors and captured evidence
  export <file.csv>    write a run's marks sheet
  export-scoresheet <file.csv>  fill the course template from a saved run
  gui                  open the GUI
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

### GUI

- **Inputs**: submissions and testers can be typed, browsed, or dragged onto the window
  (a folder or `.zip`; anything named like "tester" goes to Testers; several student zips are gathered
  into one folder). The latest saved run opens automatically.
- **Grade submissions** runs in the background with a progress bar and **Cancel**.
- Config loading, saved-run loading and file exports also run in the background. Inputs
  are frozen during an operation. Cancel waits for active grading workers to stop; it
  becomes unavailable during saving. A failed or cancelled run leaves the previous
  displayed results available. Closing during work waits for cancellation or saving to finish.
- **Overview**: headline numbers, score histogram with a fitted normal curve and mean/median
  markers, key findings, section comparison.
- **Students**: sortable, searchable class list; select a student to see each sub-question,
  every test case (expected vs actual) and the raw tester output.
- **Questions**: difficulty and discrimination for each question and sub-question, a facility
  chart, and pass rates per test case.
- **Section** filter applies to all three tabs. **Export marks CSV** saves the marks sheet.
- **View diagnostics...** opens a read-only report for the selected saved run or the most
  recent exceptional attempt in this session. Filter by student, stage or automatic-fix
  status, then select a record to inspect its metadata and captured evidence.
- **Sign-in**: with `rbac.gui.login=true` the window opens only after a staff account signs in
  (students are turned away; they use the web dashboard). Buttons, sections, students and
  diagnostics are then limited by that account's role and sections, and the bar shows who is
  signed in with **Sign out** (and **Access...**, a read-only account list, for administrators).
  With `rbac.gui.login=false` the GUI opens straight away with full access, as before.

### Web dashboard

`serve.bat` / `./serve.sh` (or `grade serve`) starts a browser dashboard on this computer and
prints its address, normally `http://127.0.0.1:8090/`. Open it, sign in, and press Ctrl+C in the
terminal to stop it. `--port <n>` picks another port (`--port 0` takes any free one) and
`--config <file>` another config. Each person sees only what their role and sections allow:

- **Overview, Students, Questions**: the same analytics as the GUI, plus a student page with
  every test case; a section filter in the top ribbon applies to all of them. Students has
  **Export CSV** (the marks sheet for the sections shown) and, for staff covering every
  section, **Course scoresheet** (see [Course scoresheet export](#course-scoresheet-export)).
- **Runs**: choose which saved run the other pages show; professors and admins can start a
  grading job (the configured submissions and testers) and follow or cancel it.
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
java -jar javelit.jar run app/frontend/App.java
```

1. Upload the **Student Submissions** and **Tester Files** folders.
2. Click **Run Batch Grading**. The completed run automatically saves its CSV reports.
3. Under **CSV reports**, download the reports you need. No scoresheet upload is required.

| Download | Contents |
| --- | --- |
| `scores.csv` | Per-part and per-question marks, penalties, final totals, maximum marks and review flags |
| `diagnostics.csv` | Anomalies and errors across the grading run |
| `parts.csv` | Marks, status and remarks for each question part |
| `tests.csv` | Individual test outcomes with expected and actual output |
| `arrangement-report.csv` | Submission structure checks and automatic corrections |

The same downloads are available when selecting an existing **Saved grading run**. Files
are served as saved, with their original CSV formatting and formula guards. An unavailable
report is explained separately and does not hide other downloads. Older runs may not have
all supporting reports; missing files expected by a newer run are identified as missing.
The local frontend limits each report download to 2 MiB; a larger report remains available
in the saved run folder and is never silently truncated.

**Optional roster export:** open the collapsed **Optional: export using an existing course
scoresheet** section below the marks overview. Upload `IS442-ScoreSheet.csv` (one CSV, up
to 2 MiB), then click **Fill course scoresheet for selected run**. The template, validation
messages and **Download course-scoresheet.csv** link all stay inside this section. This
section starts collapsed and stays open through actions while a template is uploaded.
Filling a template does not execute student code again. If a template is uploaded before starting a new batch,
its completed copy is prepared automatically afterward in the same optional section.
Changing the run, replacing/removing the upload, clicking
**Clear scoresheet template**, or starting a new attempt clears the previous course download.

The original template and saved grading results remain unchanged. Identity cells, row order,
denominators and the final `#` are preserved; only matched blank final marks are filled.
Conflicting marks, duplicate identities, incompatible maxima or graded students missing
from the template block the export and show an explanation. Unmatched roster students
retain their existing mark or blank and produce a warning. An export error leaves grading
results available. After a browser session ends, upload the template again to export a
saved run. See [course export rules](#course-scoresheet-export) for the full validation policy.

Run `.\test-frontend.bat` (or `./test-frontend.sh`) to compile the backend and check the
frontend state helpers, generated report downloads, real saved-run course exports and
CSV download responses.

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
| Distribution                           | histogram of percentages with the counts a normal curve of the same mean/SD predicts      |
| Facility                               | mean mark / max mark (0-1, higher is easier): Easy >= 0.85, Moderate >= 0.6, Hard >= 0.35 |
| Discrimination                         | facility in the top 27% of the class minus the bottom 27% (>= 0.4 good, < 0 suspicious)   |
| Test-case pass rate                    | share of students whose code reached a test and passed it                                 |
| Rank, percentile, z-score              | per student; tied totals share a rank                                                     |
| Pass rate / at risk                    | at or above / below `analytics.pass.percent`                                              |

## Configuration

`app/backend/config/app.properties` holds the arrangement settings plus:

```properties
# One folder per graded run; optional username,section roster.
results.dir=output/results
roster.file=app/backend/config/roster.csv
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
execution.max.output.kb=512
# Optional exact-byte override of the legacy KB limit:
# tester.max.output.bytes=524288
# Tester JVM -Xmx limit:
tester.max.heap=256m
analytics.histogram.bins=10
analytics.pass.percent=50
```

The exact-byte output limit takes precedence when both keys are present. Compile and
tester execution run in child processes with timeouts and bounded output capture; heap
limits apply to the tester JVM. Truncation and compile/runtime failures remain review
diagnostics. This is process isolation for grading, not an operating-system security sandbox.

Option 2: Download JAR directly
Open a terminal and download the Javelit JAR:

# Download Javelit JAR

curl -L -o javelit.jar https://repo1.maven.org/maven2/io/javelit/javelit/0.86.0/javelit-0.86.0-all.jar
Verify the installation by running:

java -jar javelit.jar --version

## Access control

The web dashboard always asks for a sign-in; the GUI does when `rbac.gui.login=true`. A role
decides what someone may do, and their sections decide whose results it applies to:

| Role               | Sections                                        | May                                                                                                                  |
| ------------------ | ----------------------------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| Administrator      | all                                             | everything, plus user accounts and the audit log                                                                     |
| Professor          | their sections, or `*` for a course coordinator | results, analytics, test details, diagnostics with evidence, exports, grading runs                                   |
| Teaching assistant | only those assigned                             | results, analytics, test details and diagnostics (without evidence) for those sections, plus a marks export for them |
| Student            | none                                            | their own marks and test outcomes, and the class mean/median                                                         |

Students the roster leaves `Unassigned` are visible only to all-sections staff, as are
batch-level diagnostics and failed-attempt reports. The server checks every request, so
hiding a button is never the only protection.

```properties
rbac.users.file=app/backend/config/users.csv       # accounts (PBKDF2 password hashes)
rbac.sections.file=app/backend/config/sections.csv # section,course,title
rbac.audit.file=output/audit/access-log.csv        # keep outside results.dir
rbac.session.minutes=60                            # idle minutes before signing out
rbac.gui.login=true
web.host=127.0.0.1
web.port=8090
web.static.dir=app/web
web.demo.logins=true                               # LOCAL DEMO ONLY
web.demo.password=Grader!Demo442
```

- **Sections**: ids in `sections.csv` must match the section names in `roster.csv`. Each
  saved run keeps the section every student had when it was graded, so after changing the
  roster, grade again for the new sections to apply.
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
marking scheme, optional roster, input manifest and output paths before arranging students.
Folders may contain unsupported files: these become submission anomalies. A submissions
ZIP must contain student ZIPs; a single student's ZIP belongs in a submissions folder.
Ambiguous student identities, conflicting tester copies and overlapping input/output roots
fail preflight. Identical duplicate testers are reported and one copy is selected.

The stages are **Preparing → Arranging → Testing → Saving → Completed**, with **Cancelled**
or **Failed** as alternate terminal outcomes. Student compilation errors, missing sources,
timeouts and runtime errors do not abort the batch. Infrastructure errors include the stage
and original cause. Missing optional rosters retain the existing `Unassigned` behaviour.

Each run copies its input manifest into a fresh `work.dir/run-*` folder and arranges into
`arranged.dir/run-*`. Successful workspaces remain available for inspection; remove old
run folders when no grading is active if disk space is needed. Cancellation/failure removes
only that run's private files after workers stop. If workers cannot stop within the cleanup
deadline, the run fails and retains their files for diagnosis instead of reporting completion.
Cancellation is accepted up to the saving boundary; saving then finishes as one operation.

The shared `report.file` setting is retained for legacy configuration compatibility. The
controller writes its arrangement report inside its own workspace and includes it in the
saved run. Relative paths still resolve from the project working directory. CLI and GUI
use the same config/override precedence, and post-run summaries use the run's settings snapshot.

## Saved runs

`output/results/<yyyyMMdd-HHmmss>/`

- `scores.csv`: the marks sheet, one row per student (sub-questions, question totals, penalty, total, %, flags)
- `parts.csv`: one row per student per sub-question (status, marks, remarks)
- `tests.csv`: one row per test case (outcome, expected, actual)
- `raw/<user>/<part>.txt`: tester output kept for review
- `arrangement-report.csv`: arrangement diagnostics for that batch
- `diagnostics.csv`: structured records across arrangement, compilation, execution and grading
- `diagnostics.txt`: readable summary, record details and links to evidence
- `diagnostics.properties`: diagnostic schema, attempt/outcome/coverage and artifact checksums
- `evidence/<record>-<channel>.txt`: separate original captured compiler/tester streams and exception traces
- `run.properties`: run identity and completed storage version

New runs are written to a private pending folder, then published with an atomic directory
move. Incomplete pending data is neither listed nor loadable as a run. Concurrent saves get
distinct IDs without replacing existing results. This requires a filesystem supporting
atomic moves within the results directory; failures report an error without exposing a
partially completed run. The `.publication.lock` file coordinates writers and should remain
in place. Valid legacy runs remain readable.

Controller runs use storage version 3: diagnostics and evidence are validated before the
same atomic publication as marks. Missing or altered diagnostic artifacts invalidate that
bundle; they do not silently become an empty report. Earlier save overloads still create
version 2 runs. Valid version 2 and older runs remain readable, but their diagnostics say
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
mean unlimited process output: each stream is bounded by the configured capture limit,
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
# Inspect the latest completed run, or select an ID shown by .\grade.bat runs.
.\grade.bat diagnostics
.\grade.bat diagnostics --run <run-id>
# Use the exact archive username shown in the report, including any year prefix.
.\grade.bat diagnostics --run <run-id> --student "2023-2024-example.student" --details
# Inspect the folder printed after a failed/cancelled attempt, even with an invalid config.
.\grade.bat diagnostics --attempt "output/results/.attempts/<unique-folder>" --details
```

Use `./grade.sh` on macOS/Linux. Replace placeholders with actual IDs or paths. `--attempt`
and `--run` are mutually exclusive. `--student`, `--details` and `--attempt` apply only to
`diagnostics`. Filters change the displayed records; summary totals still describe the whole
report. The analytics section filter does not restrict diagnostics. Menu option **11** opens
the saved report. None of these commands reruns student code or edits stored files.

## Course scoresheet export

`export` remains the detailed marks report. `export-scoresheet` fills the supplied course
template from an existing run without executing student code again. The same exporter is
available through the GUI's **Export course scoresheet...** action, menu option 10, the web
dashboard's **Course scoresheet** button, and the
[web frontend](#web-frontend). The web frontend automatically exports when a template is
uploaded before grading, and also supports exporting a selected saved run afterward.

```powershell
# Select a saved run from the IDs printed here.
.\grade.bat runs
# Check the template and proposed changes without writing a file.
.\grade.bat export-scoresheet output/course-marks.csv --template "path/to/IS442-ScoreSheet.csv" --run <run-id> --check
# Export once the preview has no blocking conflicts.
.\grade.bat export-scoresheet output/course-marks.csv --template "path/to/IS442-ScoreSheet.csv" --run <run-id>
```

Replace `<run-id>` with an actual ID (omit `--run` to use the latest saved run).
On macOS/Linux use `./grade.sh` with the same arguments. Paths containing spaces must be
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
Existing destinations require `--overwrite` in the CLI or explicit replacement in the GUI/menu.
That option replaces the output file, not conflicting marks in the template. Export never writes
into the configured results storage, the selected run folder, or the source template.
Replacement requires filesystem support for atomic moves; otherwise choose a new filename.

In the GUI, select the template and click **Preview**, review the changes and warnings, then
**Save as...**. File operations run in the background. Changing the template path invalidates
the preview. A preview captures the loaded run and template values; click Preview again after
editing the template file externally if you want those changes included.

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

`test-grading.bat` / `./test-grading.sh` compiles `app/backend/src` with `app/backend/test` and
runs each test entry point, stopping on failure. Existing grading tests cover tester parsing,
marking rules, analytics and real JVM execution (compile error, infinite loop, `System.exit`).
Additional suites cover saved-run precision/corruption, raw CSV syntax, template validation,
matching and eligibility, protected writes, six-student save/reopen/export consistency and CLI
behaviour. Controller suites cover preflight, input collisions, private workspaces, lifecycle,
active cancellation, real compiler/tester child processes, concurrent/failing publication,
launcher arguments and CLI-to-GUI option forwarding. A mixed batch (success, missing source,
compile error, timeout with partial credit) runs through grading, saving, reopening and course
export. Tests use synthetic identities and temporary files; no real roster is checked into
the new fixtures.

Diagnostic suites cover immutable records, compiler/tester evidence (including cancellation,
timeouts and output limits), UTF-8/CSV round trips, large separate streams, evidence corruption,
atomic bundle publication, failed/cancelled attempt storage and temporary fallback, listener
failures, CLI filtering and the GUI's headless presentation model. The mixed workflow deletes
scratch inputs before reopening diagnostics and verifies unchanged fresh/reopened course exports.
Both harnesses retain the platform's standard temporary directory for test fixtures.

Access-control and dashboard suites cover password hashing, lockout and session expiry, the
users/sections files (validation, edits and round trips), the role and section policy for
every permission, JSON encoding, and the web server over real HTTP: sign-in, cookies and CSRF,
Host/Origin checks, scoped responses for each role, answer-key hiding for students, grading
jobs, the course scoresheet preview and download (missing, malformed, clean and conflicting
templates), admin endpoints with last-admin protection, path traversal and the audit log.
Further suites cover the `serve` command and the GUI's role rules headlessly.

Verification on Windows (2026-10-15): **2,719 checks across 36 suites passed** (Java 27 JDK,
`--release 17`). The dashboard was also checked in a browser against the sample data: admin,
`ta.g1` and `chee.teo.2022` each saw only their scope, a grading job started from the dashboard
saved a run with 184 diagnostic records, and students received no expected/actual values. A
course scoresheet for that run was previewed and downloaded through the dashboard with an
eight-row sample template; a conflicting mark removed the download, and a professor or TA
limited to some sections got neither the button nor the endpoint.
The GUI sign-in dialog remains a manual desktop check.

Earlier verification on Windows (2026-10-14): **1,238 checks across 28 suites passed** with Java 17
source compatibility. The isolated six-student course regression preserved marks of
20, 12, 10, 10, 0 and 1 out of 20, saved 160 diagnostic records with 112 evidence files,
and preserved 441 input SHA256 hashes. Reopened course exports were byte-identical.
Shell script syntax was checked through WSL; interactive GUI and Linux/macOS JVM execution
remain separate acceptance checks. The diagnostics codec's native symlink case was unavailable
on this Windows account; the attempt-directory Windows junction regression did run and pass.

Manual GUI acceptance: open a saved run, export a valid template, preview a conflicting mark,
cancel both choosers, refuse/accept file replacement, try an unwritable or protected destination,
and confirm the UI remains responsive and usable after errors. Automated checks do not prove
interactive chooser behaviour or acceptance by the university's LMS; test the generated file
through the instructor's import workflow separately.

Controller GUI acceptance: launch with config/submissions/testers/results overrides; verify
they appear and the requested saved run/section loads. Start a batch and verify browse/drop
controls are disabled while progress remains responsive. Cancel during testing, wait for
cleanup, and start another batch. Confirm previous results survive a cancelled or failed run.
During saving, verify Cancel is disabled. Repeat closing the window during testing and saving.
These interactive behaviours require a desktop check; headless tests cover the shared
controller and option contract. The shell launchers should also be run with a Linux/macOS JDK.

Diagnostic GUI acceptance: open a newly saved run and inspect compiler stderr, timeout output,
automatic fixes and the student/stage/resolution filters. Open a legacy run and confirm coverage
is unavailable. Cancel a batch or use invalid settings, then view its partial report while the
previous grades remain selected. Check that report loading stays responsive and corrupt evidence
shows an error. These window interactions remain manual acceptance checks.
Sort the record table, apply filters and confirm the selected row's details still match.
Close during report loading and confirm the window waits for the operation to finish.

## AI use for course scoresheet export

OpenAI Codex assisted with this feature's design, code, tests and documentation. Major prompts
asked it to plan course-format export in small/medium commits, preserve existing grading/storage
behaviour, and then implement the approved sequence. The resulting design separates raw CSV
handling, template validation, immutable reconciliation previews and file writing; both UIs
consume the same exporter. Saved numeric precision was corrected to keep reopened exports
consistent. Substantive methods carry AI-assistance comments. Team members should review these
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
attempt reports and shared read-only CLI/GUI presentation. Existing scoring and course-template
rules remain unchanged. Review found and corrected attempt-directory aliases, listener polling
failures and damaged bundles being mistaken for legacy runs. Team members should review the
commits and include the prompts, adopted design choices, test evidence and remaining manual checks
in the presentation's AI Use appendix.

## AI use for access control and web dashboard

AI coding agents assisted with the design, code, tests and documentation of sign-in, roles and
section-scoped access (`auth`, `rbac`), the GUI sign-in, the `serve` command and the web
dashboard (`ui.web`, `app/web`). Design decisions include a single server-side `AccessPolicy`
used by both interfaces, per-request user lookup so role changes apply at once, PBKDF2 hashes
with lockout, cookie sessions with CSRF tokens bound to loopback by default, scoped JSON views
that never send students the answer key, and one grading job at a time on its own thread.
Team members should review these decisions and add the prompts, verification and remaining
manual checks (the GUI sign-in dialog) to the presentation's AI Use appendix.

## Layout

```
app/backend/src/
  model/        shared types (Submission, Anomaly, ExecutionResult)
  config/       AppConfig
  loader/       zip extraction
  validation/   arrangement, structure checks, header fixes
  compile/      tester discovery helpers and the original runner
  execution/    TestExecutor + ProcessTestExecutor
  grading/      grading engine and result storage
  analytics/    class analytics
  ai/           optional evidence-based assistance, provider boundary and separate report storage
  pipeline/     GradingPipeline controller
  csv/          raw CSV syntax (grading adds its own spreadsheet guards)
  report/       arrangement report, run diagnostics and course scoresheet export
  auth/         password hashing, sessions, sign-in and lockout
  rbac/         roles, permissions, users, sections, access policy and audit log
  ui/cli/       command line
  ui/gui/       Swing GUI
  ui/web/       web dashboard server and JSON API
app/web/        dashboard browser app (index.html, css/, js/) and API.md
app/backend/test/grading/GradingSelfTest.java
app/backend/config/app.properties, roster.csv, sections.csv, users.csv
data/           sample submissions and testers
output/         generated (git-ignored)
```
