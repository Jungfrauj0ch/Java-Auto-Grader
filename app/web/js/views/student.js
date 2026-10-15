/**
 * #/students/:username: one student's result in the selected run: totals, flags, penalties,
 * then every question, sub-question and test case. Expected/actual values and the raw tester
 * output only appear when the server sent them (VIEW_TEST_DETAILS); all of it is text the
 * student's program printed, so it is rendered strictly as text.
 */
import { api, path } from '../api.js';
import { h, replace, fmtNum, fmtPct, fmtRunId, isNum, sameId, plural } from '../dom.js';
import { link } from '../router.js';
import { state, can, currentRun } from '../state.js';
import { card, pageHeader, skeleton, statusPill, outcomeBadge, button, showText, toastError, icon } from '../ui.js';
import { meter } from '../charts.js';
import { getRun, requireRun, runSubtitle, sectionName, kpi, kpiRow } from './common.js';

export async function render(ctx) {
    const username = ctx.params.username || '';
    const runId = requireRun(ctx, username);
    if (!runId) {
        return;
    }
    const back = h('a', { class: 'back-link', href: '#/students' }, icon('arrowLeft'), h('span', null, 'All students'));
    replace(ctx.main, back, pageHeader(username, runSubtitle()), skeleton());

    const [detail, run] = await Promise.all([
        api.get(path('runs', runId, 'students', username)),
        getRun(runId).catch(() => null),
    ]);
    if (!ctx.alive()) {
        return;
    }

    const run0 = currentRun();
    const header = pageHeader(detail.username || username,
        [detail.section ? sectionName(detail.section) : null, run0 ? 'Run ' + fmtRunId(run0.runId) : null].filter(Boolean).join(' · '),
        neighbours(run, detail.username || username));

    const percentTone = Array.isArray(detail.flags) && detail.flags.length ? 'warn' : 'primary';
    const summary = kpiRow(
        kpi('Total', fmtNum(detail.total, 2) + ' / ' + fmtNum(detail.maxTotal, 2), 'Marks after penalties'),
        kpi('Percent', fmtPct(detail.percent), null, meter(isNum(detail.percent) ? detail.percent / 100 : null, percentTone)),
        kpi('Penalty', detail.penalty ? fmtNum(-Math.abs(detail.penalty), 2) : 'None',
            Array.isArray(detail.penaltyReasons) && detail.penaltyReasons.length ? plural(detail.penaltyReasons.length, 'reason') : null),
        kpi('Flags', fmtNum(Array.isArray(detail.flags) ? detail.flags.length : 0, 0),
            Array.isArray(detail.flags) && detail.flags.length ? 'Check before releasing marks' : 'Nothing flagged'));

    const showDetails = detail.canViewTestDetails === true && can('VIEW_TEST_DETAILS');
    const questions = Array.isArray(detail.questions) ? detail.questions : [];
    replace(ctx.main, back, header, summary,
        notesCard(detail),
        questions.length
            ? h('div', { class: 'stack-gap' }, questions.map((q) => questionCard(q, { runId, username: detail.username || username, showDetails })))
            : h('p', { class: 'muted' }, 'No questions were graded for this student.'));
}

/** Previous / next student links, following the class table's default order. */
function neighbours(run, username) {
    if (!run || !Array.isArray(run.students)) {
        return null;
    }
    const rows = run.students
        .filter((s) => !state.section || sameId(s.section, state.section))
        .map((s) => s.username)
        .sort((a, b) => String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: 'base' }));
    const index = rows.indexOf(username);
    if (index < 0 || rows.length < 2) {
        return null;
    }
    const prev = index > 0 ? rows[index - 1] : null;
    const next = index < rows.length - 1 ? rows[index + 1] : null;
    return h('div', { class: 'pager' },
        prev ? h('a', { class: 'button button-secondary button-small', href: link('students', prev), 'aria-label': 'Previous student: ' + prev },
            icon('chevronLeft'), h('span', null, 'Previous')) : null,
        h('span', { class: 'pager-text' }, (index + 1) + ' of ' + rows.length),
        next ? h('a', { class: 'button button-secondary button-small', href: link('students', next), 'aria-label': 'Next student: ' + next },
            h('span', null, 'Next'), icon('chevronRight')) : null);
}

function notesCard(detail) {
    const flags = Array.isArray(detail.flags) ? detail.flags : [];
    const reasons = Array.isArray(detail.penaltyReasons) ? detail.penaltyReasons : [];
    if (flags.length === 0 && reasons.length === 0) {
        return null;
    }
    return card({ title: 'Flags and penalties', className: 'card-notes' },
        flags.length ? h('ul', { class: 'note-list' }, flags.map((f) => h('li', { class: 'note note-warn' }, icon('flag'), h('span', null, f)))) : null,
        reasons.length ? h('ul', { class: 'note-list' }, reasons.map((r) => h('li', { class: 'note note-bad' }, icon('minus'), h('span', null, r)))) : null);
}

