# Groq evaluation walkthrough

Use this exercise to test the AI Review Assistant from a clean project copy. The same
steps apply to the repository and the extracted submission ZIP. The application needs
JDK 21 or newer, internet access for AI generation, and a Groq key. It does not require
Codex, a ChatGPT subscription, Python, Node.js or a provider SDK to run.

Choose and record the model in `app/backend/config/app.properties`. The team has compared
`openai/gpt-oss-120b` and `openai/gpt-oss-20b`; the current profile below uses 120b.
Both are served by Groq. The `openai/` prefix names the model's author; it does not require
OpenAI API access or billing. A configured model is not a claim that its live evaluation
has passed. The team must complete the live
checklist below before submission; offline tests do not establish account access or
the quality of the model's advice.

## Team preparation

1. In [Groq Console](https://console.groq.com/), create a project such as
   `cs102-evaluation`. Under the organisation's **Billing**, confirm that **Free** is
   labelled **Current Plan**. Confirm that the selected model is available. Do not enable
   paid billing merely to follow this guide.
2. Where the account supports it, use the project's model permissions to allow the model
   selected for evaluation (both models while comparing). Set conservative project rate limits that still allow the sample
   exercise. Project limits cannot increase the organisation's overall quota.
3. Create a separate key for this evaluation project. Deliver it privately to the
   professor, separately from the ZIP. Do not put it in GitHub, `app.properties`, slides,
   screenshots, assessment context or a browser upload.
4. Keep the key active for the agreed assessment period. Avoid consuming the shared
   organisation allowance with other experiments during testing. Revoke the evaluation
   key after marking, or immediately if it is exposed.

Groq documents [project keys and shared limits](https://console.groq.com/docs/projects),
[model permissions](https://console.groq.com/docs/model-permissions), and
[environment-based key handling](https://console.groq.com/docs/production-readiness/security-onboarding).
These controls are project/organisation controls; this guide does not promise a separate
hard spending cap for each key. Free-tier availability and limits can change.

The current profile is shown below. Check these values in
`app/backend/config/app.properties`, and record any changes made for evaluation:

```properties
ai.model=openai/gpt-oss-120b
ai.api.key.env=GROQ_API_KEY
ai.timeout.seconds=90
ai.max.output.tokens=3000
ai.max.input.characters=48000
```

Generation supports Groq only. No provider selection is required. An older configuration
that explicitly selects OpenAI must be updated to these settings.

An optional third candidate is `ai.model=qwen/qwen3.8-27b`. Groq lists strict JSON-schema
support and the same published free limits as the two GPT-OSS models, but Qwen is a preview
model. Confirm account access and project permissions, then verify the model label in a
fresh preview. Production GPT-OSS models offer a more stable lifecycle for a fixed marking
walkthrough; no model is approved merely because it generates valid JSON. There is no
automatic model fallback or frontend model selector. Sources:
[Groq models](https://console.groq.com/docs/models),
[structured outputs](https://console.groq.com/docs/structured-outputs),
[free limits](https://console.groq.com/docs/rate-limits).

## Check the available usage

In Groq Console, select the correct organisation and open **ORGANIZATION → Limits**.
Find the selected model and check its requests per minute/day and tokens per minute/day.
Then check **PROJECT → Limits** for a stricter limit on the evaluation project. The
organisation quota is shared; a separate project or key does not create extra allowance.

The billing plan alone does not show the remaining quota. **Usage** shows consumption,
and the account's Limits page is the source for its actual allowances. Free-tier limits
can change, and a token limit can be reached before the request-count limit. The report's
prompt, evidence and generated answer all contribute to token use. See
[Groq's rate-limit documentation](https://console.groq.com/docs/rate-limits).

Published Free-plan defaults for `openai/gpt-oss-20b`, checked on 2026-10-26:

| Limit | Published allowance |
| --- | ---: |
| Requests per minute (RPM) | 30 |
| Requests per day (RPD) | 1,000 |
| Tokens per minute (TPM) | 8,000 |
| Tokens per day (TPD) | 200,000 |

These are published defaults, not a verified entitlement for the evaluation account.
Confirm them under the upper **ORGANIZATION → Limits**, then check the lower
**PROJECT → Limits** for tighter restrictions. Input and output use tokens, which are
not the same as characters. Requests stop when any applicable limit is reached first;
1,000 requests per day does not guarantee 1,000 full reports. Source:
[Groq Free Plan Limits](https://console.groq.com/docs/rate-limits).

## Start on Windows

Extract the whole submission ZIP first, or use the repository root. Open PowerShell in
that folder and check that both `java -version` and `javac -version` report 21 or newer.
Stop any older grader instance first. If a persistent Windows environment variable was
changed, open a fresh terminal so the new process inherits it.
Enter the supplied key at a masked prompt, then launch from that same shell:

```powershell
Remove-Item Env:OPENAI_API_KEY -ErrorAction SilentlyContinue
$aiCredential = Read-Host "Groq evaluation API key" -AsSecureString
$env:GROQ_API_KEY = [System.Net.NetworkCredential]::new("", $aiCredential).Password
Remove-Variable aiCredential
.\run.bat
```

The key is kept in this process environment, not written into the project. This avoids
putting the literal key in command history. Open the local browser URL printed by Javelit.
After stopping the application with Ctrl+C, clear the variable or close the shell:

```powershell
Remove-Item Env:GROQ_API_KEY
```

On macOS/Linux, set `GROQ_API_KEY` in the environment of the launching shell and run
`sh run.sh`. Enter the key privately rather than saving it in a script. The Windows
walkthrough is the primary evaluation path; test other operating systems separately.

## One fixed sample exercise

The upload control selects a directory. Create a new empty folder named
`groq-demo-submissions` outside the supplied `data` folders, and copy only these six
files from `data/student-submission` into it. Keep the original ZIPs unchanged.

| ZIP filename | Expected total out of 20 |
| --- | ---: |
| `2023-2024-chee.teo.2022.zip` | 12 |
| `2023-2024-david.2024.zip` | 10 |
| `2023-2024-fen.lai.2022.zip` | 10 |
| `2023-2024-jing.lim.2021.zip` | 0 |
| `2023-2024-ping.lee.2023.zip` | 20 |
| `2023-2024-xing.yan.2023.zip` | 1 |

Do not include `T2.zip` in this exercise: it is a separate local test input and would
add another student entry. The expected marks above come from deterministic sample
grading, not from an AI response.

1. Open **Run grading**. Under **Step 1: Student submissions**, choose `groq-demo-submissions`.
2. Under **Step 2: Tester files**, choose `data/Tester-Files`.
3. Turn **Check plagiarism** off for this focused AI exercise, then click
   **Run Batch Grading**. Confirm the six totals above.
4. In **Score Report**, under **CSV reports**, download `scores.csv` as the before-generation copy.
5. Open the **AI review** tab, set **Review type** to **Student feedback** and
   **Student** to `jing.lim.2021` and **Question to review** to `Q1`. Paste the actual Q1
   requirements into **Assessment context (optional)**; do not substitute invented requirements.
6. Click **Preview AI input**. Confirm the provider is Groq and the model matches your
   chosen profile (`openai/gpt-oss-120b` above), the key is configured,
   and no request has yet been sent. Read
   the evidence and its IDs. This student's sample contains compilation failures;
   the preview includes only Q1's complete available retained Java files, with filenames, line ranges and
   coverage information. It excludes full compiler logs. Check the source for sensitive text.
7. Click **Generate AI report** once after reviewing the preview. Wait for either the
   report or a clear provider error. Repeated clicks are unnecessary.
8. Inspect **Review report**, then download `ai-review.txt`. In new reports, open
   **All recorded results (Java)** for the full fact summary, then read the suggestion cards. Each check pairs
   **Recorded observations (Java)** with **Feedback (AI)** for student feedback, or
   **Suggested check (AI)** for class review. The model selects IDs and writes advice;
   Java writes the observations. Review each suggestion against
   those facts and the question requirements; valid JSON and IDs do not prove correctness.
   New student reports describe supported strengths and improvements for **Q1 only**,
   with no numerical AI ratings. Advice may discuss code quality, the approach and Java
   usage where the source supports it. Missing source limits feedback to recorded results.
   Full-code requests use more tokens. If preview exceeds the local character limit it
   stops without sending; if Groq rejects the request, check the account's token limits.
9. Expand **Saved AI reports**, choose the new report by its date, review type and model,
   then click **Open saved report**. It should show the same saved report and one download
   without a new AI call.
10. Download `scores.csv` again from the same grading run. It must be unchanged. The AI
    report should suggest checks or learning next steps, not award replacement marks.

Successful generation saves the preview, structured response, readable report and
metadata beside the selected run in `<results>/.ai-reviews/<run>/<review>/`. Preserve
that entire review folder if the team wants a saved example for the presentation.
Label it as an earlier generated report when demonstrating it; reopening it is not
fresh inference.

For the starter-code regression, select `chee.teo.2022` (or its exact saved username)
and Q1, then preview again. The v11 preview should retain both complete Java files and
show declared review/context-only line ranges before each supplied `main`. Generate only
after inspecting the preview. The review should not criticize repeated `inputs`
initialization in the supplied tests, propose accepting floating-point numbers in Q1b,
or require extra logging. Optional Q1a refactoring is acceptable; Q1b may need no change.
Use the actual Q1 requirements as context. Confirm these points
against the generated prose: automated tests validate the evidence and report handling,
not whether a particular live response follows every instruction.

For the final demonstration check, review three representative cases: correct code,
a partially correct answer and a compilation failure. Select the matching question and
use its actual requirements each time. Check that the advice is useful for the observed
case, does not invent requirements, contains no numerical AI ratings, and leaves marks
unchanged. Also reopen a saved report and check its download. Record what was actually
tested; these examples do not establish accuracy for every student or future response.

## What to record

Record the submitted application commit/version, provider, model, displayed reasoning setting, configuration above,
sample filenames, selected task/student/question, the exact context, input hash and generation time.
The report already records the provider, model, prompt version, input hash and timestamp. Keep
the grading outputs and the generated report together for comparison.

The displayed **Preview hash** binds Groq, the selected model, reasoning setting and output
budget to the evidence. Changing any of these after preview requires a fresh preview.
Changing only the model configuration does not require restarting Javelit, because the
backend reloads it for each operation. After a backend-only rebuild with `compile.bat`,
preview again; each operation starts a fresh backend JVM. Environment changes require
restarting from the shell with the key, and frontend code changes may require a restart.
After the v5 upgrade, create a fresh preview and confirm `Prompt version: grading-assistant-v5`.
Prompt versions intentionally produce different input hashes, even for identical task data.
Previously saved v1–v4 reports remain readable with their original text.

## Small model comparison

For the professor's walkthrough, GPT-OSS 120b is the recommended candidate to evaluate
next, with Qwen retained as an optional comparison. Groq lists both GPT-OSS models as
production models and Qwen as a preview model that may be discontinued at short notice
(checked 2026-10-29). All three support strict JSON schema. This is a lifecycle reason to
prefer GPT-OSS, not proof of better advice: the saved reports show mistakes from both.
Sources: [Groq model catalogue](https://console.groq.com/docs/models) and
[structured outputs](https://console.groq.com/docs/structured-outputs).

First evaluate v5 with the current `openai/gpt-oss-120b` profile and the assessment context
used for the latest saved report. For an optional model comparison, change only `ai.model`
to `qwen/qwen3.8-27b` or `openai/gpt-oss-20b`, then preview again. Keep the run, task,
context and budgets identical. No additional integration or new key is needed. Record
each model's reasoning setting and confirm project access. A successful call does not
establish report accuracy.

Generate one **Class review** per model from the same saved run, context and
unchanged budgets. Preview again after changing `ai.model`; confirm the **Input hash**
matches across models using the same prompt version. Rename downloaded copies by model.
Compare the relevance, usefulness and clarity of the suggested checks. The Java observations
should match across models; the AI should not recount them or generalise samples inside
its advice. Do not treat the number of checks or report length as quality. Record failed
or incomplete generations as well as successful ones.

Qwen now uses reasoning `none` to keep the 3,000-token completion budget for its JSON
answer; GPT-OSS uses `low`. Record this difference alongside the model comparison. A
previous Qwen JSON-validation failure mentioned the completion limit; hidden reasoning
still used tokens. The user's saved report on 2026-10-29 confirms a successful live Qwen
generation with reasoning disabled; one success does not establish reliability or better
report quality. Prepare a fresh preview after a prompt or settings change.

On 2026-10-26 the user generated v1 reviews for 20b and 120b from run `20261021-101031`.
That historical run contains seven entries, including `T2`, and is separate from the six-file
exercise above. The saved payloads were identical, but both models made factual errors
about Q1b and Q3 successes. 120b additionally called four compilation events four students.
The user reported these approximate Groq Console measurements:

| Model | Input tokens | Output tokens | Total |
| --- | ---: | ---: | ---: |
| `openai/gpt-oss-20b` | 3.6k | 1.4k | 5.0k |
| `openai/gpt-oss-120b` | 3.6k | 1.2k | 4.8k |

The app did not collect these measurements automatically. They establish similar usage
for this pair only, not a general model ranking. The v2 factual summaries and clearer prompt
addressed counting mistakes, but the subsequent live 120b and Qwen reports still contained
unsupported advice. Compare models using the same prompt version and input hash; compare
prompt revisions using the same saved run, task, context and model instead.

## Check the revised advice

The latest v4 report with assessment context gave more relevant actions, but its
model-written explanations still misstated counts and treated failure samples as all
students' results. In v5, the model returns only up to four `findings`, each containing
`evidence_ids` and a `next_step`. Java writes the summary, titles, per-check observations
and fixed limitations. Historical reports retain their original text.

For a focused comparison with the latest saved v4 report:

1. Choose saved run `20261021-101031` and **Class review**. This is the historical
   seven-entry run, separate from the six-file clean-package exercise above.
2. Keep `openai/gpt-oss-120b`, reasoning `low`, the 3,000-token output limit and the
   48,000-character input limit. Paste the same Q1–Q3 context from the local file
   `output/assessment-context-is442.txt` into **Assessment context (optional)**. That file
   belongs to this development workspace; include an approved copy separately if needed
   for submission rather than assuming ignored output files accompany a clean checkout.
3. Preview again. Confirm `grading-assistant-v11`, all 45 evidence records and zero omitted
   records. Compare the context and task data with the saved v4 review. The input hash
   changes with the prompt version even when the task data is identical.
4. Generate once, download the report, and keep the earlier v4 report for comparison.
   Check that each action is useful alongside its Java observations and follows the
   supplied question requirements.

Assess the new report against:

| Check | Expected advice |
| --- | --- |
| Structure and usefulness | Java supplies the observations; AI supplies practical checks. A suggestion should not repeat counts, assert a diagnosis or claim test expectations are absent when supplied. |
| Q1a | Check case-insensitive letter uniqueness and the required output order. The three tests have 10 passed, 8 failed and 3 not-run observations altogether; these are not counts of distinct students. |
| Q1b | Check the required even-integer sum against 6, 2 and 20. Each test has three passes, three failures and one not run; a failure sample of -1 is not everybody's output. Do not suggest null or an exception for the required primitive int result. |
| Q2a tests 1 and 2 | Five/four passed, zero failed and two/three not run. Do not claim the reduced pass count proves logic failures. |
| Q2b | Check the requested course's GPA, first-occurrence tie handling, Name-GPA return format and required DataException cases. Empty sample lists mean no sample was supplied, not that the program produced no output. |
| Q3 | Check area <= 1000, descending area, descending perimeter for ties, and use of ShapeComparator. Do not infer that the same students failed every test from aggregate counts. |
| Compilation and submission warnings | Four compilation events affect two students. Treat possible links between warnings and failures as hypotheses, with a check to confirm them. |
| Samples and causes | An example output does not describe every student's result or prove why the code behaved that way. |

The context was prepared from the actual question requirements. Class review uses aggregate
results; student reviews include complete available retained Java files for one selected question. The structure
prevents AI from replacing Java's factual sections, but descriptive feedback can still be
mistaken. Check it against the question and cited code. The current prompt still requires
a live, instructor-reviewed evaluation; old successful calls do not verify a new prompt.

## Acceptance checklist

The purpose is repeatable inputs and a repeatable workflow. AI wording and suggested
next steps may differ on another call, even with the same model and inputs. Provider
availability and quotas also remain external dependencies. Do not assess success by
requiring an exact text match to an earlier answer.

Before handing over the submission, the team should record actual results for:

- [ ] A clean extracted package launches on the evaluation machine.
- [ ] The six sample marks match the table.
- [ ] Preview works with no API key and makes no network request.
- [ ] With the evaluation key, Groq returns a report for the inspected preview.
- [ ] A team member checks the report's claims and limitations against the sample evidence.
- [ ] Correct, partial and compilation-failure examples receive useful descriptive feedback without numerical AI ratings.
- [ ] Download and reopening work; the marks CSV remains unchanged.
- [ ] The guide identifies the exact tested commit/model and the key's agreed active period.

These are acceptance checks to perform, not claimed results. Automated tests use
synthetic responses from a localhost server and never prove that a real key/model works.

## If generation fails

| Result | Next step |
| --- | --- |
| `GROQ_API_KEY` is not set | Stop the app, set the variable in the same shell, and relaunch. Preview and grading still work. |
| HTTP 400 | Rebuild the backend with `compile.bat`, preview again and verify the model/settings. Qwen uses reasoning `none` with a JSON-compatible format. `json_validate_failed` mentioning `max_completion_tokens` suggests budget pressure but does not prove it. If it still fails, record the safe type/code/parameter labels for review. No automatic retry or budget increase is made. |
| HTTP 401 or 403 | Ask the team to check the key and project/model permissions. Do not paste the key into the UI or an error report. |
| HTTP 429 | Check the account's remaining quota/reset time and wait before a deliberate retry. Creating another key does not create another organisation quota. |
| HTTP 413 | The request is too large. Student feedback now reviews one question at a time; keep optional context specific to that question. If it still fails, shorten that context or check provider limits. Raising the local character limit or repeatedly retrying the same input will not fix it. |
| Timeout or transport error | Check internet access and provider availability, then retry deliberately. No automatic retry or provider switch occurs. |
| Incomplete or invalid response | No report is saved. Keep the grading result and let the team review model/settings before retrying. |

For the code walkthrough, see the small class-responsibility table in
[AI_ASSISTANCE.md](AI_ASSISTANCE.md#saved-reports-and-implementation). The same
`AiReviewService` serves Javelit through `AiReviewJob`; the deterministic grader never calls AI.
