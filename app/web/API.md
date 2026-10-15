# Web dashboard API

The dashboard is a single-page app (`app/web`) served by `ui.web.WebServer` on `127.0.0.1`
(`web.port`, default 8090). Every request below is answered by the same server; there are no
third-party services. Access is enforced on the server by `rbac.AccessPolicy` for every request;
what the browser hides is only a convenience.

## Conventions

- JSON in and out, UTF-8. `NaN`/`Infinity` and unavailable numbers are `null`.
  Times are ISO-8601 strings (`2026-10-15T09:30:00` for run times, `...Z` for instants).
- Responses carry `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`.
- Errors: `{"error": {"status": 403, "code": "forbidden", "message": "Readable sentence."}}`

| status | code | when |
|---|---|---|
| 400 | `bad_request` | malformed JSON, missing field, invalid value |
| 401 | `unauthenticated` | no or expired session |
| 401 | `invalid_credentials` | wrong username or password (same message for both) |
| 403 | `forbidden` | role lacks the permission, or the section/student is outside the user's scope |
| 403 | `csrf` | missing or wrong `X-CSRF-Token`, or a cross-site `Origin` |
| 404 | `not_found` | unknown run, student, job, path |
| 405 | `method_not_allowed` | |
| 409 | `conflict` | a grading job is already running; last-admin protection |
| 413 | `too_large` | request body over 16 KiB |
| 429 | `locked` | too many failed sign-ins for that username (try again in a few minutes) |
| 500 | `server_error` | unexpected failure (details only in the server console) |

### Session and CSRF

- `POST /api/login` sets cookie `AG_SESSION` (`HttpOnly; SameSite=Strict; Path=/`).
- Every state-changing request (`POST`, `PUT`, `DELETE`) other than `/api/login` must send header
  `X-CSRF-Token` equal to the `csrfToken` from `/api/login` or `/api/me`.
- When the `Origin` header is present it must be `http://<host>:<port>` of the server.
- Sessions expire after `rbac.session.minutes` of inactivity; the next request returns 401.

### Common objects

```jsonc
// UserView
{ "username": "ta.g1", "displayName": "Teaching Assistant - G1", "role": "TA",
  "roleLabel": "Teaching assistant", "allSections": false, "sections": ["G1"], "active": true }

// StatsView (analytics.Statistics)
{ "count": 7, "mean": 7.57, "median": 10, "min": 0, "max": 20, "stdDev": 7.01,
  "q1": 0.5, "q3": 11, "iqr": 10.5, "skewness": 0.37, "modes": [0, 10] }

// HistogramView (percentages 0..100)
{ "bins": [ { "label": "0-10", "start": 0, "end": 10, "count": 3, "expected": 1.8 } ],
  "total": 7, "maxCount": 3, "maxExpected": 1.9 }

// TestCaseStatView
{ "part": "Q2b", "number": 2, "label": "Q2b test 2", "description": "getTopStudent(...)",
  "attempts": 6, "passed": 1, "passRate": 0.17 }

// ItemView (question or sub-question)
{ "name": "Q1a", "question": "Q1", "isPart": true, "maxMarks": 3, "mean": 1.43, "median": 1,
  "stdDev": 1.4, "facility": 0.48, "difficulty": "Hard", "discrimination": 1.0,
  "discriminationQuality": "Good", "fullMarksRate": 0.43, "zeroRate": 0.43,
  "statusCounts": { "FULL_MARKS": 3, "PARTIAL": 1, "ZERO": 2, "TIMEOUT": 0, "RUNTIME_ERROR": 0,
                    "COMPILE_ERROR": 1, "MISSING": 0, "NOT_GRADED": 0 },
  "testCases": [ /* TestCaseStatView */ ] }

// StudentRow (class table)
{ "username": "2023-2024-fen.lai.2022", "section": "G1", "total": 10, "maxTotal": 20,
  "percent": 50.0, "penalty": 0, "needsReview": true, "flagCount": 2,
  "questions": { "Q1": 1, "Q2": 9, "Q3": 0 } }

// JobView
{ "id": "job-3", "state": "RUNNING", "stage": "Running testers", "done": 17, "total": 35,
  "message": "2023-2024-chee.teo.2022 Q2bTester", "startedBy": "prof.lim",
  "startedAt": "2026-10-15T09:30:00Z", "finishedAt": null, "runId": null, "error": null }
```

