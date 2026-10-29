# AI Review Assistant

The Javelit frontend offers three instructor tools on a completed grading run:

| Tool | What it does | Evidence used |
| --- | --- | --- |
| Student feedback | Explains observed test outcomes and suggests debugging or learning next steps | Exact selected student's marks, statuses, expected/actual test values and diagnostic code counts |
| Class review | Describes recurring patterns and suggests teaching or review priorities | Locally calculated class/part/test aggregates and diagnostic code counts |
| Test ideas | Suggests additional edge cases, invariants and parameterized test scenarios | Existing test descriptions/outcomes plus optional instructor-supplied assessment context |

All output is an **unreviewed draft**. It cannot change marks, run diagnostics or course
scoresheet exports. Test ideas are prose proposals: they are neither executed nor credited
as demonstrated test coverage. A timeout or failed test alone cannot establish a specific
source-code defect. Feedback is useful for triage; check it against the original question,
source and saved diagnostic evidence before sharing it.

## Start and use the frontend

Use a JDK 21 or newer for the bundled Javelit 0.86.0 frontend; the backend remains compatible
with Java 17. Run from the repository root:

```powershell
.\run.bat
```

Open the local URL printed by Javelit, then:

1. Grade uploaded submissions/testers, or choose an existing **Saved grading run**.
2. Under **AI Review Assistant**, select **Class review**, **Student feedback** or **Test ideas**.
   Student feedback requires selecting one exact username.
3. Optionally enter assessment requirements and learning goals. This improves test ideas
   and avoids asking the model to guess the intended specification. Limit: 6,000 characters.
4. Click **Preview AI input**. This is local and works without credentials.
5. Inspect the evidence, omitted-record counts and any remaining sensitive text.
6. Click **Generate AI report** to make one OpenAI request. A successful response appears
   as text, is downloadable, and is saved in **Saved AI reports** for that run.

Changing the run, mode, student or context invalidates the preview. The frontend passes
its preview hash to the backend; changed evidence requires a new preview before a request
is sent. Widget interactions preserve grading results. API failure leaves those results
available. Reports remain instructor drafts after reopening.

Saved runs from `results.dir` and `output/ui-runs/run-*/results` appear in the run selector.
The frontend is a local instructor tool, with no new authentication or role system.
Browser session state holds uploads/selections independently; saved-run history on the
same server is shared. Do not expose this local application publicly.

## Configure generation

Set `OPENAI_API_KEY` in the environment of the process launching Javelit or the CLI, then
restart that process. Do not put a key in Java code, `app.properties`, an upload or the
assessment context. The UI never requests a browser-side key.

In PowerShell, this prompts without echoing or putting the key literal in shell history:

```powershell
$aiCredential = Read-Host "OpenAI API key" -AsSecureString
$env:OPENAI_API_KEY = [System.Net.NetworkCredential]::new("", $aiCredential).Password
.\run.bat
# When finished with this shell session:
Remove-Item Env:OPENAI_API_KEY
```

