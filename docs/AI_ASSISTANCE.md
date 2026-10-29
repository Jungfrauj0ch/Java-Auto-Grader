# AI Review Assistant

The Javelit frontend offers three instructor tools on a completed grading run:

| Tool | What it does | Evidence used |
| --- | --- | --- |
| Student feedback | Suggests debugging or learning checks alongside the student's recorded outcomes | Exact selected student's marks, statuses, expected/actual test values and diagnostic code counts |
| Class review | Suggests teaching or review checks alongside locally calculated observations | Locally calculated class/part/test aggregates and diagnostic code counts |
| Test ideas | Suggests additional edge cases, invariants and parameterized test scenarios | Existing test descriptions/outcomes plus optional instructor-supplied assessment context |

The AI-written advice is an **unreviewed draft**. It cannot change marks, run diagnostics or course
scoresheet exports. Test ideas are prose proposals: they are neither executed nor credited
as demonstrated test coverage. A timeout or failed test alone cannot establish a specific
source-code defect. Feedback is useful for triage; check it against the original question,
source and saved diagnostic evidence before sharing it.

New reports pair **Recorded observations (Java)** with **Suggested check (AI)** in
readable cards. Java formats the saved counts and statuses. The complete fact summary is
under **All recorded results (Java)**; the text export starts with **Observed results — calculated locally**.
Java also
supplies the summary, check titles and fixed limitations. The model only selects evidence
IDs and writes a suggested action; it cannot rewrite the factual sections. This format
uses the same validated data in the frontend, download and saved history. Free-text suggestions still need
instructor review: the structure does not prove that every proposed action is appropriate.

## Start and use the frontend

Use a JDK 21 or newer for the bundled Javelit 0.86.0 frontend; the backend remains compatible
with Java 17. Run from the repository root:

```powershell
.\run.bat
```

Open the local URL printed by Javelit, then:

1. Use **Run grading** to grade uploaded submissions/testers, or open **Past gradings**
   and choose an existing **Saved grading run**.
2. Open the **AI review** tab and select **Class review**, **Student feedback** or **Test ideas**.
   Student feedback requires selecting one exact username.
3. Expand **Assessment context (optional)** to enter requirements and learning goals. This improves test ideas
   and avoids asking the model to guess the intended specification. Limit: 6,000 characters.
4. Click **Preview AI input**. This is local and works without credentials.
5. Inspect **Input preview — review before generating**, including the evidence,
   omitted-record counts and any remaining sensitive text. The preview opens automatically.
6. Click **Generate AI report** to make one request to Groq. A successful response appears
   in **Review report** as readable cards, with one `ai-review.txt` download. The complete
   recorded results, limitations and technical details have their own collapsible sections.
7. To reopen a report, expand **Saved AI reports**, choose its date, review type and model,
   then click **Open saved report**. It replaces the open report and makes no AI request.
   Historical reports retain their original text exports and label model-written explanations
   as **AI interpretation**, not Java-calculated observations.

**Clear review** clears the preview and open report without deleting saved history. It does
not cancel an in-flight provider request. Report cards use escaped plain text; model output
cannot introduce HTML into the page. Opening a report verifies its saved files and provenance
before displaying it or offering a download.

Changing the run, mode, student or context clears the open report and invalidates the preview. The frontend passes
its preview hash to the backend; changed evidence, model or output budget requires a new preview
before a request is sent. Widget interactions preserve grading results. API failure leaves those results
available. Reports remain instructor drafts after reopening.

Saved runs from `results.dir` and `output/ui-runs/run-*/results` appear in the run selector.
The frontend is a local instructor tool, with no new authentication or role system.
Browser session state holds uploads/selections independently; saved-run history on the
same server is shared. Do not expose this local application publicly.

## Configure generation

Generation uses **Groq only**. Select the model with `ai.model`; the example below uses
`openai/gpt-oss-120b`. `AiSettings` falls back to `openai/gpt-oss-20b` when `ai.model` is
absent. Always check the model shown in the preview before generating. The
`openai/` prefix identifies the model's author; requests and API usage go through Groq.
No OpenAI API key, account or API billing is needed.
See the [professor evaluation walkthrough](GROQ_EVALUATION.md) for project/key setup and
one fixed sample exercise. No account credentials are included in the project.

Set `GROQ_API_KEY` in the environment of the process launching Javelit or the CLI, then
restart that process. Already running terminals and Java processes retain their inherited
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

