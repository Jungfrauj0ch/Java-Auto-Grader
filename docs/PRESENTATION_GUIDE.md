# Presentation and rehearsal guide

Use the Javelit application as the main demonstration. The aim is to explain a reliable grading workflow that every member can trace, not to demonstrate every historical interface in the repository. This guide is a rehearsal plan, not a record of a completed team rehearsal or instructor acceptance.

The draft deck is `output/presentation/deliverables/presentation-draft.pptx`. Add your actual group identifier and presenters, then rename the submission copy to `GX-TY.pptx` using the real values. Keep the editable draft for the teammate completing the dashboard.

The reproducible authoring source is `docs/presentation/build-deck.mjs`. It uses the Codex bundled `@oai/artifact-tool` and Presentations validators; these are authoring tools, not application dependencies. Run it from the repository root with the bundled Node executable after setting `RUNTIME_NODE_MODULES`, `RUNTIME_PYTHON`, and `PRESENTATION_SKILL_DIR` to their installed paths. Set `PRESENTATION_OUTPUT_DIR` to a fresh directory under `output` for each rebuild: the finalizer intentionally refuses to overwrite a final deck. The script creates slide PNGs, an editable PPTX and a private validation receipt. The existing PPTX can also be edited directly in PowerPoint without these authoring tools.

## Twelve minute run sheet

| Time | Topic | Evidence to show | Speaker |
| --- | --- | --- | --- |
| 0:00-0:40 | Problem and scope | Batch inputs, deterministic grades, saved reports | Confirm with team |
| 0:40-2:10 | Architecture | Pipeline diagram; explain each boundary in plain language | Confirm with team |
| 2:10-3:40 | OOP and one submission | TestExecutor interface, ExecutionResult, StudentResult | Confirm with team |
| 3:40-7:40 | Live Javelit demonstration | One batch, performance dashboard, marks, anomaly details, downloads, reopen run | Confirm with team |
| 7:40-9:10 | Algorithms and tradeoffs | Marking rules and similarity review | Confirm with team |
| 9:10-10:10 | Libraries and optional AI | Direct dependencies; AI does not award grades | Confirm with team |
| 10:10-12:00 | Reliability and limitations | Test evidence, clean extraction, honest limitations | Confirm with team |
| After presentation | Five minutes of Q&A | Code pointers below | Every member |

Use one laptop and one browser. Keep a previously completed run ready as a clearly labelled fallback. Do not present that fallback as a newly completed live run. The appendix is for Q&A, not part of the timed presentation.

## Class responsibility map

| Responsibility | Main code | How to explain it |
| --- | --- | --- |
| User interaction | `app/frontend/App.java` | Remembers the selected uploads/run and renders results. It does not decide marks. |
| Frontend process handling | `ui.javelit.BackendRunner` | Starts the compiled backend, waits for grading without an arbitrary batch deadline, and shows a bounded log preview while retaining the complete log. |
| Upload preparation | `ui.javelit.UploadPreparer` | Inspects nested ZIP files through the ZIP filesystem, validates upload paths and prepares one run's inputs. |
| Report configuration | `ui.javelit.ReportSettings` | Holds validated preview, upload and download limits loaded from the external properties file. |
| Report discovery and previews | `ui.javelit.ReportFiles` | Finds the saved reports, prepares bounded previews, and omits legacy section columns without rewriting the original files. |
| Report downloads | `ui.javelit.ReportDownloads` | Streams complete CSV files through the existing local download server; preview limits do not truncate downloads. |
| Main controller | `grader.GradingPipeline` | Orders preparation, arrangement, execution, grading and saving. |
| Input preparation | `grader.PreparedInputs`, `grader.RunWorkspace` | Checks configuration and creates private working copies, preserving original submissions. |
| Arrangement | `validation.ArrangementPipeline`, `loader.ZipExtractor` | Finds files, repairs supported structural mistakes and records anomalies. |
| Execution contract | `execution.TestExecutor` | Describes how one tester is executed; a substitute can be supplied in tests. |
| Compilation | `compile.TesterCompiler` | Compiles each prepared tester and its student dependencies with a separate process timeout. |
| Real execution | `execution.ProcessTestExecutor`, `execution.ProcessRunner` | Prepares isolated tester folders, runs Java, captures output and enforces process limits. |
| Marking | `marking.GradingEngine`, `marking.MarkingScheme` | Turns execution evidence into part/question/student marks and review flags. |
| Saved results | `marking.ResultStore` | Writes a complete run into a staging folder, then publishes it; reloads without regrading. |
| Diagnostics | `report.diagnostics` | Retains failures, anomalies and relevant evidence, including failed attempts. |
| Analytics | `analytics.Statistics`, `App.PerformanceDashboard` | Computes the displayed summary and charts from marks already awarded. |
| Performance dashboard | `App.PerformanceDashboard` (nested in `App.java`) | Summarises a saved run into score cards and three class-level charts; it never regrades. |
| Similarity review | `plagiarism.SimilarityChecker`, `Fingerprinter` | Compares student-authored token fingerprints; requires human review. |
| Optional AI | `ai.AiReviewService`, `ai.AiProvider` | Sends previewed evidence after an explicit action, validates advice and stores it separately. |