`state` is one of `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`.

## Endpoints

Permission names are `rbac.Permission` values. "Scoped" means the response contains only
students and sections inside the user's `rbac.AccessScope`; students the roster left
`Unassigned` appear only for users covering every section.

### Public

| Method & path | Response |
|---|---|
| `GET /api/public` | `{"appName": "Java Auto-Grader", "course": "IS442", "demoLogins": true, "demoPassword": "..." , "demoAccounts": [ {"username","displayName","role","roleLabel","scope": "All sections" } ]}`. `demoPassword`/`demoAccounts` only when `web.demo.logins=true`; otherwise `demoLogins:false` and an empty list. |
| `POST /api/login` `{"username","password"}` | `200 {"user": UserView, "csrfToken": "..."}` + cookie. `401 invalid_credentials`, `429 locked`. |

### Signed in (any role)

| Method & path | Permission | Response |
|---|---|---|
| `POST /api/logout` | session | `{"ok": true}`, clears the cookie |
| `GET /api/me` | session | `{"user": UserView, "csrfToken", "permissions": ["VIEW_RUNS", ...], "scope": {"allSections", "sections": [...], "selfOnly"}, "sessionExpiresAt"}` |
| `GET /api/permissions` | session | `{"permissions": [{"name","description"}], "roles": [{"name","label","permissions": [...]}]}` (role matrix for display) |
| `GET /api/sections` | VIEW_SECTIONS | `{"courses": [{"code": "IS442", "sections": [{"id","title","course","professors": [{"username","displayName"}], "tas": [...], "students": 3 or null, "meanPercent": 55.0 or null}]}]}`. Staff see their scoped sections; a student sees only their own section. `students`/`meanPercent` come from the latest run and only for users with VIEW_CLASS_RESULTS. |
| `GET /api/runs` | VIEW_RUNS | `{"runs": [{"runId","createdAt","students": n, "sections": [...], "source": "..." or null, "latest": bool}]}`, newest first. `source` only for all-sections users. A student gets only runs that contain them (`students` = 1, `sections` = their own). |
| `GET /api/runs/{runId}` | VIEW_CLASS_RESULTS | `{"runId","createdAt","questions": [{"name","maxMarks"}], "parts": [{"name","question","maxMarks"}], "sections": [...visible], "students": [StudentRow]}` (scoped) |
| `GET /api/runs/{runId}/analytics?section=G1` | VIEW_ANALYTICS | `{"section": "G1" or null, "students", "maxTotal", "passPercent", "passRate", "totals": StatsView, "percents": StatsView, "histogram": HistogramView, "questions": [ItemView], "parts": [ItemView], "hardestTests": [TestCaseStatView x5], "atRisk": [{"username","section","total","percent"}], "sections": [{"section","count","mean","median","stdDev"}], "statusTotals": {...}}`. Computed over the scoped students; `section` outside scope gives 403. `sections` lists only visible sections (percent statistics). |
| `GET /api/runs/{runId}/students/{username}` | VIEW_CLASS_RESULTS + student in scope | StudentDetail (below) |
| `GET /api/runs/{runId}/students/{username}/raw/{part}` | VIEW_TEST_DETAILS + student in scope | `{"part","testerName","rawOutput"}` |
| `GET /api/me/results` | VIEW_OWN_RESULT | `{"results": [{"runId","createdAt","student": StudentDetail, "class": {"students","meanPercent","medianPercent"}}]}`, newest first. No other student's data. |
| `GET /api/runs/{runId}/diagnostics` | VIEW_DIAGNOSTICS | `{"available": bool, "outcome", "coverage", "summary": "...", "severityCounts": {"ERROR": n, "WARNING": n, "INFO": n}, "codeCounts": {...}, "entries": [{"index": 1, "stage","code","severity","student","question","part","tester","detail","evidence": ["stdout","stderr"]}]}`. Scoped: entries for students outside scope are removed; run-level entries only for all-sections users. |
| `GET /api/runs/{runId}/diagnostics/{index}` | VIEW_DIAGNOSTIC_EVIDENCE | `{"index", "details": "full text including evidence"}` (index into the scoped list above) |
| `GET /api/runs/{runId}/export/marks.csv?section=G1` | EXPORT_MARKS | `text/csv` attachment of the scoped marks sheet (same columns as `scores.csv`) |
| `GET /api/runs/{runId}/export/scoresheet` | EXPORT_COURSE_SCORESHEET + every section | Preview of filling the course template (`scoresheet.template`) from the whole run: `{"runId", "template": "file.csv", "problem": null, "rows", "matched", "changeCount", "changes": [{"row","username","before","after"}], "warningCount", "warnings": ["..."], "conflictCount", "conflicts": ["..."], "canExport"}`. Lists hold at most 200 items; the counts are complete. A missing or unreadable template gives `200` with only `runId`, `template` (file name or null), `problem` (what to fix) and `canExport: false`. The template is re-read on every request. |
| `POST /api/runs/{runId}/export/scoresheet` `{}` | EXPORT_COURSE_SCORESHEET + every section | `text/csv` attachment `course-scoresheet-<runId>.csv`: the template with blank marks filled from the run, after the same reconciliation as the preview. `409` when there is no usable template or the preview has conflicts. The server keeps no copy and never changes the template. |
| `GET /api/jobs` | RUN_GRADING | `{"current": JobView or null, "jobs": [JobView]}` (last 10) |
| `POST /api/jobs` `{}` | RUN_GRADING | `202 {"job": JobView}`; grades the configured `submissions.dir` with the configured testers. `409` if a job is running. |
| `GET /api/jobs/{id}?after=0` | RUN_GRADING | `{"job": JobView, "events": [{"seq": 1, "type": "stage" or "progress" or "log" or "warn" or "graded", "text": "..."}], "next": 12}` |
| `POST /api/jobs/{id}/cancel` | CANCEL_GRADING | `{"job": JobView}`; `409` once saving has started or the job has finished |

