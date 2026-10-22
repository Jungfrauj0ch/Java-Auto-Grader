/**
 * #/me (students): "My results". The latest result (or the run chosen with ?run=) as a
 * headline, compared with the class mean and median, then every question, sub-question and
 * test outcome. Students never receive expected/actual values, and none are shown here.
 */
import { api } from '../api.js';
import { h, replace, fmtNum, fmtPct, fmtRunId, isNum, plural } from '../dom.js';
import { state } from '../state.js';
import { card, pageHeader, skeleton, statusPill, outcomeBadge, icon } from '../ui.js';
import { comparisonTrack, meter } from '../charts.js';
import { noRunsState, sectionName } from './common.js';

export async function render(ctx) {
    const name = state.me ? (state.me.user.displayName || state.me.user.username) : '';
    const header = pageHeader('My results', name ? 'Signed in as ' + name : null);
    replace(ctx.main, header, skeleton());
    const body = await api.get('/api/me/results');
    if (!ctx.alive()) {
        return;
    }
    const results = Array.isArray(body.results) ? body.results.filter((r) => r && r.student) : [];
    if (results.length === 0) {
        replace(ctx.main, header, noRunsState());
        return;
    }
    const wanted = ctx.query.get('run');
    const index = Math.max(0, results.findIndex((r) => r.runId === wanted));
    const result = results[index];
    const previous = results[index + 1] || null;

    replace(ctx.main, header,
        h('div', { class: 'grid grid-wide-narrow' },
            headline(result, previous, index === 0),
            historyCard(results, index)),
        notes(result.student),
        h('h2', { class: 'section-heading' }, 'Question by question'),
        h('div', { class: 'stack-gap' }, (result.student.questions || []).map((q) => questionBlock(q))));
}

function headline(result, previous, isLatest) {
    const s = result.student;
    const cls = result.class || {};
    const diff = isNum(s.percent) && isNum(cls.meanPercent) ? s.percent - cls.meanPercent : null;
    const trend = previous && isNum(previous.student.percent) && isNum(s.percent) ? s.percent - previous.student.percent : null;
    const relation = diff === null ? null
        : Math.abs(diff) < 0.05 ? 'Level with the class mean'
            : fmtNum(Math.abs(diff)) + ' points ' + (diff > 0 ? 'above' : 'below') + ' the class mean';
    return card({
        title: isLatest ? 'Latest result' : 'Result',
        subtitle: 'Run ' + fmtRunId(result.runId) + (s.section ? ' · ' + sectionName(s.section) : ''),
        className: 'headline-card',
    },
    h('div', { class: 'headline' },
        h('p', { class: 'hero-figure' }, fmtPct(s.percent)),
        h('div', { class: 'headline-side' },
            h('p', { class: 'headline-marks' }, h('strong', null, fmtNum(s.total, 2)), ' of ' + fmtNum(s.maxTotal, 2) + ' marks'),
            s.penalty ? h('p', { class: 'headline-note' }, 'Includes a penalty of ' + fmtNum(Math.abs(s.penalty), 2)) : null,
            trend !== null ? h('p', { class: ['headline-trend', trend >= 0 ? 'is-up' : 'is-down'] },
                icon(trend >= 0 ? 'trendUp' : 'trendDown'),
                h('span', null, (trend >= 0 ? '+' : '−') + fmtNum(Math.abs(trend)) + ' points since the previous run')) : null)),
    h('h3', { class: 'subhead' }, 'Compared with the class'),
    comparisonTrack([
        { label: 'You', value: s.percent, kind: 'you' },
        { label: 'Class mean', value: cls.meanPercent, kind: 'mean' },
        { label: 'Class median', value: cls.medianPercent, kind: 'median' },
    ]),
    h('p', { class: 'muted small' },
        (relation ? relation + '. ' : '') + (isNum(cls.students) ? 'Class of ' + plural(cls.students, 'student') + '.' : '')));
}

function historyCard(results, index) {
    return card({ title: 'All your runs', subtitle: plural(results.length, 'graded run') },
        h('ol', { class: 'run-history' }, results.map((r, i) => {
            const current = i === index;
            return h('li', null, h('a', {
                class: ['run-history-item', current ? 'is-current' : ''],
                href: '#/me?run=' + encodeURIComponent(r.runId),
                'aria-current': current ? 'page' : null,
            },
            h('span', { class: 'run-history-date' }, fmtRunId(r.runId), i === 0 ? h('span', { class: 'tag' }, 'latest') : null),
            h('span', { class: 'run-history-score' }, fmtPct(r.student.percent)),
            meter(isNum(r.student.percent) ? r.student.percent / 100 : null, 'primary')));
        })));
}

function notes(student) {
    const flags = Array.isArray(student.flags) ? student.flags : [];
    const reasons = Array.isArray(student.penaltyReasons) ? student.penaltyReasons : [];
    if (flags.length === 0 && reasons.length === 0) {
        return null;
    }
    return card({ title: 'Notes from grading' },
        h('ul', { class: 'note-list' },
            reasons.map((r) => h('li', { class: 'note note-bad' }, icon('minus'), h('span', null, r))),
            flags.map((f) => h('li', { class: 'note note-warn' }, icon('flag'), h('span', null, f)))));
}

function questionBlock(q) {
    const parts = Array.isArray(q.parts) ? q.parts : [];
    const ratio = isNum(q.awarded) && isNum(q.maxMarks) && q.maxMarks > 0 ? q.awarded / q.maxMarks : null;
    return card({
        title: q.question,
        actions: h('span', { class: 'marks' }, fmtNum(q.awarded, 2), h('span', { class: 'of' }, ' / ' + fmtNum(q.maxMarks, 2))),
        className: 'question-card',
    },
    meter(ratio, 'primary'),
    parts.map((p) => {
        const tests = Array.isArray(p.testCases) ? p.testCases : [];
        const remarks = Array.isArray(p.remarks) ? p.remarks : [];
        return h('details', { class: 'part', open: p.status !== 'FULL_MARKS' },
            h('summary', { class: 'part-summary' },
                h('span', { class: 'part-name' }, p.part),
                statusPill(p.status, p.statusLabel),
                h('span', { class: 'part-tests' }, isNum(p.totalTests) && p.totalTests > 0
                    ? fmtNum(p.passedTests, 0) + '/' + fmtNum(p.totalTests, 0) + ' tests passed' : ''),
                h('span', { class: 'marks' }, fmtNum(p.awarded, 2), h('span', { class: 'of' }, ' / ' + fmtNum(p.maxMarks, 2)))),
            h('div', { class: 'part-body' },
                remarks.length ? h('ul', { class: 'remarks' }, remarks.map((r) => h('li', null, r))) : null,
                tests.length
                    ? h('ul', { class: 'test-list' }, tests.map((t) => h('li', { class: 'test-item' },
                        h('span', { class: 'test-number' }, '#' + fmtNum(t.number, 0)),
                        h('span', { class: 'test-description' }, t.description || ''),
                        outcomeBadge(t.outcome, t.outcomeLabel),
                        t.detail ? h('span', { class: 'test-detail' }, t.detail) : null)))
                    : h('p', { class: 'muted small' }, 'No test cases were recorded for this part.')));
    }));
}
