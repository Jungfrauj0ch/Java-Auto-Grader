/**
 * #/students: the class table for the selected run and section. Sortable and searchable; a
 * marks export is offered to users with EXPORT_MARKS (the server scopes the file too), and the
 * course scoresheet export to all-sections users with EXPORT_COURSE_SCORESHEET.
 */
import { api, path, withQuery } from '../api.js';
import { h, replace, fmtNum, fmtPct, isNum, sameId, debounce } from '../dom.js';
import { link } from '../router.js';
import { state, can } from '../state.js';
import { pageHeader, skeleton, button, pill, segmented, toast, toastError, icon, emptyState } from '../ui.js';
import { sortableTable } from '../table.js';
import { meter } from '../charts.js';
import { getRun, getAnalytics, requireRun, runSubtitle, scopeLabel, countText } from './common.js';
import { canExportScoresheet, openScoresheetExport } from './scoresheet.js';

const TITLE = 'Students';
const DEFAULT_PASS = 50;

/** Status shown in the table: review flags first, then pass or below pass. */
export function studentStatus(row, passPercent) {
    if (row.needsReview) {
        return { key: 'review', label: 'Needs review', tone: 'warn', iconName: 'flag' };
    }
    if (isNum(row.percent) && row.percent >= passPercent) {
        return { key: 'pass', label: 'Pass', tone: 'ok', iconName: 'check' };
    }
    return { key: 'below', label: 'Below pass', tone: 'bad', iconName: 'alert' };
}

