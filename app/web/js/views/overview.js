/**
 * #/overview: headline statistics for the selected run and section, the score distribution,
 * question difficulty, the hardest test cases, students below the pass mark and a comparison
 * of the visible sections.
 */
import { h, replace, fmtNum, fmtPct, fmtRate, isNum, plural, sameId } from '../dom.js';
import { link } from '../router.js';
import { state, can, teaches } from '../state.js';
import { card, pageHeader, skeleton, emptyState, pill } from '../ui.js';
import { histogramChart, barList, statusMix, meter } from '../charts.js';
import { getAnalytics, requireRun, runSubtitle, scopeLabel, sectionName, kpi, kpiRow } from './common.js';

const TITLE = 'Class overview';

/** Facility band to a bar tone; the difficulty label is always shown as text beside it. */
export function difficultyTone(difficulty) {
    switch (difficulty) {
        case 'Easy':
        case 'Moderate':
            return 'primary';
        case 'Hard':
            return 'warn';
        case 'Very hard':
            return 'bad';
        default:
            return 'neutral';
    }
}

export async function render(ctx) {
    const runId = requireRun(ctx, TITLE);
    if (!runId) {
        return;
    }
    const header = pageHeader(TITLE, runSubtitle());
    replace(ctx.main, header, skeleton());
    const a = await getAnalytics(runId, state.section);
    if (!ctx.alive()) {
        return;
    }
    if (!a.students) {
        replace(ctx.main, header, emptyState({
            iconName: 'users',
            title: 'No students to show',
            body: 'This run has no graded students in ' + scopeLabel() + '.',
        }));
        return;
    }
    replace(ctx.main, header,
        kpis(a),
        h('div', { class: 'grid grid-wide-narrow' },
            card({ title: 'Score distribution', subtitle: 'Percentage of total marks, with the fitted normal curve' },
                histogramChart(a.histogram, a.percents, { caption: 'Distribution of percentages, ' + scopeLabel() })),
            card({ title: 'Sub-question outcomes', subtitle: 'Every graded sub-question across ' + plural(a.students, 'student') },
                statusMix(a.statusTotals))),
        h('div', { class: 'grid grid-2' },
            difficultyCard(a),
            hardestCard(a)),
        h('div', { class: 'grid grid-2' },
            atRiskCard(a),
            sectionsCard(a)));
}

function kpis(a) {
    const p = a.percents || {};
    const t = a.totals || {};
    const passTile = kpi('Pass rate', fmtRate(a.passRate),
        'At or above ' + fmtPct(a.passPercent, 0), meter(a.passRate, 'primary'));
    return kpiRow(
        kpi('Students', fmtNum(a.students, 0), scopeLabel()),
        kpi('Mean', fmtPct(p.mean), fmtNum(t.mean, 2) + ' of ' + fmtNum(a.maxTotal, 2) + ' marks'),
        kpi('Median', fmtPct(p.median), isNum(p.q1) && isNum(p.q3) ? 'Middle half ' + fmtNum(p.q1) + '–' + fmtPct(p.q3) : null),
        kpi('Std deviation', isNum(p.stdDev) ? fmtNum(p.stdDev) + ' pts' : fmtNum(null), 'Spread in percentage points'),
        kpi('Highest / lowest', fmtPct(p.max, 0) + ' / ' + fmtPct(p.min, 0),
            isNum(p.max) && isNum(p.min) ? 'Range ' + fmtNum(p.max - p.min) + ' pts' : null),
        passTile);
}

function difficultyCard(a) {
    const items = (Array.isArray(a.parts) && a.parts.length ? a.parts : a.questions || []);
    const body = items.length
        ? barList(items.map((item) => ({
            label: item.name,
            sublabel: item.difficulty && item.difficulty !== '-' ? item.difficulty : null,
            value: item.facility,
            valueText: fmtRate(item.facility),
            tone: difficultyTone(item.difficulty),
            href: '#/questions?item=' + encodeURIComponent(item.name),
            title: item.name + ': facility ' + fmtRate(item.facility) + ', mean ' + fmtNum(item.mean, 2) + ' of ' + fmtNum(item.maxMarks, 2),
        })), { ariaLabel: 'Facility by sub-question', scaleLabel: 'facility' })
        : h('p', { class: 'muted' }, 'No questions in this run.');
    return card({
        title: 'Question difficulty',
        subtitle: 'Facility: average mark as a share of the maximum (lower is harder)',
        actions: h('a', { class: 'text-link', href: '#/questions' }, 'Item analysis'),
    }, body);
}

