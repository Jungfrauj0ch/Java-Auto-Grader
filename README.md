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

Open the local URL printed by Javelit. In the browser:

1. Upload the folder containing the student submissions.
2. Upload the folder containing the tester source files.
3. Click **Run Batch Grading**.
4. Review the results and click **Download scores.csv**.

The CSV begins with `OrgDefinedId`, `Username`, `Last Name`, `First Name`, `Email`,
`Calculated Final Grade Numerator`, and `Calculated Final Grade Denominator`.
The numerator is the earned mark after penalties; the denominator is the maximum mark.
Question and part marks, section, and review details follow these columns.
Names and emails are read from `Name:` and `Email ID:` (or `Email:`) comments in the
submitted Java files, before missing headers are filled in. Email IDs are completed with the
configured `email.domain`, replacing any domain in the header. Missing names are derived from the submission username and placed
in `Last Name`. Missing emails use the username, without a term prefix, plus `email.domain`.
For example, `2023-2024-jing.lim.2021` gives `jing lim` and `jing.lim.2021@computing.smu.edu.sg`.
Exported usernames use the account name with a leading `#`: `2023-2024-chee.teo.2022.zip`
becomes `#chee.teo.2022`. The upload's academic-year prefix is removed before grading.
`OrgDefinedId` is an application-generated UUID based on the account name. It stays the same
across runs and academic-year prefixes; it is not a school-issued ID.
Sections use `Unassigned`, as section details are not supplied.
The complete `Name:` value goes into `First Name`; `Last Name` stays blank for names from source comments.
The results appear in a native Javelit table with question totals and review details.
The table shows about three rows at a time; scroll down inside it to see the remaining students.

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
finishes, including failed runs. Working copies and arranged submissions also
live inside that temporary run folder and are removed by the same cleanup.

## Plagiarism check

With **Check for plagiarism** turned on (the default), the web interface runs
`plagiarism.PlagiarismJob` after grading, before the arranged submissions are
deleted. It compares every pair of students for each question:

- Code is tokenized with identifiers, literals, comments and layout ignored, so
  renaming variables or rewording comments does not hide copying.
- Runs of tokens are hashed and sampled with winnowing (the algorithm behind MOSS).
  Starter code in `plagiarism.template.dir` is ignored.
- Similarity is the share of the smaller answer found in the other. Pairs at or
  above `plagiarism.threshold` are listed under **Plagiarism Check**.

**Open the full plagiarism report** shows every listed pair, with a side-by-side
page per pair that highlights the matching blocks. Reports are kept in
`plagiarism.dir` (default `output/plagiarism/<timestamp>/`), with a `pairs.csv`
next to the pages. A high score is a reason to look, not proof of copying.

## Configuration

Edit `app/backend/config/app.properties` to change the grading settings.

| Setting | Purpose |
| --- | --- |
| `tester.suffix` | Filename suffix used to identify tester source files |
| `tester.timeout.seconds` | Maximum execution time for one tester |
| `compile.timeout.seconds` | Maximum compilation time |
| `tester.max.output.bytes` | Maximum captured bytes per output stream |
| `execution.threads` | Number of students graded concurrently |
| `work.dir` | Default backend work root; uploaded runs use temporary storage |
| `arranged.dir` | Default arranged-copy root; uploaded runs use temporary storage |
| `email.domain` | Domain for exported email addresses, such as `computing.smu.edu.sg` (leading `@` is optional) |
| `grading.partial.credit` | Whether completed passing tests can earn marks after a timeout or crash |
| `plagiarism.threshold` | Similarity percentage at which a pair of students is flagged |
| `plagiarism.template.dir` | Starter code to ignore in the plagiarism check (`none` to turn off) |
| `plagiarism.dir` | Where plagiarism reports are kept |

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
| `compile` | Swee Min | Tester-folder discovery |
| `execution` | Eileen | Compiler/tester processes, timeouts, and output collection |
| `grading`, `analytics` | Kellysia | Marking rules, result storage, and class statistics |
| `grader`, `config`, `report` | Tristan | Upload job, pipeline, settings, and reports |
| `plagiarism` | Eileen | Code-similarity check and side-by-side HTML report |
| `model`, `csv` | Shared | Submission/execution data and CSV handling |

## Project structure

```text
app/
  frontend/App.java       Javelit web interface
  backend/
    src/                  Backend Java source
    config/               Grading properties
    classes/              Generated backend classes
data/                     Sample submissions and testers
output/                   Generated workspaces and grading results
javelit.jar               Web framework runtime
compile.bat / compile.sh  Compile the backend
run.bat / run.sh          Start Javelit
```

The backend uses Java standard APIs. The web interface uses the open-source
[Javelit](https://github.com/javelit/javelit) framework.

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