`GradingPipeline` saves results through `ResultStore` and calls testers through the `TestExecutor` interface. `AiReviewService` accepts an `AiProvider`, which lets tests supply a local provider. These are examples of abstraction and polymorphism with a concrete purpose. The current pipeline constructs its real executor internally; it does not expose executor or storage injection.

Encapsulation: execution details belong to the executor, marking rules to the engine, and persistence to the store. Composition: the controller collaborates with these objects. Polymorphism: the same `TestExecutor`/`AiProvider` calls can invoke different implementations. The project primarily uses composition and interfaces; do not invent an inheritance hierarchy for the presentation.

## Handoff to the dashboard teammate

The Javelit layout remains in `App.java`: the upload columns, grading action, saved-run selector, scores overview, optional template export, similarity display and AI controls. The teammate can continue changing the layout and rendering methods there, while backend helpers handle grading, saved files and process execution.

Keep process launching in `BackendRunner`, upload inspection and file preparation in `UploadPreparer`, report preview rules in `ReportFiles`, and local download serving in `ReportDownloads`. The relevant App fields are `BACKEND` and `DOWNLOADS`; the report helpers receive the configured limits from `FrontendSettings.reports()`. Use a report's `available()` to decide whether it can be downloaded and `previewAvailable()` to decide whether it can be displayed. A large report can be available for download even when its preview is omitted.

Start with `run.bat` or `run.sh`. These compile the backend/helpers and supply Javelit's additional classpath through `-cp`, plus `-Dautograder.classes` for subprocesses. Running the Java source directly without that classpath will not find the extracted helpers. The launchers use `app/backend/classes` in the working repository and `classes` in the release layout. Restart through the launcher after editing helper source so the compiled helper classes are refreshed. Each backend task runs as its own job through `BackendRunner`: `grader.UploadedGradingJob` for grading, `plagiarism.PlagiarismJob` for similarity, `ai.AiReviewJob` for AI review and `report.scoresheet.ScoresheetJob` for the optional template export. The command-line interface and the separate web dashboard were removed so that this app is the only interface.

The long-batch and clean-release checks are separate from the layout handoff. Record their final results when they finish; do not mark the manual rehearsal items complete from a source review.

## Trace one submission

1. Javelit collects a submission archive and tester files. Inputs are copied into a run folder.
2. The controller prepares the marking scheme and discovers required parts from testers.
3. Arrangement records problems such as a missing source or incorrect directory name. Supported corrections affect working copies.
4. For each part, the executor compiles and runs the tester in a child process. It returns an `ExecutionResult`, including status and captured evidence.
5. `GradingEngine` converts each result into a `PartResult`, groups parts into `QuestionResult`, and produces `StudentResult`.
6. `ResultStore` publishes scores, part/test details and diagnostics together. Javelit reads those files for display and download.

For a simple explanation, use a synthetic three-test part worth three marks: if one test passes before an infinite loop, partial credit can award one mark when enabled. State that this is an illustration of the configured fallback rule. Normal completed testers use their reported score, with bounds and consistency checks. Do not claim the fallback reconstructs arbitrary nonuniform test weights.

## Code walkthrough for the presentation

Start with this explanation: "We copy and arrange each submission, compile and run the course testers against it, turn the captured results into marks, and save the results for later review."

Open these methods in order:

