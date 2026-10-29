# Project readiness review - 22 October 2026

Historical snapshot: the alternative launch scripts mentioned below were removed on
30 October 2026. The current UI uses the compile and run scripts; the development
test launchers remain available separately.

This review compares the local combined branch with the original CS102 project brief,
its rubric, the team's brainstorming document, and GitHub's current branches and PRs.
It records remaining work; it does not claim instructor acceptance or a predicted mark.

## Local integration

Branch: `codex/team-integration-2026-10-22`, based on `codex/ai-assistance` at `7342260`.
The integration is local. No GitHub branch was pushed and no PR was merged remotely.

| Source | Included work |
| --- | --- |
| `origin/main` at `8096f00` | Already included before this update |
| `origin/feat/grading-engine` at `b9ab1dd`, [PR #5](https://github.com/Jungfrauj0ch/Java-Auto-Grader-OOP/pull/5) | Authentication, roles, section scopes, native web dashboard, GUI sign-in, serve command and tests |
| `origin/feat/sm-frontend-main` at `7b98256` | Newer validation, tester parsing, tester-derived question configuration and execution changes |
| `origin/fix/questions-config-note` at `f378158`, [PR #4](https://github.com/Jungfrauj0ch/Java-Auto-Grader-OOP/pull/4) | Corrupt ZIP detection, configurable arrangement test and associated merge history |
| Earlier arrangement, validator, timeout, testing, controller, report and scoresheet branches | Already included through the above histories |

PRs #4 and #5 were open with no submitted reviews when inspected. PR #7 was merged into
`fix/questions-config-note`, not directly into `main`; looking only at `main` would miss it.
The old `feat/sm-frontend` branch was not merged: its remaining history includes obsolete
deletions and generated artifacts. Its useful frontend work is already superseded by the
newer frontend branch and the retained AI/CSV implementation.

Merge resolutions retained AI commands, the generated-CSV-first Javelit workflow, optional
collapsed course export, interruption cleanup, unsupported-input diagnostics and all test
entry points. Sample testers remain in `data/Tester-Files`, matching the default config;
upstream file moves to `data/Tester/use` were not imported. Existing generated `App.class`
local changes were preserved separately from integration commits.

The newer execution branch removes `tester.max.heap` and the child JVM `-Xmx` option.
Timeouts and bounded output remain. Do not describe this merged version as enforcing a
configured tester heap limit or as an operating-system sandbox.

## Verification on the combined code

- `test-grading.bat`: all **40 suites passed**, including arrangement, execution,
  controller, report/export, AI, authentication, role policy, real HTTP and GUI view-model tests.
- `test-frontend.bat`: **75 checks passed** (43 state/report checks and 32 scoresheet checks).
- A fresh CLI run graded the six supplied ZIPs and saved scores, parts, tests, diagnostics,
  arrangement reports and captured evidence. Final marks out of 20 were:
  chee 12, david 10, fen 10, jing 0, ping 20 and xing 1.
- The optional course-template export succeeded against that fresh saved run.
- A separate real HTTP probe reproduced the section-isolation defect below.

Local evidence is under `output/requirements-audit/`, including `test-grading.log`,
`sample-grading.log`, `sample-results/20261022-182722/`, `course-export.log`, and
`JobScopeProbe.java`. These are ignored execution artifacts, not portable test fixtures.

Limits: no new integrated browser walkthrough or interactive Swing sign-in check was done
in this review; no Linux/macOS execution or live AI inference was performed. A Windows
symlink check reported unavailable. Passing automated tests does not close these gaps.

## Rubric and core coverage

The brief gives tentative component marks of **Code 7, Application 16, Presentation 7**;
the project is 30% of the final grade. The stated deadline is **11 November, 11:59 PM**.
Presentation/demo is 10-15 minutes plus 5 minutes of Q&A. See brief pages 1-3 and 6-7.

Core requirements already have implementations: batch processing; structure, filename and
required-file validation; anomaly reporting and common corrections; compile/run timeout
handling; question/student marks; saved CSVs; modular Java classes; and external config.
The CLI and Swing UI share the controller. Detailed reports, analytics, edge-case handling,
saved-run history and optional AI already provide bonus material.

For Person 6, reports, configuration and controller integration are implemented. Historical
trend comparison across runs is still an enhancement from the brainstorming document;
saved runs alone do not implement comparison. Plagiarism detection and automatic executable
tester generation are optional bonus examples, not missing mandatory features. AI test
ideas currently produce advice rather than an automatically validated tester suite.

## Prioritized remaining work

### 1. Close the grading-job section-isolation defect

Every professor can access the global job endpoints through `RUN_GRADING`.
`ui/web/JobEndpoints.java` returns job events without section filtering, while
`ui/web/GradingJobs.java` includes usernames and awarded marks in those events.

The isolated HTTP probe confirmed: a G2-only professor gets 403 for a G1 student's result
and 200 for their own G2 student, but also gets 200 for another professor's job events,
including `probe.g1 3/4`. Review job listing, viewing, starting and cancellation together.
Either restrict whole-class jobs to users covering the full run or scope the jobs and
events to the permitted cohort. Add an HTTP regression test for a section-limited professor.

### 2. Choose and complete one primary frontend journey

| Capability | Javelit (`app/frontend/App.java`) | Native dashboard (`serve.bat`, port 8090) |
| --- | --- | --- |
| Submission/tester upload | Yes | Uses configured filesystem inputs |
| Five generated CSV downloads | Yes | Marks CSV and course-template export |
| Optional template export | Uploaded template, collapsed section | Configured template and preview |
| AI preview/review/history | Yes | No AI endpoints or views |
| Role-based access and section scope | No | Yes, subject to the job-event defect above |
| Live grading job status/cancellation | No equivalent job interface | Yes |

A console, GUI or web app is sufficient under the brief. The team need not maintain three
equally complete products, but the interface presented should offer a coherent grading and
reporting journey. Preserve the approved generated-CSV default and optional uploader.

### 3. Remove the Javelit large-cohort cutoff

`App.runBackend()` imposes a fixed 120-second deadline for the whole grading process.
The timeout path forcibly stops the backend and descendants, bypassing graceful controller
cancellation. A legitimate cohort may take longer even when each tester obeys its limit.
Its compile step also uses an unbounded wait, and grading progress is shown after completion.

Prefer the shared asynchronous job/progress/cancellation service. Otherwise externalize an
appropriate overall deadline and preserve the controller's cancellation/report lifecycle.
Prove the behavior with a cohort that takes longer than two minutes, plus cancellation.
Also decide whether to restore a configurable tester memory cap removed upstream.

### 4. Prepare and verify the actual submission package

The brief requires source, README and `GX-TY.pptx` or PDF, with compile/run scripts and
`src`, empty `classes`, `media` and `lib` directories; Maven's standard layout is allowed.
Current `compile.sh` builds `app/backend/src` into `app/backend/classes`. The added root
`src/grader` tree is a separate arrangement-only implementation, not the complete grader.

Choose one compliant release layout/build, identify the authoritative entry point, and
exclude stale build output and unnecessary backups. Do not delete provided `.class` files
that are intentional dependencies of sample student exercises. Archive or remove obsolete
application implementations only after confirming their purpose. Test the exact ZIP from a
clean extraction using the documented commands and the intended JDK.

### 5. Assemble assessed presentation and team evidence

No tracked presentation deck or UML diagram was found. They may exist outside this repo.
Collect architecture/OOP explanation, meaningful class relationships, the library inventory
and selection rationale, algorithm alternatives/tradeoffs, a reliable demo and Q&A ownership.
Include the required AI Use appendix with tools and major architectural prompts; existing
README and `docs/AI_ASSISTANCE.md` already supply material to review and adapt.

Rehearse the 10-15 minute demonstration on one setup. Each member must explain the shared
pipeline and their own code. Presentation is 7 marks, so this is worth prioritizing over new
bonus features. The brief also warns of usability/input-validation and compile/run penalties.

### 6. Finish acceptance, targeted cleanup and output-format confirmation

- Run the chosen UI end to end on the merged version: six samples, corrupt ZIP, missing
  source/folder, compiler failure, infinite loop, rerun, cancellation and CSV downloads.
- Exercise admin/professor/TA/student boundaries in the browser and GUI sign-in interactively.
- Refactor by responsibility where worthwhile: Javelit's large `App` currently combines UI,
  uploads, subprocess launching, export state and download serving. Avoid a broad rewrite.
- The brief's core CSV clause mentions the provided format; the later anomaly-report note
  permits a freely chosen format. The user clarified template filling is unnecessary.
  Keep automatic generation primary and confirm the final required columns with the team:
  detailed `scores.csv` and the eight-column course roster are different schemas. This is
  an acceptance detail, not a reason to require uploads again or invent roster identity data.
- If demonstrating real AI quality, perform and review an authorized live-provider example.
  Fake-provider tests and local previews establish integration, not advice quality. Grading
  remains usable without AI or an API key.

## Sources

- `CS102-Project-Auto Grading System.pdf`, pages 1-3 (rubric/deliverables), 5-6
  (functional/design/UI requirements and bonuses), 6-7 (detailed rubric bands).
- `Java project documentation.pdf`, pages 1-4 (ownership, enhancement ideas and team plan).
- Fresh GitHub branch refs and PR metadata on 22 October 2026, repository code and the
  execution evidence listed above. PR-authored test claims were not substituted for local results.