function questionCard(q, options) {
    const parts = Array.isArray(q.parts) ? q.parts : [];
    const full = isNum(q.awarded) && isNum(q.maxMarks) && q.awarded >= q.maxMarks;
    return card({
        title: q.question,
        subtitle: isNum(q.weight) && q.weight !== 1 ? 'Weight ×' + fmtNum(q.weight, 2) : null,
        actions: h('span', { class: ['marks', full ? 'is-full' : ''] }, fmtNum(q.awarded, 2), h('span', { class: 'of' }, ' / ' + fmtNum(q.maxMarks, 2))),
        className: 'question-card',
    }, parts.length ? parts.map((p) => partBlock(p, options)) : h('p', { class: 'muted' }, 'No sub-questions.'));
}

function partBlock(part, { runId, username, showDetails }) {
    const tests = Array.isArray(part.testCases) ? part.testCases : [];
    const remarks = Array.isArray(part.remarks) ? part.remarks : [];
    // The server omits expected/actual entirely for users without VIEW_TEST_DETAILS.
    const hasValues = showDetails && tests.some((t) => 'expected' in t || 'actual' in t);
    const rawButton = showDetails && part.hasRawOutput === true
        ? button('View tester output', {
            kind: 'secondary', small: true, iconName: 'file',
            onClick: () => openRaw(runId, username, part),
        })
        : null;

    const details = h('details', { class: 'part', open: part.status !== 'FULL_MARKS' },
        h('summary', { class: 'part-summary' },
            h('span', { class: 'part-name' }, part.part),
            part.testerName ? h('span', { class: 'part-tester' }, part.testerName) : null,
            statusPill(part.status, part.statusLabel),
            h('span', { class: 'part-tests' }, isNum(part.totalTests) && part.totalTests > 0
                ? fmtNum(part.passedTests, 0) + '/' + fmtNum(part.totalTests, 0) + ' tests' : ''),
            h('span', { class: 'marks' }, fmtNum(part.awarded, 2), h('span', { class: 'of' }, ' / ' + fmtNum(part.maxMarks, 2)))),
        h('div', { class: 'part-body' },
            remarks.length ? h('ul', { class: 'remarks' }, remarks.map((r) => h('li', null, r))) : null,
            tests.length ? testTable(tests, hasValues, part.part) : h('p', { class: 'muted small' }, 'No test cases were recorded for this sub-question.'),
            rawButton ? h('div', { class: 'part-actions' }, rawButton) : null));
    return details;
}

function testTable(tests, hasValues, partName) {
    return h('div', { class: 'table-wrap' },
        h('table', { class: 'data-table compact tests-table' },
            h('caption', { class: 'sr-only' }, 'Test cases for ' + partName),
            h('thead', null, h('tr', null,
                h('th', { scope: 'col', class: 'num' }, '#'),
                h('th', { scope: 'col' }, 'Test'),
                h('th', { scope: 'col' }, 'Outcome'),
                h('th', { scope: 'col' }, 'Detail'),
                hasValues ? h('th', { scope: 'col' }, 'Expected') : null,
                hasValues ? h('th', { scope: 'col' }, 'Actual') : null)),
            h('tbody', null, tests.map((t) => h('tr', { class: 'outcome-row-' + String(t.outcome || '').toLowerCase() },
                h('td', { class: 'num' }, fmtNum(t.number, 0)),
                h('td', { class: 'cell-wrap' }, h('code', { class: 'code-inline' }, t.description || '')),
                h('td', null, outcomeBadge(t.outcome, t.outcomeLabel)),
                h('td', { class: 'cell-wrap' }, t.detail || ''),
                hasValues ? h('td', { class: 'cell-wrap' }, valueCell(t.expected)) : null,
                hasValues ? h('td', { class: 'cell-wrap' }, valueCell(t.actual, t.outcome !== 'PASSED')) : null)))));
}

function valueCell(value, differs) {
    if (value === undefined || value === null || value === '') {
        return h('span', { class: 'muted' }, '—');
    }
    return h('code', { class: ['code-value', differs ? 'is-different' : ''] }, String(value));
}

async function openRaw(runId, username, part) {
    try {
        const raw = await api.get(path('runs', runId, 'students', username, 'raw', part.part));
        showText('Tester output · ' + (raw.part || part.part), raw.rawOutput,
            (raw.testerName || part.testerName || 'The tester') + ' printed this while running ' + username
            + '’s code. It is shown exactly as text.');
    } catch (error) {
        toastError(error);
    }
}
