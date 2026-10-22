/**
 * #/questions: item analysis for every question (with its sub-questions indented beneath it)
 * and the test-case pass rates of the selected item. The selection is kept in the hash
 * (?item=Q1a) so a link from the overview opens the right item.
 */
import { h, replace, fmtNum, fmtRate, isNum } from '../dom.js';
import { parseHash } from '../router.js';
import { state } from '../state.js';
import { card, pageHeader, skeleton, pill, emptyState } from '../ui.js';
import { barList, meter, statusMix } from '../charts.js';
import { getAnalytics, requireRun, runSubtitle, scopeLabel } from './common.js';
import { difficultyTone } from './overview.js';

const TITLE = 'Questions';

const PROBLEMS = [
    ['COMPILE_ERROR', 'compile error'],
    ['RUNTIME_ERROR', 'runtime error'],
    ['TIMEOUT', 'timeout'],
    ['MISSING', 'missing'],
    ['NOT_GRADED', 'not graded'],
];

const QUALITY_TONES = { Good: 'ok', Fair: 'info', Poor: 'warn', Negative: 'bad' };

export async function render(ctx) {
    const runId = requireRun(ctx, TITLE);
    if (!runId) {
        return;
    }
    const header = pageHeader(TITLE, runSubtitle());
    replace(ctx.main, header, skeleton('table'));
    const a = await getAnalytics(runId, state.section);
    if (!ctx.alive()) {
        return;
    }
    const questions = Array.isArray(a.questions) ? a.questions : [];
    const parts = Array.isArray(a.parts) ? a.parts : [];
    if (!a.students || (questions.length === 0 && parts.length === 0)) {
        replace(ctx.main, header, emptyState({
            iconName: 'chart', title: 'Nothing to analyse',
            body: 'This run has no graded questions for ' + scopeLabel() + '.',
        }));
        return;
    }

    // Questions in order, each followed by its own sub-questions; parts whose question is
    // missing from the list still appear at the end.
    const ordered = [];
    const used = new Set();
    for (const q of questions) {
        ordered.push(q);
        for (const p of parts) {
            if (p.question === q.name) {
                ordered.push(p);
                used.add(p);
            }
        }
    }
    parts.filter((p) => !used.has(p)).forEach((p) => ordered.push(p));

    const byName = new Map(ordered.map((item) => [item.name, item]));
    const wanted = parseHash().query.get('item');
    let selected = byName.get(wanted) || ordered.find((item) => item.isPart) || ordered[0];

    const detail = h('div', { class: 'item-detail', id: 'item-detail' });
    const announcer = h('p', { class: 'sr-only', 'aria-live': 'polite' });
    const rowsByName = new Map();

    const select = (item, userAction) => {
        selected = item;
        for (const [name, refs] of rowsByName) {
            const on = name === item.name;
            refs.row.classList.toggle('is-selected', on);
            refs.button.setAttribute('aria-pressed', String(on));
        }
        renderDetail(detail, item, parts);
        // Keep the choice in the address without triggering the router again.
        window.history.replaceState(null, '', '#/questions?item=' + encodeURIComponent(item.name));
        if (userAction) {
            announcer.textContent = 'Showing outcomes and test cases for ' + item.name + ' below the table.';
            detail.scrollIntoView({ block: 'nearest' });
        }
    };

    const tbody = h('tbody');
    for (const item of ordered) {
        const pick = h('button', {
            type: 'button', class: 'link-button item-button', 'aria-pressed': 'false', 'aria-controls': 'item-detail',
            onclick: () => select(item, true),
        }, item.name);
        const counts = item.statusCounts || {};
        const problemParts = PROBLEMS.filter(([key]) => counts[key] > 0).map(([key, label]) => counts[key] + ' ' + label);
        const problemTotal = PROBLEMS.reduce((s, [key]) => s + (isNum(counts[key]) ? counts[key] : 0), 0);
        const row = h('tr', { class: item.isPart ? 'is-part' : 'is-question' },
            h('th', { scope: 'row', class: 'item-cell' }, pick),
            h('td', { class: 'num' }, fmtNum(item.maxMarks, 2)),
            h('td', { class: 'num' }, fmtNum(item.mean, 2)),
            h('td', { class: 'num' }, fmtNum(item.median, 2)),
            h('td', { class: 'num' }, fmtNum(item.stdDev, 2)),
            h('td', { class: 'num' }, h('span', { class: 'cell-bar' }, fmtRate(item.facility), meter(item.facility, difficultyTone(item.difficulty)))),
            h('td', null, item.difficulty && item.difficulty !== '-' ? pill(item.difficulty, toneFor(item.difficulty)) : '—'),
            h('td', { class: 'num' }, fmtNum(item.discrimination, 2),
                item.discriminationQuality && item.discriminationQuality !== '-'
                    ? h('span', { class: ['quality', 'quality-' + (QUALITY_TONES[item.discriminationQuality] || 'neutral')] }, ' ' + item.discriminationQuality)
                    : null),
            h('td', { class: 'num' }, fmtRate(item.fullMarksRate)),
            h('td', { class: 'num' }, fmtRate(item.zeroRate)),
            h('td', { class: 'problems' }, problemTotal === 0
                ? h('span', { class: 'muted' }, 'None')
                : problemParts.length === 1
                    ? problemParts[0]
                    : h('span', null, h('strong', { class: 'num' }, String(problemTotal)), h('span', { class: 'problem-text' }, ' · ' + problemParts.join(', ')))));
        rowsByName.set(item.name, { row, button: pick });
        tbody.appendChild(row);
    }

    const table = h('div', { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': 'Item analysis' },
        h('table', { class: 'data-table compact items-table' },
            h('caption', { class: 'sr-only' }, 'Item analysis by question and sub-question. Choose an item to see its test cases.'),
            h('thead', null, h('tr', null,
                h('th', { scope: 'col' }, 'Item'),
                h('th', { scope: 'col', class: 'num' }, 'Max'),
                h('th', { scope: 'col', class: 'num' }, 'Mean'),
                h('th', { scope: 'col', class: 'num' }, 'Median'),
                h('th', { scope: 'col', class: 'num' }, 'SD'),
                h('th', { scope: 'col', class: 'num' }, 'Facility'),
                h('th', { scope: 'col' }, 'Difficulty'),
                h('th', { scope: 'col', class: 'num' }, 'Discrimination'),
                h('th', { scope: 'col', class: 'num' }, 'Full marks'),
                h('th', { scope: 'col', class: 'num' }, 'Zero'),
                h('th', { scope: 'col' }, 'Problems'))),
            tbody));

    replace(ctx.main, header,
        card({ title: 'Item analysis', subtitle: 'Facility = mean ÷ max. Discrimination compares the strongest and weakest students. Choose an item for its test cases.', className: 'card-flush-body' }, table),
        detail,
        announcer,
        h('p', { class: 'footnote' },
            'Difficulty bands: Easy ≥ 85%, Moderate ≥ 60%, Hard ≥ 35%, otherwise Very hard. '
            + 'Discrimination: Good ≥ 0.4, Fair ≥ 0.2, Poor ≥ 0, otherwise Negative.'));
    if (selected) {
        select(selected, false);
    }
}

function toneFor(difficulty) {
    const tone = difficultyTone(difficulty);
    return tone === 'primary' ? 'ok' : tone;
}

/** The side panel for one item: outcome mix and test-case pass rates. */
function renderDetail(container, item, parts) {
    let tests = Array.isArray(item.testCases) ? item.testCases : [];
    if (!item.isPart && tests.length === 0) {
        // A question row may not list tests itself; gather its sub-questions' tests instead.
        tests = parts.filter((p) => p.question === item.name).flatMap((p) => (Array.isArray(p.testCases) ? p.testCases : []));
    }
    const sorted = [...tests].sort((x, y) => (isNum(x.passRate) ? x.passRate : 2) - (isNum(y.passRate) ? y.passRate : 2));
    replace(container, card({
        title: (item.isPart ? 'Sub-question ' : 'Question ') + item.name,
        subtitle: 'Mean ' + fmtNum(item.mean, 2) + ' of ' + fmtNum(item.maxMarks, 2) + ' · facility ' + fmtRate(item.facility),
    },
    h('div', { class: 'item-detail-grid' },
        h('div', null,
            h('h3', { class: 'subhead' }, 'Outcomes'),
            statusMix(item.statusCounts)),
        h('div', null,
            h('h3', { class: 'subhead' }, 'Test cases', h('span', { class: 'subhead-note' }, ' · lowest pass rate first')),
            testList(sorted, item.name)))));
}

function testList(sorted, name) {
    return sorted.length
        ? barList(sorted.map((t) => ({
            label: t.label || ('Test ' + t.number),
            sublabel: t.description || null,
            value: t.passRate,
            valueText: fmtNum(t.passed, 0) + '/' + fmtNum(t.attempts, 0),
            tone: isNum(t.passRate) && t.passRate < 0.35 ? 'bad' : isNum(t.passRate) && t.passRate < 0.6 ? 'warn' : 'primary',
            title: (t.description || '') + ' · pass rate ' + fmtRate(t.passRate),
        })), { ariaLabel: 'Pass rate by test case for ' + name, scaleLabel: 'passed' })
        : h('p', { class: 'muted' }, 'No test cases were recorded for this item.');
}
