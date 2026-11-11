# AI Review Assistant

The Javelit frontend offers two instructor tools on a completed grading run:

| Tool | What it does | Evidence used |
| --- | --- | --- |
| Student feedback | Describes supported code strengths and useful improvements for one question, alongside recorded outcomes | Selected student's complete available Java files and test results for the selected question; optional question requirements |
| Class review | Suggests teaching or review checks alongside locally calculated observations | Locally calculated class/part/test aggregates and diagnostic code counts |

Test ideas is no longer offered for new requests. Previously saved reports remain readable.

Student feedback and class review focus on failed or incomplete parts and tests. The prompt
asks for a specific behaviour to inspect and a concrete comparison or trace, rather than
generic instructions to rerun tests or recheck full marks. Related failures should be grouped;
four suggestions is a maximum, not a target.

For new reports, Java drops suggestions that cite only passing results, totals or diagnostic
notices. Each retained suggestion must cite a failed/incomplete part or test, or, for student
feedback, a source file supporting descriptive feedback. A source-grounded strength or useful
improvement can be discussed even when all tests pass. All recorded facts, including successes and notices, remain available. This check controls the cited evidence;
it cannot prove that the model's free-text advice is specific or correct.

The AI-written advice is an **unreviewed draft**. It cannot change marks, run diagnostics or course
scoresheet exports. Proposed changes are not executed or credited as test coverage.
A timeout or failed test alone cannot establish a specific
source-code defect. Feedback is useful for triage; check it against the original question,
source and saved diagnostic evidence before sharing it.

New reports pair **Recorded observations (Java)** with **Feedback (AI)** for student feedback
or **Suggested check (AI)** for class review in
readable cards. Java formats the saved counts and statuses. The complete fact summary is
included in the text export, which starts with **Observed results — calculated locally**.
Java also
supplies the summary, check titles and fixed limitations. The model selects evidence
IDs and writes descriptive feedback or suggested actions;
it cannot rewrite the factual sections. This format
uses the same validated data in the frontend, download and saved history. Free-text suggestions still need
instructor review: the structure does not prove that every proposed action is appropriate.

New student reports have no numerical AI ratings. They describe visible strengths and
useful improvements for a timed introductory Java coding test: correctness, problem-solving
approach, Java usage and relevant efficiency. Readability advice must explain a specific
difficulty in following the solution's logic. The prompt avoids cosmetic preferences,
requests for comments/documentation and future-maintainer or production advice unless the
assessment requires them. Required algorithms, collections and starter code are respected;
optional optimizations are not treated as missing requirements.
They do not measure the student's overall ability or award partial marks. With no source,
feedback is limited to recorded results; without question requirements, the model should
not invent them. Historical v7–v10 reports retain their original ratings and text exports.

For student feedback, a single standalone `// Do not modify the following code(s)` comment
marks a declared boundary: earlier lines are the review range; the marker and later lines
are context only. The request includes the complete file. Java includes both line ranges
and an authorship note so the AI can use supplied examples without judging their repeated
test setup as student code. A missing or repeated marker leaves the boundary unknown.
This simple convention does not verify authorship or parse Java methods; instructors should
check the ranges. A file whose declared review range is empty cannot support source-only feedback.

The prompt asks for improvements only when useful, preserves required input types and
behaviour, and labels refactoring as optional. A sound implementation can receive positive
feedback with no suggested changes. A student review with no retained suggestions displays
**No supported changes suggested for the reviewed code**, with a reminder that this is not
proof of correctness. This also covers suggestions discarded for unsuitable citations.
These instructions reduce unsupported advice; they cannot guarantee its accuracy.

## Start and use the frontend

Use a JDK 21 or newer for the bundled Javelit 0.86.0 frontend; the backend remains compatible
with Java 17. Run from the repository root:

```powershell
.\run.bat
```

Open the local URL printed by Javelit, then:

1. Use **Run grading** to grade uploaded submissions/testers, or open **Past gradings**
   and choose an existing **Saved grading run**.
2. Open the **AI review** tab and select **Class review** or **Student feedback**.
   Student feedback requires selecting one exact username and one **Question to review** from that student's saved results.
3. Expand **Assessment context (optional)** to enter the selected question's actual requirements and learning goals.
   This helps the advice respect the question's required behaviour. Limit: 6,000 characters.
4. Read the short notice above **Generate AI report**. Class review sends aggregate results
   and context. Student feedback sends the selected question's complete available Java files,
   results and context. Generation uses your Groq account's quota.
5. Click **Generate AI report**. The backend prepares fresh input and makes one request to Groq.
   A successful response appears
   in **Review report** as readable cards, with one `ai-review.txt` download. The complete
   recorded results, limitations and technical details have their own collapsible sections.
   On failure, read the visible reason and next step. Expand **Technical details (for troubleshooting)**
   when more detail is needed.