API usage may incur charges. Preview makes no network request. There is no automatic call
during grading, no automatic retry, and no hidden fallback that labels canned output as AI.
An API account with access to the configured model is required for real generation.
Create the key through the [OpenAI API dashboard](https://platform.openai.com/api-keys).
The UI launcher (`run.bat` or `run.sh`) compiles first. The alternative dashboard
(`java -cp app/backend/classes ui.cli.ServeLauncher`) has no AI Review Assistant controls.

Optional settings in `app/backend/config/app.properties`:

```properties
ai.api.key.env=OPENAI_API_KEY
ai.model=gpt-5.6-terra
ai.timeout.seconds=90
ai.max.output.tokens=6000
ai.max.input.characters=32000
```

`ai.api.key.env` names a variable; it is not the credential. Model choice is configurable;
use a Responses API model supporting structured outputs. For GPT-5 model names the adapter
requests low reasoning effort. `max_output_tokens` includes any reasoning tokens, so an
incomplete response is possible and is reported as a failure, never as completed feedback.

Allowed timeout: 5–180 seconds; output budget: 512–16,000 tokens; input task data:
4,000–64,000 characters. The HTTP response is capped at 256 KiB while it arrives. These
AI settings are read only for AI operations, so misconfiguration cannot stop normal grading.

The adapter uses the [OpenAI Responses API](https://developers.openai.com/api/docs/guides/responses)
and [structured outputs](https://developers.openai.com/api/docs/guides/structured-outputs?api-mode=responses).
The default model's capabilities are documented on the
[GPT-5.6 Terra model page](https://developers.openai.com/api/docs/models/gpt-5.6-terra).
It sets `store: false`; this is not a promise of zero provider-side retention. Consult
your API account's data settings before sending real assessment data.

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

The fixed prompt treats all context and tester text as untrusted data. Each finding must
cite one or more supplied evidence IDs; unknown IDs, malformed fields, unexpected score fields,
refusals, incomplete responses and oversized outputs are rejected. Valid references establish
traceability, **not factual correctness**. Instructors still verify explanations.

## CLI

```powershell
# Local preview of the latest saved run
java -cp app/backend/classes ui.cli.GraderCli ai-review --mode class

# Exact student in a specific saved run; no request until --generate is present
java -cp app/backend/classes ui.cli.GraderCli ai-review --run 20261020-120000 --mode student --student example.student.2025

# Additional test ideas with a UTF-8 assessment context file
java -cp app/backend/classes ui.cli.GraderCli ai-review --mode tests --context-file assessment.txt

# One explicit provider call, with the hash from the inspected preview
java -cp app/backend/classes ui.cli.GraderCli ai-review --mode class --generate --preview-hash <preview-sha256>

# Reopen and integrity-check an existing report without calling the provider
java -cp app/backend/classes ui.cli.GraderCli ai-report "output/results/.ai-reviews/<run>/<review>/report.txt"
```

Compile with `compile.bat` or `sh compile.sh` before running these commands.
Use `--results <dir>` and `--config <file>` as with other commands. `--run` also accepts
a saved-run directory. `--student` is only meaningful for student mode; `--section` is
rejected for AI reviews to avoid silently changing scope. `--preview-hash` is optional
for direct CLI generation and always supplied by the frontend.

## Saved reports and implementation

Reports are appended beside the graded runs:

```text
<results>/
  <run>/                         authoritative grading bundle, unchanged
  .ai-reviews/<run>/<review>/
    request.json                 exact task data sent, with redactions and evidence IDs
    response.json                validated structured assistant output
    report.txt                   readable draft with evidence references and provenance
    review.properties            model, timestamp, task, local student/run, prompt version, hashes
```

The service rechecks the saved evidence before publication and uses a new, atomically
published folder per review. Existing reports are never overwritten. Reopening checks
content hashes and consistency of provenance with the request/response/text. These checks
detect accidental corruption; they are not a cryptographic signature against someone
who can rewrite the entire folder. Missing/corrupt reports show errors.

`AiEvidence` calculates facts and redacts text; `AiRequest` freezes the preview;
`AiProvider` is the replaceable inference boundary; `OpenAiProvider` handles bounded HTTP;
`AiReport` validates structured results; `AiReviewService` coordinates read/generate/save;
`AiReportStore` publishes separate artifacts. CLI and Javelit use the same service through
the backend command. `GradingPipeline` and `GradingEngine` do not depend on AI.

The reference group's [LLM service](https://github.com/jarenlimhaan/OOP-Project/blob/064f50b4301a62240dee813f10dcc965a23f5141/apps/backend/src/main/java/g1t3/backend/grading/service/LLMService.java)
and [evaluation orchestrator](https://github.com/jarenlimhaan/OOP-Project/blob/064f50b4301a62240dee813f10dcc965a23f5141/apps/backend/src/main/java/g1t3/backend/grading/service/EvaluationOrchestrator.java)
informed the separation of AI advice from deterministic grades. Our implementation uses
saved test evidence, explicit generation, class/test review modes and separate auditable
reports; it does not copy their grading suggestions or require their Spring/Next.js stack.

## Verification and demonstration

Run the Java test entry points under `app/backend/test` and `app/frontend/test` from
the IDE. Test launch scripts have been removed; the UI needs only compile and run scripts.

Backend AI tests use synthetic saved runs, injected providers and a localhost HTTP server.
They cover scope/redaction/bounds, unknown references, malformed responses, unavailable
keys, provider errors/refusals/timeouts, stalled response bodies, large responses,
interruption, redirects, provenance, stale previews and preservation of every saved grading
file. Frontend checks compile against the bundled Javelit and exercise state/commands/run
discovery and report/download helpers. No real API key or billable request is needed.

Verified on Windows on 2026-10-20: **1,608 backend checks across 31 suites**, plus
**21 frontend checks**, passed. Backend compilation used Java 17 source compatibility.
The Javelit browser smoke check covered all three previews, run/student/context changes,
disabled generation before preview, missing-key recovery with retained grades, reopening
a clearly labelled synthetic saved report, and downloading it through the rendered link.
The test server's API-key environment was removed; no live inference request was made.
The existing native-symlink test reported unavailable on this Windows account.

For a team demo, first show deterministic marks, then preview student feedback and explain
its evidence IDs. Generate with an authorized API key, inspect the explanation against a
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

Include the prompts, reviewed design decisions, actual verification results and remaining
live evaluation in the presentation's AI Use appendix. Feature implementation and automated
checks do not establish rubric acceptance or a particular project score.