StudentDetail:

```jsonc
{ "username": "2023-2024-fen.lai.2022", "section": "G1", "total": 10, "maxTotal": 20, "percent": 50.0,
  "penalty": 0, "penaltyReasons": [], "flags": ["Q3: Compile error - ..."],
  "canViewTestDetails": true,
  "questions": [ { "question": "Q1", "weight": 1, "awarded": 1, "maxMarks": 6,
      "parts": [ { "part": "Q1a", "testerName": "Q1aTester", "awarded": 1, "maxMarks": 3,
          "status": "PARTIAL", "statusLabel": "Partial", "passedTests": 1, "totalTests": 3,
          "remarks": ["1/3 tests passed"], "hasRawOutput": true,
          "testCases": [ { "number": 1, "description": "getIsogramWords([alice, ben, cathy])",
              "outcome": "PASSED", "outcomeLabel": "Passed", "detail": "",
              "expected": "[alice, ben, cathy]", "actual": "[alice, ben, cathy]" } ] } ] } ] }
```

`expected`, `actual` and `hasRawOutput` are present only with VIEW_TEST_DETAILS (students never
receive them: they would reveal the answer key).

### Administration

| Method & path | Permission | Request / response |
|---|---|---|
| `GET /api/admin/users` | MANAGE_USERS | `{"users": [UserView], "roles": [{"name","label"}], "sections": [{"id","title","course"}]}` (never password hashes) |
| `POST /api/admin/users` | MANAGE_USERS | `{"username","displayName","role","allSections","sections": [...],"password"}` gives `201 {"user"}`. Password at least 8 characters. |
| `PUT /api/admin/users/{username}` | MANAGE_USERS | `{"displayName","role","allSections","sections","active"}` gives `{"user"}`. Changes apply to that user's next request. Cannot deactivate or demote the last active admin, or deactivate yourself (`409`). |
| `POST /api/admin/users/{username}/password` | MANAGE_USERS | `{"password"}` gives `{"ok": true}`; signs that user out everywhere |
| `GET /api/admin/audit?limit=100` | VIEW_AUDIT_LOG | `{"events": [{"at","user","action","target","outcome"}]}`, newest first |

## Static files

Everything outside `/api/` is served from `web.static.dir` (`app/web`); `/` serves `index.html`.
Paths are normalised and must stay inside that folder. Responses carry
`Content-Security-Policy: default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'`,
so the app uses no inline scripts, inline `style` attributes or event-handler attributes.