API usage may incur charges. Preview makes no network request. There is no automatic call
during grading, no automatic retry, and no hidden fallback that labels canned output as AI.
An API account with access to the configured model is required for real generation.
Groq offers a free tier with limits; the application cannot guarantee a particular account's
eligibility, remaining quota or future pricing. Check the project's organisation tier before
testing. Create the key through [Groq Console](https://console.groq.com/keys).
The UI launcher (`run.bat` or `run.sh`) compiles first. The alternative dashboard
(`java -cp app/backend/classes ui.cli.ServeLauncher`) has no AI Review Assistant controls.

Example Groq settings in `app/backend/config/app.properties`:

```properties
ai.api.key.env=GROQ_API_KEY
ai.model=openai/gpt-oss-120b
ai.timeout.seconds=90
ai.max.output.tokens=3000
ai.max.input.characters=18000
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

There is no provider selector or fallback to another service. Each preview/generation reads
the configuration again, so changing only `ai.model` needs a fresh preview, not a restart.
Restart after changing the process environment. After a backend-only rebuild with
`compile.bat`, a fresh preview uses the new code because Javelit launches a backend JVM
for each operation; frontend code changes may require restarting the app. Consult Groq's data settings before sending real
assessment data; the application does not
promise zero provider-side retention.

Older configuration files that explicitly select another provider or the old OpenAI key
variable are rejected with a migration message. Use the five Groq settings above. This
prevents an old credential from being silently sent to a different service.

For an optional comparison, set `ai.model=qwen/qwen3.8-27b`, keep the same saved run,
task, context and budgets, then preview again and check the model label. Groq lists Qwen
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
option. The status/preview shows the reasoning setting and output limit, and its approval
hash includes the reasoning setting. See [Groq's reasoning guidance](https://console.groq.com/docs/reasoning).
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

## What is sent

The preview displays the full task data sent to the provider: selected mode, optional
assessment context, and structured evidence records with IDs such as `E0001`. A fixed
instruction and JSON schema accompany it. Local run IDs, selected usernames, roster,
section membership, raw stdout/stderr, source files and filesystem locations are excluded
as metadata.

Known usernames, email addresses and common absolute paths inside test text/context are
redacted on a best-effort basis. Arbitrary prose can still contain personal or sensitive
information. Review the preview; this is not a guarantee of anonymization.

Student mode includes only that student's test evidence. Class/test modes aggregate
observations locally and cap each text sample group at three values. The payload includes
diagnostic coverage, shortened-field and omitted-record counts. Text fields and total
request size are bounded. No source-code analysis or plagiarism judgment is claimed.

The evidence and prompt distinguish passed, failed and not-run observations. Failure
output samples describe only selected failures, not every student. Diagnostic event counts
are separate from affected-student counts, and an `EXECUTION_RESULT` error is not by itself
proof of a runtime exception. The prompt requires advice to respect those distinctions and
avoid inventing causes or missing question requirements. These instructions reduce ambiguity;
they do not guarantee the model follows them.

The v5 response contains only suggested checks:

```json
{"findings":[{"evidence_ids":["E0003"],"next_step":"Re-run the cited case and compare its result with the supplied expected output."}]}
```

There are at most four checks. Each references 1–12 distinct supplied evidence IDs and
contains one practical action. Java uses those IDs to attach the original count/status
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
prompt serves all three tasks and both the frontend and CLI. A free-text `next_step` could
still contain an unsupported claim; instructors review it beside the Java observations.

The fixed prompt treats all context and tester text as untrusted data. Each finding must
cite one or more supplied evidence IDs; unknown IDs, malformed fields, unexpected score fields,
refusals, incomplete responses and oversized outputs are rejected. Valid references establish
traceability, **not factual correctness**. Instructors still verify the suggested actions.

## CLI

```powershell
# Local preview of the latest saved run
java -cp app/backend/classes ui.cli.GraderCli ai-review --mode class

# Exact student in a specific saved run; no request until --generate is present
java -cp app/backend/classes ui.cli.GraderCli ai-review --run 20261020-120000 --mode student --student example.student.2025

# Additional test ideas with a UTF-8 assessment context file
java -cp app/backend/classes ui.cli.GraderCli ai-review --mode tests --context-file assessment.txt

# One explicit provider call, with the Preview hash from the inspected preview
java -cp app/backend/classes ui.cli.GraderCli ai-review --mode class --generate --preview-hash <preview-sha256>

# Reopen and integrity-check an existing report without calling the provider
java -cp app/backend/classes ui.cli.GraderCli ai-report "output/results/.ai-reviews/<run>/<review>/report.txt"
```

Compile with `compile.bat` or `sh compile.sh` before running these commands.
Use `--results <dir>` and `--config <file>` as with other commands. `--run` also accepts
a saved-run directory. `--student` is only meaningful for student mode; `--section` is
rejected for AI reviews to avoid silently changing scope. `--preview-hash` is optional
for direct CLI generation and always supplied by the frontend.
Use the displayed **Preview hash**, which binds the evidence to Groq, the model and output
budget. The separate **Input hash** identifies the task data and prompt version.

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

New reviews use prompt version `grading-assistant-v5`. Historical v1–v4 reports keep their
original text and provenance; reopening them does not rewrite them using the newer format.
After rebuilding the backend, create a new preview before generating. The old and
new prompt versions intentionally produce different input hashes.

The implementation keeps a small set of responsibilities:

| Class | Responsibility |
| --- | --- |
| `AiEvidence` / `AiRequest` | Calculate facts, redact text and freeze the preview |
| `AiFacts` | Format all observed facts and the records selected for each check locally |
| `AiProvider` | One interchangeable `review` operation returning structured JSON |
| `GroqProvider` | Build the Groq request and read its response |
| `AiHttpClient` | HTTP timeout, response-size limit and safe error handling |
| `AiReport` | Validate suggested checks and assemble their Java observations and report text |
| `AiReviewService` | Coordinate preview, Groq generation and saving |
| `AiReportStore` | Publish separate reports and check them when reopened |

CLI and Javelit use the same service through the backend command. `GradingPipeline` and
`GradingEngine` do not depend on AI. No provider SDK or additional runtime is required.

The reference group's [LLM service](https://github.com/jarenlimhaan/OOP-Project/blob/064f50b4301a62240dee813f10dcc965a23f5141/apps/backend/src/main/java/g1t3/backend/grading/service/LLMService.java)
uses OpenAI `gpt-4o` with labelled question descriptions, student source and tester source.
Its [evaluation orchestrator](https://github.com/jarenlimhaan/OOP-Project/blob/064f50b4301a62240dee813f10dcc965a23f5141/apps/backend/src/main/java/g1t3/backend/grading/service/EvaluationOrchestrator.java#L301)
scopes partial-mark suggestions to individual zero-score questions. The useful lesson is
focused evidence and explicit question context; their code is not evidence that another
model fixes our class-summary errors. Our smaller improvement keeps saved test evidence,
locally formatted facts and advisory next steps. It adds no source uploads, AI-awarded
marks or Spring/Next.js dependencies.

## Verification and demonstration

Run `test-grading.bat` and `test-frontend.bat` on Windows, or `sh test-grading.sh` and
`sh test-frontend.sh` on macOS/Linux. These development scripts run the Java test entry
points under `app/backend/test` and `app/frontend/test`, including the performance dashboard.
The submission package needs only the compile and run launchers.

Backend AI tests use synthetic saved runs, injected providers and a localhost HTTP server.
They cover scope/redaction/bounds, unknown references, malformed responses, unavailable
keys, provider errors/refusals/timeouts, stalled response bodies, large responses,
interruption, redirects, provenance, stale previews and preservation of every saved grading
file. Frontend checks compile against the bundled Javelit and exercise state/commands/run
discovery and report/download helpers. No real API key or billable request is needed.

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
in [GROQ_EVALUATION.md](GROQ_EVALUATION.md). A real account/key and an inspected preview are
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

For a team demo, first show deterministic marks, then preview student feedback and explain
its evidence IDs. Generate with an authorized API key, inspect the suggested check against a
failed test, reopen the report, and show that the scoresheet remains identical. Repeat
with test ideas and a short question specification. With no key, demonstrate preview and
the clear configuration error instead; do not present synthetic test fixtures as real AI.

Live response quality, actual account/model access and suitability of suggestions for the
course require an instructor-reviewed live check. Automated fake-provider tests do not
establish those outcomes. Linux/macOS JVM execution and Swing UI interaction are separate
acceptance checks; these new AI controls are integrated into Javelit and the CLI.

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

Include the prompts, reviewed design decisions, actual verification results and remaining
live evaluation in the presentation's AI Use appendix. Feature implementation and automated
checks do not establish rubric acceptance or a particular project score.