function hardestCard(a) {
    const tests = Array.isArray(a.hardestTests) ? a.hardestTests : [];
    const body = tests.length
        ? barList(tests.map((t) => ({
            label: t.label || (t.part + ' test ' + t.number),
            sublabel: t.description || null,
            value: t.passRate,
            valueText: fmtNum(t.passed, 0) + '/' + fmtNum(t.attempts, 0),
            tone: isNum(t.passRate) && t.passRate < 0.35 ? 'bad' : 'warn',
            href: '#/questions?item=' + encodeURIComponent(t.part),
            title: (t.description || '') + ' · passed by ' + fmtRate(t.passRate),
        })), { ariaLabel: 'Test cases with the lowest pass rate', scaleLabel: 'passed' })
        : h('p', { class: 'muted' }, 'No test cases were recorded.');
    return card({ title: 'Hardest test cases', subtitle: 'Lowest pass rate first' }, body);
}

function atRiskCard(a) {
    const list = Array.isArray(a.atRisk) ? a.atRisk : [];
    const linkStudents = can('VIEW_CLASS_RESULTS');
    let body;
    if (list.length === 0) {
        body = h('p', { class: 'muted' }, 'Every student is at or above the pass mark.');
    } else {
        body = h('ul', { class: 'person-list' }, list.map((s) => h('li', { class: 'person-row' },
            linkStudents
                ? h('a', { class: 'person-name', href: link('students', s.username) }, s.username)
                : h('span', { class: 'person-name' }, s.username),
            h('span', { class: 'person-meta' }, s.section ? sectionName(s.section) : ''),
            h('span', { class: 'person-meta num' }, fmtNum(s.total, 2) + ' / ' + fmtNum(a.maxTotal, 2)),
            pill(fmtPct(s.percent), 'bad'))));
    }
    return card({
        title: 'Students at risk',
        subtitle: 'Below the pass mark of ' + fmtPct(a.passPercent, 0) + ', weakest first',
        actions: list.length ? pill(String(list.length), 'bad') : null,
    }, body);
}

function sectionsCard(a) {
    const rows = Array.isArray(a.sections) ? a.sections : [];
    if (rows.length === 0) {
        return card({ title: 'Sections' }, h('p', { class: 'muted' }, 'No section breakdown for this selection.'));
    }
    const best = Math.max(...rows.map((r) => (isNum(r.mean) ? r.mean : -Infinity)));
    const table = h('table', { class: 'data-table compact' },
        h('caption', { class: 'sr-only' }, 'Percentage statistics by section'),
        h('thead', null, h('tr', null,
            h('th', { scope: 'col' }, 'Section'),
            h('th', { scope: 'col', class: 'num' }, 'Students'),
            h('th', { scope: 'col', class: 'num' }, 'Mean'),
            h('th', { scope: 'col', class: 'num' }, 'Median'),
            h('th', { scope: 'col', class: 'num' }, 'Std dev'))),
        h('tbody', null, rows.map((r) => h('tr', { class: sameId(r.section, state.section) ? 'is-selected' : null },
            h('th', { scope: 'row' }, r.section,
                teaches(r.section) && !state.me.scope.allSections ? h('span', { class: 'tag' }, 'yours') : null),
            h('td', { class: 'num' }, fmtNum(r.count, 0)),
            h('td', { class: 'num' }, h('span', { class: ['cell-bar'] },
                fmtPct(r.mean), meter(isNum(r.mean) ? r.mean / 100 : null, r.mean === best && rows.length > 1 ? 'primary' : 'muted'))),
            h('td', { class: 'num' }, fmtPct(r.median)),
            h('td', { class: 'num' }, isNum(r.stdDev) ? fmtNum(r.stdDev) + ' pts' : fmtNum(null))))));
    return card({ title: 'Section comparison', subtitle: 'Percentages, visible sections only' },
        h('div', { class: 'table-wrap' }, table));
}