| Method | What to explain |
| --- | --- |
| `BackendRunner.grade` | Starts the grading backend as a separate Java process. `waitForCompletion` follows progress while it runs. |
| `GradingPipeline.runBatch` | Shows the main stages: prepare inputs, arrange submissions, grade students, save results. |
| `GradingPipeline.gradeStudent` | Runs one student's testers in order and passes their results to the marking engine. Different students can run in parallel. |
| `ProcessTestExecutor.executeWithAnswers` | Checks required sources, creates a temporary folder, compiles the tester, runs it, and cleans up. |
| `GradingEngine.gradePart` | Handles missing files and compilation failures, then applies the printed-score or partial-credit rule. |
| `QuestionResult.awarded`, `StudentResult.total` | Adds part marks with the question weight, then adds question marks and subtracts penalties. |
| `ResultStore.save` | Publishes a complete saved run. Reloading a saved run does not run student code again. |

For the data objects, `TesterInfo` describes a tester before execution; `model.ExecutionResult` records what happened during execution; `TestCaseResult` describes an individual test; and `StudentResult` holds the student's final marks. Java records keep these values together, while the service classes perform the work.

The mark calculation is:

```text
question marks = sum of part marks × question weight
student marks = max(0, sum of question marks − penalties)
percentage    = student marks ÷ maximum available marks × 100
```

Question and student totals are rounded to two decimal places. If the maximum is zero, the percentage is zero.

`DiagnosticsIO` saves supporting evidence, such as compiler errors and tester output. Its checksum and file checks detect missing or changed evidence when a saved report is reopened. It does not award marks. Timeouts, cancellation and cleanup keep a failed tester or stopped batch from leaving grading processes running.

For the smaller algorithms, follow the named steps rather than tracing deeply nested blocks:

- `Fingerprinter.winnow` calculates hashes and selects a minimum for each window. `rightmostMinimum` handles the selection; `kgramHashes` builds the first hash and then slides forward one token at a time.
- `TesterOutputParser.readReportedScore` reads the final score. The main loop reads each test, and `readVerdict` handles its pass/fail result. Each recognised line finishes its branch immediately.
- `ResultStore.writeRunMetadata` writes the run identity, part records, test records and diagnostics through separate helpers. Publication still happens only after those files are complete.

## Algorithms and alternatives

| Decision | Current implementation | Tradeoff to explain |
| --- | --- | --- |
| Batch execution | A bounded worker pool; each student runs its testers in order | Faster than one student at a time, but adds concurrency and resource coordination |
| Mark calculation | Tester score when completed; defined partial-credit fallback for interrupted runs | Predictable and inspectable, but depends on the supported tester-output conventions |
| File matching | Structure/name checks and configured expected files | Understandable rules; ambiguous ownership or malformed inputs need review |
| Similarity | Tokenization, rolling hashes and winnowing, with starter fingerprints excluded | More resilient to superficial formatting than raw text comparison; short/common code and collisions still need human review |
| Pair score | Shared hashes divided by the smaller fingerprint set; Jaccard also recorded | Containment catches copied subsets, while Jaccard measures overlap relative to the union |
| Result storage | CSV files and atomic folder publication | Easy to inspect/share without a database; not a multi-user transaction server |

These are implementation tradeoffs, not claims that the team benchmarked every alternative. Only describe an alternative as experimentally evaluated when a teammate can show its experiment.

## Libraries and services

| Item | Version or boundary | Use and reason |
| --- | --- | --- |
| Javelit | 0.86.0 in the bundled `lib/javelit.jar` | Java-authored browser UI; avoids maintaining a separate JavaScript framework for the main presentation flow |
| Tablesaw Core | 0.44.4, bundled inside Javelit | Native table objects for the similarity report display; reused rather than adding another table library |
| Java standard library | Backend targets Java 17; Javelit launcher requires JDK 21+ | File/ZIP I/O, collections, processes, concurrency, local HTTP and remote HTTP requests |
| Groq API | Optional external service, not an imported SDK | Provides advisory review of previewed grading evidence; deterministic grading works without it |

The embedded Maven dependency inventory for the supplied Javelit JAR is in `JAVELIT_DEPENDENCIES.txt`. It records metadata actually present in the JAR, not a complete license audit. Keep the bundled notices/licenses. Do not claim the team selected every transitive dependency independently. Project build scripts do not require a separate third-party backend library.

## Demonstration checklist