export async function render(ctx) {
    const runId = requireRun(ctx, TITLE);
    if (!runId) {
        return;
    }
    const exportButton = can('EXPORT_MARKS')
        ? button('Export CSV', { kind: 'secondary', iconName: 'download', onClick: () => exportMarks(runId, exportButton) })
        : null;
    const scoresheetButton = canExportScoresheet()
        ? button('Course scoresheet', { kind: 'secondary', iconName: 'file', onClick: () => openScoresheetExport(runId, scoresheetButton) })
        : null;
    const actions = [scoresheetButton, exportButton].filter(Boolean);
    const header = pageHeader(TITLE, runSubtitle(), actions.length ? actions : null);
    replace(ctx.main, header, skeleton('table'));

    const [run, analytics] = await Promise.all([
        getRun(runId),
        // Only for the pass mark; a TA without analytics simply gets the default.
        can('VIEW_ANALYTICS') ? getAnalytics(runId, null).catch(() => null) : Promise.resolve(null),
    ]);
    if (!ctx.alive()) {
        return;
    }
    const passPercent = analytics && isNum(analytics.passPercent) ? analytics.passPercent : DEFAULT_PASS;
    const all = (Array.isArray(run.students) ? run.students : [])
        .filter((s) => !state.section || sameId(s.section, state.section));
    if (all.length === 0) {
        replace(ctx.main, header, emptyState({
            iconName: 'users', title: 'No students to show',
            body: 'This run has no graded students in ' + scopeLabel() + '.',
        }));
        return;
    }
    const questions = Array.isArray(run.questions) ? run.questions : [];

    const columns = [
        {
            key: 'username', label: 'Student', sort: (r) => r.username,
            render: (r) => h('a', { class: 'student-link', href: link('students', r.username) }, r.username),
        },
        { key: 'section', label: 'Section', sort: (r) => r.section, render: (r) => r.section || '—' },
        ...questions.map((q) => ({
            key: 'q:' + q.name,
            label: [q.name, h('span', { class: 'of' }, '/' + fmtNum(q.maxMarks, 2))],
            srLabel: q.name + ', out of ' + fmtNum(q.maxMarks, 2),
            numeric: true,
            headerClass: 'col-question',
            sort: (r) => (r.questions ? r.questions[q.name] : null),
            render: (r) => {
                const value = r.questions ? r.questions[q.name] : null;
                return h('span', { class: isNum(value) && isNum(q.maxMarks) && value >= q.maxMarks ? 'is-full' : null }, fmtNum(value, 2));
            },
        })),
        {
            key: 'total', label: 'Total', numeric: true, sort: (r) => r.total,
            render: (r) => h('span', null, fmtNum(r.total, 2), h('span', { class: 'of' }, ' / ' + fmtNum(r.maxTotal, 2))),
        },
        {
            key: 'percent', label: 'Percent', numeric: true, sort: (r) => r.percent,
            render: (r) => h('span', { class: 'cell-bar' }, fmtPct(r.percent),
                meter(isNum(r.percent) ? r.percent / 100 : null, isNum(r.percent) && r.percent < passPercent ? 'bad' : 'primary')),
        },
        { key: 'penalty', label: 'Penalty', numeric: true, sort: (r) => r.penalty, render: (r) => (r.penalty ? fmtNum(-Math.abs(r.penalty), 2) : '—') },
        { key: 'flags', label: 'Flags', numeric: true, sort: (r) => r.flagCount, render: (r) => (r.flagCount ? pill(String(r.flagCount), 'warn', 'flag') : '—') },
        {
            key: 'status', label: 'Status',
            sort: (r) => ['review', 'below', 'pass'].indexOf(studentStatus(r, passPercent).key),
            render: (r) => {
                const status = studentStatus(r, passPercent);
                return pill(status.label, status.tone, status.iconName);
            },
        },
    ];

    const table = sortableTable(columns, {
        rows: all, caption: 'Students in ' + scopeLabel(), sortKey: 'username', sortDir: 'asc',
        className: 'students-table', empty: 'No students match the search.',
    });

    let query = '';
    let filter = 'all';
    const count = h('p', { class: 'toolbar-count', 'aria-live': 'polite' }, countText(all.length, all.length, 'student'));
    const apply = () => {
        const q = query.trim().toLowerCase();
        const rows = all.filter((r) => (!q || String(r.username).toLowerCase().includes(q))
            && (filter === 'all' || studentStatus(r, passPercent).key === filter));
        table.setRows(rows);
        count.textContent = countText(rows.length, all.length, 'student');
    };
    const search = h('input', {
        type: 'search', class: 'input input-search', id: 'student-search', placeholder: 'Search by username',
        autocomplete: 'off', spellcheck: 'false',
        oninput: debounce((event) => { query = event.target.value; apply(); }, 120),
    });
    const counts = { review: 0, below: 0, pass: 0 };
    all.forEach((r) => { counts[studentStatus(r, passPercent).key] += 1; });

    const toolbar = h('div', { class: 'toolbar' },
        h('div', { class: 'search-box' },
            h('label', { for: 'student-search', class: 'sr-only' }, 'Search students'),
            icon('search'), search),
        segmented({
            label: 'Show',
            value: 'all',
            options: [
                { value: 'all', label: 'All' },
                { value: 'review', label: 'Needs review (' + counts.review + ')' },
                { value: 'below', label: 'Below pass (' + counts.below + ')' },
            ],
            onChange: (value) => { filter = value; apply(); },
        }),
        count);

    replace(ctx.main, header,
        h('section', { class: 'card card-flush', 'aria-label': 'Student results' }, toolbar, table.element),
        h('p', { class: 'footnote' }, 'Pass mark ' + fmtPct(passPercent, 0)
            + '. Question columns show marks awarded; open a student for every sub-question and test case.'));
}

async function exportMarks(runId, trigger) {
    trigger.disabled = true;
    try {
        const url = withQuery(path('runs', runId, 'export', 'marks.csv'), { section: state.section });
        const name = await api.download(url, 'marks-' + runId + (state.section ? '-' + state.section : '') + '.csv');
        toast('Downloaded ' + name + '.', 'success');
    } catch (error) {
        toastError(error);
    } finally {
        trigger.disabled = false;
    }
}
