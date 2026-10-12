# Java Auto-Grader

Grades a batch of student Java submissions against the course tester files. It
unzips and tidies each submission, compiles and runs every tester with a time
limit, turns the results into marks, and reports class analytics. It runs from
the command line or a desktop GUI.

## Modules

| # | Module | Owner | Package(s) | State on this branch |
|---|--------|-------|------------|----------------------|
| 1 | Submission / ZIP processor | Nhat Quang | `loader`, `validation` (arranging) | from `feat/sm-testing` |
| 2 | Validator + autocorrection | Ashley | `validation` | from `feat/sm-testing` |
| 3 | Compiler + tester manager | Swee Min | `compile` | from `feat/sm-testing` |
| 4 | Execution + timeout manager | Eileen | `execution` | skeleton: `TestExecutor` interface + working baseline |
| 5 | **Grading engine + analytics** | **Kellysia** | **`grading`, `analytics`** | **complete, with self-test** |
| 6 | Report + configuration + main controller | Tristan | `report`, `config`, `pipeline` | `pipeline` is a working skeleton |
| - | User interfaces | - | `ui.cli`, `ui.gui` | CLI + Swing GUI over the pipeline |

Shared data types live in `model`. `ExecutionResult` / `ExecutionStatus` are the
contract between execution (module 4) and grading (module 5).

```
student .zip files
  -> loader + validation   arrange into output/arranged/<user>/Q1, Q2, ...   (modules 1, 2)
  -> execution             copy each question folder to a sandbox, javac, run tester with timeout   (3, 4)
  -> grading               parse tester output, apply marking rules, StudentResult per student      (5)
  -> analytics             class statistics, distribution, question difficulty                     (5)
  -> ResultStore           output/results/<run>/scores.csv, parts.csv, tests.csv, raw/              (5)
  -> CLI / GUI / CSV
```

## Running it

Needs a JDK 17 or newer (`javac` on the PATH). Run everything from the project folder.

| | Windows | macOS / Linux |
|---|---|---|
| Interactive menu | `grade.bat` | `./grade.sh` |
| Grade everything | `grade.bat run` | `./grade.sh run` |
| GUI | `grade-gui.bat` | `./grade-gui.sh` |
| Self-test | `test-grading.bat` | `./test-grading.sh` |

Each script compiles first. The original arrangement-only pipeline is still `run.bat`.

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
  export <file.csv>    write a run's marks sheet
  gui                  open the GUI

  -c, --config <file>       config file (default app/backend/config/app.properties)
  -s, --submissions <path>  folder of student .zip files, or one .zip containing them
  -t, --testers <path>      tester folder or .zip (default: search for tester.folder)
  -r, --results <dir>       where runs are saved
      --run <id>            saved run to read (default: latest)
      --section <name>      only include this section in analytics
  -v, --verbose             show every sub-question while grading
```

Exit codes: 0 success, 1 failure, 2 bad usage.

### GUI

- **Inputs**: submissions and testers can be typed, browsed, or dragged onto the window
  (a folder or `.zip`; anything named like "tester" goes to Testers; several student zips are gathered
  into one folder). The latest saved run opens automatically.
- **Grade submissions** runs in the background with a progress bar and **Cancel**.
- **Overview**: headline numbers, score histogram with a fitted normal curve and mean/median
  markers, key findings, section comparison.
- **Students**: sortable, searchable class list; select a student to see each sub-question,
  every test case (expected vs actual) and the raw tester output.
- **Questions**: difficulty and discrimination for each question and sub-question, a facility
  chart, and pass rates per test case.
- **Section** filter applies to all three tabs. **Export marks CSV** saves the marks sheet.

## Grading rules

Each tester (`Q1aTester.java`) grades one sub-question (`Q1a`), and sub-questions add up to
their question (`Q1`). The maximum for a tester is read from its source (the sum of
`score += n`), so it is known even when a student's code does not compile.

| What happened | Marks | Status |
|---|---|---|
| Tester finished and printed its score | that score, clamped to 0..max | Full marks / Partial / Zero |
| Score disagrees with the number of `Passed` lines | the printed score; flagged for review | |
| Timed out or crashed part-way | passed tests x (max / tests) with partial credit on, else 0 | Timed out / Runtime error |
| Exited without printing a score (`System.exit`) | as above | Runtime error |
| Did not compile | 0, first compiler error recorded | Compile error |
| Question folder or source file missing | 0 | Missing |

Then question marks are multiplied by any configured weight, configured penalties for
submission problems are deducted, and the total never goes below 0. A student is flagged for
review when any sub-question was not graded normally, a score looked inconsistent, or the
arrangement step found a problem it could not fix.

## Analytics

| Measure | Meaning |
|---|---|
| Mean, median, std dev, quartiles, mode | of total marks; std dev is the population form |
| Skewness | negative: a tail of low scores; positive: a tail of high scores |
| Distribution | histogram of percentages with the counts a normal curve of the same mean/SD predicts |
| Facility | mean mark / max mark (0-1, higher is easier): Easy >= 0.85, Moderate >= 0.6, Hard >= 0.35 |
| Discrimination | facility in the top 27% of the class minus the bottom 27% (>= 0.4 good, < 0 suspicious) |
| Test-case pass rate | share of students whose code reached a test and passed it |
| Rank, percentile, z-score | per student; tied totals share a rank |
| Pass rate / at risk | at or above / below `analytics.pass.percent` |

## Configuration

`app/backend/config/app.properties` holds the arrangement settings plus:

```properties
results.dir=output/results               # one folder per graded run
roster.file=app/backend/config/roster.csv # username,section for section filtering (optional)
grading.partial.credit=true              # credit passed tests when a tester times out or crashes
# grading.max.Q1a=3                      # override a tester's maximum
# grading.weight.Q3=2                    # weight a question in the total
# grading.penalty.MISSING_HEADER=0.5     # deduct per submission problem (AnomalyType names)
tester.timeout.seconds=3                 # per tester run
compile.timeout.seconds=30
execution.threads=4                      # students graded in parallel
execution.max.output.kb=512
analytics.histogram.bins=10
analytics.pass.percent=50
```

## Saved runs

`output/results/<yyyyMMdd-HHmmss>/`

- `scores.csv`: the marks sheet, one row per student (sub-questions, question totals, penalty, total, %, flags)
- `parts.csv`: one row per student per sub-question (status, marks, remarks)
- `tests.csv`: one row per test case (outcome, expected, actual)
- `raw/<user>/<part>.txt`: tester output kept for review

Text that looks like a spreadsheet formula is prefixed with `'` so opening the CSV in Excel
cannot run anything a student printed.

## Tests

`test-grading.bat` / `./test-grading.sh` compiles `app/backend/src` with `app/backend/test` and
runs `grading.GradingSelfTest`: tester-output parsing, tester inspection (including the real
course testers), every grading rule, statistics, histogram and analytics maths, CSV and result
round trips, and the executor against real JVMs (compile error, infinite loop, `System.exit`).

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
  pipeline/     GradingPipeline controller
  report/       arrangement report
  ui/cli/       command line
  ui/gui/       Swing GUI
app/backend/test/grading/GradingSelfTest.java
app/backend/config/app.properties, roster.csv
data/           sample submissions and testers
output/         generated (git-ignored)
```