6. To reopen a report, expand **Saved AI reports**, choose its date, review type and model,
   then click **Open saved report**. It replaces the open report and makes no AI request.
   Historical reports retain their original text exports and label model-written explanations
   as **AI interpretation**, not Java-calculated observations.

**Clear review** clears the open report and error. It does
not cancel an in-flight provider request. Report cards use escaped plain text; model output
cannot introduce HTML into the page. Opening a report verifies its saved files and provenance
before displaying it or offering a download.

Student reports, downloads and history labels state the selected question. They do not
assess the whole submission. Review another question by selecting it and clicking
**Generate AI report** again.

### Compile selected feedback for email

In **Past gradings**, select a grading run and expand **Prepare feedback email**:

1. Choose **Select student**. Only students with saved feedback notes are listed.
2. Expand the dated reports and tick the individual notes to include. You can combine
   feedback across several reports for the same student in this run.
3. Click **Compile selected feedback**. The message contains question/part labels and
   selected AI advice only; recorded observations, evidence IDs and source code are excluded.
   Labels come from saved evidence. If the evidence does not identify a specific part,
   the question or **General feedback** is used instead.
4. Review/edit **To**, **Subject** and **Email message**. The initial address comes from
   saved grading details and may be derived from the submission name; confirm it is correct.
5. Click **Open email draft**, then review and send from your configured email app.
   If no app opens or a long message is incomplete, copy the message or use
   **Download feedback-email.txt**.

Changing the selected notes requires compiling again. Recompiling creates a fresh draft
and replaces edits to the previous draft. Selections and draft edits are temporary browser-session
state; the original saved reports and marks are unchanged. This feature makes no new AI request,
needs no email credentials and does not send mail itself.

Changing the run, mode, student, question or context clears the open report and error.
Each Generate action reads the current evidence and configuration, validates the input,
requests a report and saves the validated response in one backend operation. Reports
remain instructor drafts after reopening.

Saved runs from `results.dir` and `output/ui-runs/run-*/results` appear in the run selector.
The frontend is a local instructor tool, with no new authentication or role system.
Browser session state holds uploads/selections independently; saved-run history on the
same server is shared. Do not expose this local application publicly.

## Configure generation

Generation uses **Groq only**. Select the model with `ai.model`; the example below uses
`openai/gpt-oss-120b`. `AiSettings` falls back to `openai/gpt-oss-20b` when `ai.model` is
absent. Check `ai.model` in the configuration before generating. The report records the model used. The
`openai/` prefix identifies the model's author; requests and API usage go through Groq.
No OpenAI API key, account or API billing is needed.
See the [professor evaluation walkthrough](GROQ_EVALUATION.md) for project/key setup and
one fixed sample exercise. No account credentials are included in the project.

Set `GROQ_API_KEY` in the environment of the process launching Javelit (`run.bat` or
`run.sh`), then restart that process. Already running terminals and Java processes retain their inherited
environment; stop an old grader instance before launching again. Do not put a key in Java code, `app.properties`, an upload or the
assessment context. The UI never requests a browser-side key.

In PowerShell, this prompts without echoing or putting the key literal in shell history:

```powershell
$aiCredential = Read-Host "Groq evaluation API key" -AsSecureString
$env:GROQ_API_KEY = [System.Net.NetworkCredential]::new("", $aiCredential).Password
Remove-Variable aiCredential
.\run.bat
# When finished with this shell session:
Remove-Item Env:GROQ_API_KEY
```