- [ ] Assign each presentation segment and a backup presenter.
- [ ] Use the agreed JDK and the documented primary launcher.
- [ ] Start from the exact extracted release ZIP in a new directory with spaces in its name.
- [ ] Verify `classes` is empty before compiling the release and populated afterward.
- [ ] Launch the Javelit page without a stack trace; verify both upload widgets accept the intended folders.
- [ ] Grade the six supplied student ZIPs with the supplied testers. Keep any additional test ZIP separate so the demonstrated cohort is intentional.
- [ ] Compare each final total with the team's recorded expected results; inspect review flags rather than silently dismissing them.
- [ ] Show a missing file or compiler error and an infinite loop. Other submissions must still complete.
- [ ] Download scores and diagnostics; open them and check student identities, marks and quoted/multiline text.
- [ ] Reopen a saved run; show that marks do not need to be recalculated.
- [ ] Show optional similarity output and explain that a high score is a review signal, not a finding of misconduct.
- [ ] If demonstrating AI, preview the evidence and complete a real request beforehand. If unavailable, show preview/history explicitly and state what is being shown.
- [ ] Verify the optional features failing does not lose the completed deterministic grades.
- [ ] Run the long-batch check and download a report larger than 2 MiB before promising large-cohort support.
- [ ] Have another teammate repeat the clean extraction and launch without help.
- [ ] Rehearse within 10-15 minutes with smooth handoffs and no laptop switching.

Record date, machine/JDK, exact ZIP checksum, presenter and outcome when checking an item. Automated test logs alone do not complete the manual items above. Windows verification does not establish macOS/Linux runtime behaviour.

## Q&A practice

Each member should answer these with a short explanation and then point to the relevant class:

1. Why does one compiler error not stop the class? The executor reports a result status, and the engine awards the defined mark while the batch continues.
2. Why run students in child processes? An infinite loop can be stopped independently; output and exit status can be captured. This is not an operating-system security sandbox.
3. What happens if saving fails? A failed or partial staging folder must not appear as a completed run; the controller retains diagnostic evidence where possible.
4. Does AI change grades? No. Marks come from the deterministic tester/engine pipeline; AI advice is separate and requires review.
5. How does a changed tester affect marks? The marking scheme is derived from supported tester source/output rules and can use configured overrides.
6. Why do we use an interface here? Show the real executor or provider and the test substitute, rather than giving only a textbook definition.
7. Where are time limits and paths configured? Start at `app.properties`/`AppConfig`; distinguish a per-process limit from a whole-batch deadline.
8. What does a similarity percentage prove? Only overlap under this algorithm. Common approaches and starter code can affect comparisons, so a person reviews the matched regions.
9. How are missing section assignments handled? No demo section membership is assumed or included in generated scoresheets.
10. Which identity fields are verified? Read the current `StudentDetails` behaviour; do not describe an application-generated ID as a school-issued ID.

## AI use appendix

OpenAI Codex assisted with planning, implementation, tests and documentation. The team remains responsible for the submitted code. Include the following prompt topics and adopted decisions, using the chat/commit history for exact wording when necessary:

| Prompt topic | Adopted decision |
| --- | --- |
| Plan course-format export in small/medium commits | Separate CSV parsing, template validation, reconciliation and writing |
| Complete and consolidate the main controller | One pipeline joining the team's modules, with execution/storage boundaries |
| Save a complete anomaly/error report with every run | Structured diagnostics published with grades; failed attempts recorded separately |
| Add useful AI features and integrate the frontend | Preview evidence, request explicit generation, validate/store advice separately from marks |
| Make generated CSV the main workflow | No required template upload; existing-template filling stays optional |
| Remove assumed sections | Remove demo mappings and omit section columns while retaining old-run compatibility |
| Keep the project understandable and presentation-ready | Small process/download helpers, one primary launch path, release and rehearsal checks |

Credit classmates' work by the team's actual contribution agreement. Do not assign another member's code to yourself. Update the appendix if modules are removed from the final release.

## Source pointers

- Assignment brief: `CS102-Project-Auto Grading System.pdf`, pages 1-3 and 5-7 (provided outside the repository).
- `README.md`: architecture, grading rules, tests and AI-use disclosures.
- `docs/AI_ASSISTANCE.md`: evidence boundaries, provider behaviour and AI-use appendix.
- `app/backend/src/grader/GradingPipeline.java`, `execution/TestExecutor.java`, `marking/GradingEngine.java`, `marking/ResultStore.java`.
- `app/backend/src/plagiarism/SimilarityChecker.java`, `Fingerprinter.java`, `SourceLoader.java`.

No live API inference, team rehearsal or cross-platform acceptance is certified by this guide.
