# Java Auto-Grader

A Javelit web application for grading a batch of student Java submissions.
Upload the student submissions and tester folders, run grading, and download
the resulting scores as CSV.

## Start the application

Use JDK 21 or newer, with both `java` and `javac` available on PATH.
Keep `javelit.jar` in the project root and run the scripts from this folder.

| Action | Windows | macOS / Linux |
| --- | --- | --- |
| Start the web interface | `.\run.bat` | `sh ./run.sh` |
| Compile the backend | `.\compile.bat` | `sh ./compile.sh` |
| Run backend tests | `.\test-grading.bat` | `sh ./test-grading.sh` |

Open the local URL printed by Javelit. In the browser:

1. Upload the folder containing the student submissions.
2. Upload the folder containing the tester source files.
3. Click **Run Batch Grading**.
4. Review the results and click **Download scores.csv**.

Tester files must end with the configured suffix, normally `Tester.java`,
for example `Q1aTester.java`. Selecting a folder with no matching tester
source files shows **Upload the correct tester folders**.

## Grading workflow

The web interface saves uploaded files into a temporary folder and starts
`grader.UploadedGradingJob` in a separate JVM. This internal entry point passes
the uploaded paths directly to `GradingPipeline`.

The backend:

1. Validates the input folders and archives.
2. Extracts submissions and arranges their question folders.
3. Reports structural problems and corrects supported mistakes.
4. Compiles each tester against the relevant student sources.
5. Runs testers with configured time limits and captured-output limits.
6. Calculates question marks, totals, and review flags.
7. Writes the grading results for the web interface to read.

The web interface holds the displayed scores and downloadable CSV in memory.
Uploaded files, temporary results, and the job log are deleted after the run
finishes, including failed runs. Backend working and arranged folders use the
configured locations under `output/`.

## Configuration

Edit `app/backend/config/app.properties` to change the grading settings.

| Setting | Purpose |
| --- | --- |
| `tester.suffix` | Filename suffix used to identify tester source files |
| `tester.timeout.seconds` | Maximum execution time for one tester |
| `compile.timeout.seconds` | Maximum compilation time |
| `tester.max.output.bytes` | Maximum captured bytes per output stream |
| `execution.threads` | Number of students graded concurrently |
| `work.dir` | Backend working-directory root |
| `arranged.dir` | Root for arranged student copies |
| `roster.file` | Optional CSV mapping usernames to tutorial sections |
| `grading.partial.credit` | Whether completed passing tests can earn marks after a timeout or crash |

Maximum marks are read from tester source files when possible. Optional
`grading.max.<part>`, `grading.weight.<question>`, and
`grading.penalty.<anomaly>` settings control mark overrides, question weights,
and deductions.

For each uploaded suite, the backend derives the expected question files from
its testers. The properties file must still contain valid `questions` and
`question.<name>` defaults.

## Modules

| Module | Owner | Purpose |
| --- | --- | --- |
| `loader` | Nhat Quang | ZIP extraction |
| `validation` | Ashley | Folder arrangement, structure checks, and header fixes |
| `compile` | Swee Min | Tester-folder discovery and the original tester runner |
| `execution` | Eileen | Compiler/tester processes, timeouts, and output collection |
| `grading`, `analytics` | Kellysia | Marking rules, result storage, and class statistics |
| `grader`, `config`, `report` | Tristan | Upload job, pipeline, settings, and reports |
| `model`, `csv` | Shared | Submission/execution data and CSV handling |

## Project structure

```text
app/
  frontend/App.java       Javelit web interface
  backend/
    src/                  Backend Java source
    test/                 Backend tests
    config/               Properties and roster files
    classes/              Generated backend classes
data/                     Sample submissions and testers
output/                   Generated workspaces and test classes
javelit.jar               Web framework runtime
compile.bat / compile.sh  Compile the backend
run.bat / run.sh          Start Javelit
```

The backend uses Java standard APIs. The web interface uses the open-source
[Javelit](https://github.com/javelit/javelit) framework.

## Tests

The test scripts compile backend sources and tests, then run each test program.
They cover grading rules, input validation, process timeouts, cancellation,
saved results, CSV syntax, diagnostics, and course scoresheet exports.
`UploadedGradingJobTest` checks the process used by the web interface,
including paths containing spaces and invalid tester inputs.

## AI use for course scoresheet export

OpenAI Codex assisted with this feature's design, code, tests and documentation. Major prompts
asked it to plan course-format export in small/medium commits, preserve existing grading/storage
behaviour, and then implement the approved sequence. The resulting design separates raw CSV
handling, template validation, immutable reconciliation previews and file writing; the grading pipeline and export API
share the same result models. Saved numeric precision was corrected to keep reopened exports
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
attempt reports and saved diagnostic reports. Existing scoring and course-template
rules remain unchanged. Review found and corrected attempt-directory aliases, listener polling
failures and damaged bundles being mistaken for legacy runs. Team members should review the
commits and include the prompts, adopted design choices, test evidence and remaining manual checks
in the presentation's AI Use appendix.