API usage may incur charges. Clicking Generate starts a provider request after input validation. There is no automatic call
during grading, no automatic retry, and no hidden fallback that labels canned output as AI.
An API account with access to the configured model is required for real generation.
Groq offers a free tier with limits; the application cannot guarantee a particular account's
eligibility, remaining quota or future pricing. Check the project's organisation tier before
testing. Create the key through [Groq Console](https://console.groq.com/keys).
The UI launcher (`run.bat` or `run.sh`) compiles first.

Example Groq settings in `app/backend/config/app.properties`:

```properties
ai.api.key.env=GROQ_API_KEY
ai.model=openai/gpt-oss-120b
ai.timeout.seconds=90
ai.max.output.tokens=3000
ai.max.input.characters=48000
```

`ai.api.key.env` names a variable; it is not the credential. Groq uses the Chat Completions
API with a strict JSON schema and no tools or
streaming. The selected model supports structured outputs; see
[Groq's supported models and schema documentation](https://console.groq.com/docs/structured-outputs).
The output budget includes reasoning tokens for reasoning models. A response that ends
before completion is rejected rather than saved as finished feedback. The smaller Groq
input/output defaults reduce request size; they do not guarantee fitting a free-tier quota.

Allowed timeout: 5–180 seconds; output budget: 512–16,000 tokens; input task data:
4,000–64,000 characters. The HTTP response is capped at 256 KiB while it arrives. These
AI settings are read only for AI operations, so misconfiguration cannot stop normal grading.

There is no provider selector or fallback to another service. Each generation reads
the configuration again, so the next Generate action uses the current `ai.model`.
Restart after changing the process environment. After a backend-only rebuild with
`compile.bat`, the next Generate action uses the new code because Javelit launches a backend JVM
for each operation; frontend code changes may require restarting the app. Consult Groq's data settings before sending real
assessment data; the application does not
promise zero provider-side retention.

Older configuration files that explicitly select another provider or the old OpenAI key
variable are rejected with a migration message. Use the five Groq settings above. This
prevents an old credential from being silently sent to a different service.

For an optional comparison, set `ai.model=qwen/qwen3.8-27b`, keep the same saved run,
task, context and budgets, then generate another report and check its model label. Groq lists Qwen
as a **preview model** with strict JSON-schema support; availability and project permissions
must be checked in the evaluation account. Its published free limits match both GPT-OSS
models: 30 requests/minute, 1,000 requests/day, 8,000 tokens/minute and 200,000 tokens/day
(checked 2026-10-26). This does not establish better report quality or account entitlement.
The production GPT-OSS models are a more stable lifecycle choice for a fixed marking
walkthrough; use the exact model the team has actually evaluated. Sources:
[models](https://console.groq.com/docs/models),
[structured outputs](https://console.groq.com/docs/structured-outputs),
[rate limits](https://console.groq.com/docs/rate-limits).

Qwen requests use `reasoning_effort=none` to reserve the completion budget for the JSON
answer, with `reasoning_format=hidden` for a JSON-compatible response. Hiding reasoning
alone does not disable its token use. Both GPT-OSS models retain `reasoning_effort=low`
and omit `reasoning_format`, which they do not support. Other models receive neither
option. The backend status line shows the reasoning setting and output limit. The optional
CLI preview hash includes the reasoning setting. See [Groq's reasoning guidance](https://console.groq.com/docs/reasoning).
This is a comparison of these application settings, not equal reasoning effort across models.
If a request is rejected, the application shows the HTTP status plus recognised error
type/code/parameter labels when available. It never displays the provider's raw message
or failed generation, which may repeat credentials or assessment data. An HTTP 400 alone
does not identify the cause. A subsequent Qwen `json_validate_failed` error mentioned
`max_completion_tokens`, suggesting budget pressure without proving the cause. That
prompted disabling Qwen reasoning while retaining the 3,000-token limit and strict schema.
The user's saved Qwen report on 2026-10-29 confirms generation succeeded with this setting;
it does not establish reliable or accurate advice. Failures do not increase the budget,
retry automatically or save incomplete reports.

`AI report validation failed` means a completed response did not pass the application's
report checks; it is different from an HTTP 429 rate/quota error. Technical details identify
the rule, such as an unknown or repeated evidence ID, more than four suggestions, or advice
over 2,000 characters. These are fixed application messages; rejected response text is not
displayed or saved. Click **Generate AI report** once more. If it fails again, share
that technical message. The validation error alone is not a reason to change the API key
or increase the token budget.

## What is sent

The backend prepares task data containing the selected mode, optional
assessment context, and structured evidence records with IDs such as `E0001`. The report
instructions and a JSON schema listing the permitted evidence IDs accompany it. Schema
descriptions also state the existing text and list limits, which Java still checks locally.
Local run IDs, selected usernames, roster,
section membership, raw stdout/stderr and filesystem locations are excluded
as metadata.

Student feedback includes complete Java files from the selected student's retained
arranged folder, identified by that run's saved diagnostics. It never searches the latest
run or the original submissions folder. Only Java files directly under the selected student's
selected question folder are considered; tester files and symbolic links are excluded. If that
retained folder is unavailable, ordinary test feedback still works and the report notes that
source code was unavailable.

There is no 4,000-character excerpt limit or eight-file selection. Each included file is
read completely, including supplied example code inside it. Identity headers are redacted;
the model is told to treat supplied starter/test code as context, not student-authored design.
The request records filenames and line ranges. Retained files may include automatic repairs
and may have changed since grading. Code is captured when Generate prepares the request
and included in its input hash. The service checks the evidence again before saving.
Reports save that code so reopening does not depend on retained files still existing.

The complete task data must fit `ai.max.input.characters` (48,000 in the project config;
supported maximum 64,000). If it does not fit, input preparation reports the required size and stops
before any provider request. It never drops or clips source code to fit. Unreadable discovered
files, a file over 64 KiB, or more than 256 directory entries also stop preparation instead
of producing a partial code review. Missing source is stated in the report's limitations.
The local character cap is separate from Groq's token limits. Full-code reviews use more
tokens and may be rejected by the account's limits; raising this setting does not raise quota.
An HTTP 413 means the provider rejected the request size. Selecting one question reduces
the request without clipping its files. Keep context specific to that question. If even one
question is too large, shorten optional context or check the provider's limits; the app does
not silently remove code, retry, split it into extra calls, or switch providers. HTTP 429
is the separate rate/quota-limit response. Neither smaller requests nor offline tests prove
that a particular account can generate the report.

Known usernames, email addresses, identifying source headers and common absolute paths are
redacted on a best-effort basis. Arbitrary comments can still contain personal or sensitive
information. Check retained source and assessment context before using real assessment data.
The optional CLI preview below can show the exact task data for troubleshooting.

Student mode includes only that student's evidence. Class review aggregates
observations locally and cap each text sample group at three values. The payload includes
diagnostic coverage, shortened-field and omitted-record counts. Text fields and total
request size are bounded. Code review is advisory; no plagiarism judgment is claimed.

The evidence and prompt distinguish passed, failed and not-run observations. Failure
output samples describe only selected failures, not every student. Diagnostic event counts
are separate from affected-student counts, and an `EXECUTION_RESULT` error is not by itself
proof of a runtime exception. The prompt requires advice to respect those distinctions and
avoid inventing causes or missing question requirements. These instructions reduce ambiguity;
they do not guarantee the model follows them.

Both current tasks use the same small response format:

```json
{"findings":[{"evidence_ids":["E0003"],"next_step":"Re-run the cited case and compare its result with the supplied expected output."}]}
```

There are at most four entries. Each references 1–12 distinct supplied evidence IDs and
contains descriptive student feedback or a practical class-review check. A supported
strength does not need an invented change. Java uses those IDs to attach the original count/status
observations, without adding students across tests or diagnostic codes. Model-written
summary, title, explanation, priority and limitations fields are rejected. No second AI
call or prose filter is used to judge whether a sentence is true.

The short prompt asks the model to:

- Use the supplied test expectations even when optional context is empty. Missing source
  limits diagnosis; it does not prevent checking an observed output mismatch.
- Suggest actions without repeating counts, generalising samples or asserting a diagnosis.
  Empty findings remain allowed when no useful check is supported.
- Keep required method signatures, return types and expected behaviour. Do not replace a
  required numeric result with `null`, an exception or a different sentinel value.
- Keep failed tests separate from tests that never ran. Fewer passes alone do not show
  more logic failures or describe an individual student's progress.
- Use conditional checks for possible causes. Submission warnings do not by themselves
  prove that execution was blocked.
- Describe each part using its own evidence, and confirm missing requirements before
  proposing changes. Prefer practical checks over redesigning the assignment.

This remains a single readable instruction block in `AiReport.instructions()`. The same
prompt serves both tasks through the frontend's backend job. A free-text `next_step` could
still contain an unsupported claim; instructors review it beside the Java observations.

New responses contain only `findings`; a `ratings` field is rejected. Historical v7–v10
student reports still load their saved rating fields so their original content is preserved.
No separate scoring system or extra provider request is needed for descriptive feedback.

The fixed prompt treats context, code, comments and tester text as untrusted data. Each finding must
cite one or more supplied evidence IDs; unknown IDs, malformed fields, unexpected grade fields,
refusals, incomplete responses and oversized outputs are rejected. Valid references establish
traceability, **not factual correctness**. Instructors still verify the suggested actions.

## Backend job

The frontend runs each Generate action in a separate Java process,
`ai.AiReviewJob`, whose first argument is the config file. The CLI also offers an optional
local preview for troubleshooting.

```text
ai.AiReviewJob <config> [--run <id or folder>] [--mode class|student]
               [--student=<username> --question=Q1] [--context-file <file>]
ai.AiReviewJob <config> <the same options> --generate [--preview-hash <Preview hash>]
```

Without `--run` the latest saved run is used. A preview makes no network request and prints
the evidence, an **Input hash** (the task data and prompt version) and a **Preview hash**,
which binds that evidence to Groq, the model and the output budget. With `--generate`, the
job prepares fresh input and generates directly. Supplying the optional `--preview-hash`
requires that hash to match before sending. The frontend uses direct generation.
`--student` is only valid with `--mode student`, which also requires `--question` to match
a saved question for that student. The `--student=<username>` form keeps usernames that start with `-` intact. The context
file is UTF-8 and at most 32 KiB. Exit codes: 0 success, 1 failure, 2 invalid arguments.
Saved reports are reopened inside the frontend through `ui.javelit.AiReportView`.

## Saved reports and implementation

Reports are appended beside the graded runs:

```text
<results>/
  <run>/                         authoritative grading bundle, unchanged
  .ai-reviews/<run>/<review>/
    request.json                 exact task data sent, with redactions and evidence IDs
    response.json                validated structured assistant output
    report.txt                   readable draft with evidence references and provenance
    review.properties            provider, model, timestamp, task, local student/run, prompt version, hashes
```

The service rechecks the saved evidence before publication and uses a new, atomically
published folder per review. Existing reports are never overwritten. Reopening checks
content hashes and consistency of provenance with the request/response/text. These checks
detect accidental corruption; they are not a cryptographic signature against someone
who can rewrite the entire folder. Missing/corrupt reports show errors.
New reports identify Groq and the selected model. Older saved reports, including those
generated through OpenAI or predating the provider field, remain readable. Reopening
these reports does not make an API call.

New reviews use prompt version `grading-assistant-v12`. Historical v1–v11 reports keep their
original text and provenance; reopening them does not rewrite them using the newer format.
After rebuilding the backend, Generate prepares input using the current prompt version.
Prompt versions intentionally produce different input hashes.

The implementation keeps a small set of responsibilities:

| Class | Responsibility |
| --- | --- |
| `AiEvidence` / `AiRequest` | Calculate facts, redact text and capture the request input |
| `AiFacts` | Format all observed facts and the records selected for each check locally |
| `AiProvider` | One interchangeable `review` operation returning structured JSON |
| `GroqProvider` | Build the Groq request and read its response |
| `AiHttpClient` | HTTP timeout, response-size limit and safe error handling |
| `AiReport` | Validate suggested checks and assemble their Java observations and report text |
| `AiSource` | Read complete Java files from the selected student's selected question before touching unrelated files |
| `AiReviewService` | Prepare input, request Groq generation and save the report |
| `AiReportStore` | Publish separate reports and check them when reopened |

Javelit reaches the service through the `ai.AiReviewJob` backend job. `GradingPipeline` and
`GradingEngine` do not depend on AI. No provider SDK or additional runtime is required.

The reference group's [LLM service](https://github.com/jarenlimhaan/OOP-Project/blob/064f50b4301a62240dee813f10dcc965a23f5141/apps/backend/src/main/java/g1t3/backend/grading/service/LLMService.java)
uses OpenAI `gpt-4o` with labelled question descriptions, student source and tester source.
Its [evaluation orchestrator](https://github.com/jarenlimhaan/OOP-Project/blob/064f50b4301a62240dee813f10dcc965a23f5141/apps/backend/src/main/java/g1t3/backend/grading/service/EvaluationOrchestrator.java#L301)
scopes partial-mark suggestions to individual zero-score questions. The useful lesson is
focused evidence and explicit question context; their code is not evidence that another
model fixes our class-summary errors. Our smaller improvement keeps saved test evidence,
locally formatted facts and advisory next steps. Student reviews add retained source code,
without AI-awarded marks or Spring/Next.js dependencies.

## Verification and demonstration

Descriptive-feedback v11 verification on 2026-11-02: the former automated suites passed all
40 backend suites and 3 frontend suites, including the dashboard. The platform-dependent
native symlink check was skipped because Windows did not permit creating the link.
Three synthetic cases (full marks, partial marks and compilation failure) exercised
preview, descriptive feedback, save, reopen and unchanged grading files. All 15 existing
saved AI reports reopened with identical text. A local Q1 preview retained the exact
complete source from the earlier request. No live Groq request was made for v11, so these
checks verify application behavior rather than the quality of a new model response.
Restart the application after rebuilding, then create a fresh v11 preview before generating.

The automated test folders and their runners have been removed. The dated verification
results describe earlier development checks. Use the compile and run launchers for a manual
rehearsal, or the release verifier in `tools/` to check a packaged submission.

Starter-code v10 verification on 2026-11-02: **955 focused backend checks** and
**277 frontend checks** passed. Coverage includes complete source preservation, declared
line ranges after identity redaction, missing/ambiguous markers, context-only rating
eligibility, empty/filtered advice persistence, provider schema and v9 history compatibility.
All 13 existing saved AI reports reopened with identical text. The user's Q1 preview
retains the exact code from the preceding v9 request: Q1a review lines 6–35 / context
36–106, and Q1b review lines 6–27 / context 28–119. Its task payload is 14,044 characters.
No live provider call was made for v10; the improved advice still needs the walkthrough's
live check. The marker is a declared boundary, not independent proof of authorship.

A subsequent live diagnostic on 2026-11-02 used the user's exact approved Q1 preview,
GPT-OSS 120B, strict JSON schema and the unchanged 3,000-token output limit. After an
earlier HTTP 400 `json_validate_failed`, this single request returned HTTP 200; the report
passed local validation, saved and reopened. Usage was 5,632 input and 887 output tokens.
This confirms that request can succeed, not that Groq format failures cannot recur.
No automatic retry or weaker output mode was added. The returned prose still included
unnecessary null-handling and numeric-type expansion suggestions, so successful format
validation is not evidence that every recommendation respects the assignment.

Question-selection v9 verification on 2026-11-02, after integrating GitHub `main` at
`150d8fe`: **39 backend suites** passed, and backend/frontend compilation succeeded.
**246 frontend checks** passed (32 scoresheet, 169 state, 45 dashboard). The combined
test run encountered one Windows access-denied error when publishing a synthetic AI
report; rerunning the state suite separately passed without a code change. The checks
cover exact Q1/Q10 isolation, full file tails, unrelated oversized files, scoped weighted
totals, changed-question preview rejection, persistence, HTTP 413 guidance and historical
v7/v8 reports. Twelve existing saved reports also reopened with identical text.

Local previews covered all 21 student/question combinations in run `20261026-162044`.
For the student whose whole-submission request failed at 33,685 characters, Q1/Q2/Q3
were 13,120 / 16,077 / 9,319 characters respectively, with complete available files.
The largest question preview across the run was 17,204 characters, or 23,204 with a
synthetic 6,000-character context used only for size verification. Two missing-source
questions stayed explicitly unavailable. Class review included no student source.
No live Groq request was made, so provider acceptance and rating quality remain live
walkthrough checks; these character counts exclude system instructions and the schema.

Full-source v8 verification on 2026-10-31: **856 focused backend checks** and
**241 frontend checks** passed, and the backend compiled with Java 17 compatibility.
The checks cover complete file tails, more than eight files, oversized input rejection,
large comment blocks, redaction, preview hashes and historical report compatibility.
Native symlink creation remains unavailable on this Windows account. All twelve saved
AI reports reopened unchanged. Local previews for all six students in the sample run
included their six or seven complete Java files: 32,062–35,453 characters without context,
or 38,062–41,453 with a synthetic 6,000-character context used only to check size.
All fit the new 48,000-character limit. Class review still included no student source.
No live Groq request was made: these checks do not establish provider quota availability
or the accuracy of the new ratings. Longer requests consume more of Groq's token allowance.

Earlier v7 student source-review verification on 2026-10-31: **828 focused backend checks** and
**241 frontend checks** passed. These cover the two active review modes, rating boundaries,
source-required scores, missing context/source, HTML escaping, source selection/redaction,
stale previews, identical preview hashes across separate JVMs, persistence and unchanged marks.
The source-coverage fields use insertion order so Preview and Generate serialize the same input.
Native symlink creation was unavailable
on this Windows account, so that source test reported a skip. All twelve saved AI reports
reopened unchanged. The attached report's six-student run produced a local student preview
with seven source excerpts in 14,983 characters, inside the 18,000-character cap; five
excerpts were shortened or excluded marked supplied code. Class preview contained no source.
No live v7 generation was performed; rating usefulness and live model compliance still need
the instructor-reviewed walkthrough.

Response-validation follow-up on 2026-10-31: backend compilation and **759 focused checks**
passed (270 Groq adapter, 358 AI review, 45 factual-summary, 18 settings, 41 AI CLI and
27 report-view checks). Tests cover preview-specific citation choices, safe validation
reasons, unchanged grading files and no automatic retry. All ten saved AI reports reopened
with unchanged text. No live request was made because the verification process had no key;
the original rejected response was not saved, so its exact failing field remains unknown.

UI cleanup verification on 2026-10-30: **44 backend suites** and **223 frontend checks**
(146 state, 32 scoresheet and 45 dashboard) passed. After the metadata error fix, the
focused report suites passed again (286 AI review and 21 view checks). Tests cover
explicit history opening, one viewer/download, stale preview invalidation, escaped cards,
v1-v5 attribution and malformed/corrupt report rejection. All seven real comparison
reports reopened unchanged. Browser checks confirmed local preview, history opening,
clearing without switching tabs, and a download identical to its saved report. The new
card layout was also inspected using a labelled offline fixture; no Groq request was made.

Advice v5 verification on 2026-10-29: backend compilation, **617 focused backend checks**
(255 Groq adapter, 18 settings, 271 AI review, 32 factual-summary and 41 AI CLI) and
**108 frontend checks** passed. Checks cover forbidden AI factual fields, Java observations
beside each check, forged report content, all three tasks and v1-v4 compatibility. All seven
real saved comparison reports reopened unchanged. The configured preview included the
assessment context and all 45 evidence records (17,724 characters, zero omissions).
No live v5 Groq request was made; a fresh generation is still needed to assess the advice.

Advice v4 verification on 2026-10-29: backend compilation and **579 focused checks**
passed (255 Groq adapter, 18 settings, 237 AI review, 28 factual-summary and 41 AI CLI).
The historical-version tests now cover v1/v2/v3, including rejection of stale generation
before provider calls and preservation of report text and saved grades. All five real
comparison reports reopened unchanged. The v4 preview retained the exact task data and
the Qwen reasoning/output settings. No live v4 provider request was made; these checks
verify integration and compatibility, not the quality of a future model response.

Advice v3 verification on 2026-10-29: backend compilation and **573 focused checks**
passed (255 Groq adapter, 18 settings, 231 AI review, 28 factual-summary and 41 AI CLI).
Checks cover unchanged outgoing evidence, stale prompt rejection before provider calls,
current generation, historical v1/v2 report compatibility and preservation of saved grades.
All four real saved reports from the 20b/120b/Qwen comparison reopened through the CLI
with unchanged text. The saved seven-entry run previews with `grading-assistant-v3` and
the same task data; only its prompt-dependent hashes change. No v3 live provider call was
made, so improved advice quality remains a manual check in `GROQ_EVALUATION.md`.

Qwen completion-budget follow-up on 2026-10-26: backend compilation and **563 focused
checks** passed (255 Groq adapter, 18 settings, 222 AI review, 28 factual-summary and
40 AI CLI checks). Qwen requests now disable reasoning while retaining strict JSON and
the configured output limit. Tests cover the reported JSON-validation failure without
retry/fallback, visible settings, rejection of old preview approvals, and unchanged grading
files on failed generation. A local preview of run `20261021-101031` retained its v2 input
hash and displayed reasoning `none` with a 3,000-token limit. No live provider request was
made; resolving the user's error still requires a deliberate live retry. Existing Javelit
can use the rebuilt backend on its next preview without losing its process-local key.

Earlier Qwen HTTP 400 follow-up on 2026-10-26: backend compilation and **530 focused checks**
passed (246 Groq adapter, 222 AI review, 28 factual-summary and 34 AI CLI checks).
These cover Qwen-only hidden reasoning format, safe error labels, secret/input redaction,
one request without retry, and unchanged report persistence. The key was unavailable to
the verification process, so no live request was made and the original 400 cause remains
unconfirmed. The user's new v2 120b report corrected Q1b/Q3 counts but still confused two
students with four compilation events and miscalculated Q1a totals. The factual section
remains authoritative; a successful API response does not establish a correct interpretation.

Verification of the v2 report changes on Windows on 2026-10-26: **43 backend suites**
and **108 frontend checks** passed, including 28 factual-summary checks, 222 AI review
checks, 160 Groq adapter checks and 34 AI CLI checks. The saved seven-entry run retained
all 45 evidence records with no omissions in 15,474 characters at the 16,000-character
limit. Its v1 20b and 120b reports reopened with exactly their saved text, and every
grading file remained unchanged. Qwen request compatibility was tested against a local
synthetic server. No live provider call was made for this change; improved live response
quality and the evaluation account's Qwen access still need a manual check.

Historical verification before the v2 report changes: Groq-only cleanup on Windows on
2026-10-26 passed **42 backend suites** and
**108 frontend checks**, including **139 Groq adapter checks**. Timeout,
in-flight cancellation and response-size tests remain covered after removing the OpenAI
adapter. Stale OpenAI configuration is rejected, and historical saved reports still reopen.
No live Groq request was made during that automated check.

The user subsequently generated one v1 class review with each GPT-OSS model on the same
seven-entry run (`20261021-101031`, including `T2`). The saved task payloads were identical.
Both reports misread failure-only samples as class-wide outcomes; 120b also confused four
compilation events with four students. The user reported roughly 3.6k input/1.4k output
tokens for 20b and 3.6k input/1.2k output for 120b. These are user-reported console values,
not application telemetry or a general benchmark. This comparison motivated the v2
count summaries and prompt rules; a fresh live check is still needed for the changed reports.

For the Groq integration, distinguish those offline checks from the live acceptance exercise
in [GROQ_EVALUATION.md](GROQ_EVALUATION.md). A real account/key and instructor-reviewed inputs are
needed to establish live model access and report quality. Do not describe a mock response
as a generated Groq report or mark the live checklist complete before it is performed.

Before the Groq-only cleanup, verification on Windows on 2026-10-26 covered **43 backend suites** and
**108 frontend checks** passed, including **116 Groq adapter checks**, **128 OpenAI
adapter checks**, provider/model preview guards and old-report compatibility. A real
saved sample run produced a Groq preview without a key; generation reported the missing
`GROQ_API_KEY` and left its grading files unchanged. An isolated Javelit instance compiled
and started successfully. Browser automation could not start in this environment, so
this run did not establish a fresh visual browser check or live Groq inference.

Earlier verification on Windows on 2026-10-20: **1,608 backend checks across 31 suites**, plus
**21 frontend checks**, passed. Backend compilation used Java 17 source compatibility.
The Javelit browser smoke check covered all three previews, run/student/context changes,
disabled generation before preview, missing-key recovery with retained grades, reopening
a clearly labelled synthetic saved report, and downloading it through the rendered link.
The test server's API-key environment was removed; no live inference request was made.
The existing native-symlink test reported unavailable on this Windows account.

For a team demo, first show deterministic marks, then select student feedback and a question.
Generate with an authorized API key, explain the report's evidence IDs, inspect a suggested
check against a failed test, and reopen the report. Repeat with student code review and a
short question specification. With no key, Generate demonstrates the configuration error.

Live response quality, actual account/model access and suitability of suggestions for the
course require an instructor-reviewed live check. Automated fake-provider tests do not
establish those outcomes. Linux/macOS JVM execution is a separate acceptance check; the AI
controls are part of the Javelit app.

## AI-use appendix for the course

OpenAI Codex assisted with reference-project review, the optional AI architecture,
implementation, integration, tests and this guide. The user's prompt requested useful
AI features based on the earlier group's project and explicitly required frontend
integration. Adopted decisions: preserve deterministic grading, expose three instructor
tasks, preview bounded evidence, validate structured advice, and save reports separately.
The implementation also repairs upstream cleanup-test references and unsupported-upload
diagnostics so existing regression checks can run.

The later Groq extension was requested to make professor testing accessible through a free
hosted API while keeping the team's code readable. The subsequent cleanup removed active
OpenAI generation, retained the existing frontend workflow and documented a repeatable
evaluation exercise. The OpenAI Codex attribution above records development assistance;
it is not an application dependency.

The v2 revision responds to the user's live 20b/120b comparison: Java formats observed
counts, the prompt explains aggregate evidence, and older saved reports remain readable.
These changes improve the reporting workflow without treating AI advice as verified grading.

The v3 revision responds to the user's 2026-10-29 Qwen report. That live report confirms
generation and saving succeeded with reasoning disabled, but it suggested invalid return
behaviour, confused not-run observations with logic failures and overstated causes. The
v3 instructions addressed these errors, but a subsequent live Qwen response contained no
findings, wrongly claimed test expectations were absent, and ended its summary mid-sentence.
The saved structured response already contained these issues; the frontend did not clip it.
The v4 revision simplified the instructions and permitted useful checks without source
code or a full specification. The later live 120b report with assessment context gave more
relevant actions but still misstated counts and generalised failure samples. The v5
revision therefore removes model-written summaries and explanations from new reports.
Java supplies their observations, while the model proposes checks. This protects the
displayed facts without claiming that free-text advice has been verified.

The v6 revision focuses feedback on failed or incomplete parts and asks for specific
comparisons or traces. A small Java check removes findings supported only by passing
results, totals or diagnostic notices; that version also allowed test ideas for successful cases.
On 2026-10-30, **691 focused backend checks and 237 frontend checks passed**. Offline replay
of the latest saved student response retained the Q2b/Q3 checks and removed its header-only
and full-mark checks. All nine saved reports reopened unchanged. This replay reused existing
model text; no live v6 request was made because this session had no Groq key. A fresh preview
and generation are still needed to assess the revised prompt's advice quality.

The v7 revision replaces new Test ideas requests with source-based student review. A small
source reader selects only the chosen student's retained code, and the existing preview/hash
flow covers those excerpts. Three advisory ratings use source references and an unassessed
state instead of converting test marks into a code-quality score. Historical reports retain
their original formats. No live v7 response is claimed by these implementation notes.

The v8 revision includes complete retained Java files for student feedback, after identity
redaction. It removes excerpt selection and rejects requests that exceed the configured
input limit rather than silently omitting code. Supplied starter/test code is included as
context and must not be credited as the student's own design. This gives the model more
complete evidence; the advisory ratings still require human review.

The v9 revision responds to a live HTTP 413 rejection of a whole-student request. It scopes
student feedback to one explicitly selected question, keeps its complete Java files, and
filters results and diagnostics to the same question. The selected question is part of the
hashed evidence and saved report. The frontend uses the team's new `AiReviewJob` workflow;
class review and the team's dashboards retain their existing roles.

The v10 revision adds declared review/context ranges to full source evidence and makes
empty student advice an ordinary result. Ratings should not penalize supplied test code,
and suggestions should not extend the question's required behaviour. Existing v9 reports
are historical artifacts; create a fresh preview and report to use the improved prompt.

The v11 revision removes numerical AI ratings from new reports. Both tasks now use the
same findings format; student feedback can explain a supported strength or a useful
improvement without inventing a weakness or scoring the student. Old rating reports
remain readable. This keeps the feature advisory and easier to explain, with no extra
scoring rules, model calls or changes to Java-calculated marks.

Include the prompts, reviewed design decisions, actual verification results and remaining
live evaluation in the presentation's AI Use appendix. Feature implementation and automated
checks do not establish rubric acceptance or a particular project score.
