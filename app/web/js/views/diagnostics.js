/**
 * #/diagnostics: what went wrong while the selected run was graded (compile failures, timeouts,
 * missing files...). The server has already removed entries for students outside the user's
 * scope. Evidence (stdout, stderr, compiler output) is fetched per entry for users with
 * VIEW_DIAGNOSTIC_EVIDENCE and shown as plain preformatted text.
 */
import { api, path } from '../api.js';
import { h, replace, fmtNum, debounce } from '../dom.js';
import { state, can, cached } from '../state.js';
import { card, pageHeader, skeleton, emptyState, pill, button, segmented, showText, toastError, icon } from '../ui.js';
import { sortableTable } from '../table.js';
import { requireRun, runSubtitle, kpi, kpiRow, countText } from './common.js';

const TITLE = 'Diagnostics';
const SEVERITY = {
    ERROR: ['Error', 'bad', 'alert'],
    WARNING: ['Warning', 'warn', 'flag'],
    INFO: ['Info', 'info', 'info'],
};
const OUTCOME_TONES = { COMPLETED: 'ok', RUNNING: 'info', FAILED: 'bad', CANCELLED: 'neutral' };
const COVERAGE_TONES = { COMPLETE: 'ok', PARTIAL: 'warn', UNAVAILABLE: 'neutral' };

function severityPill(severity) {
    const [label, tone, iconName] = SEVERITY[severity] || [String(severity || ''), 'neutral', 'info'];
    return pill(label, tone, iconName);
}

function words(value) {
    const text = String(value || '').toLowerCase().replace(/_/g, ' ');
    return text.charAt(0).toUpperCase() + text.slice(1);
}

export async function render(ctx) {
    const runId = requireRun(ctx, TITLE);
    if (!runId) {
        return;
    }
    const header = pageHeader(TITLE, runSubtitle());
    replace(ctx.main, header, skeleton('table'));
    const data = await cached('diagnostics:' + runId, () => api.get(path('runs', runId, 'diagnostics')));
    if (!ctx.alive()) {
        return;
    }
    if (data.available !== true) {
        // The server's summary ("0 diagnostic records...") would read as a clean run, so it is not shown.
        replace(ctx.main, header, emptyState({
            iconName: 'info',
            title: 'Diagnostics not recorded for this run',
            body: 'This run was saved before diagnostics were recorded, so compile, timeout and runtime details '
                + 'are unavailable. Its marks are unaffected. Grade again to collect diagnostics.',
        }));
        return;
    }

    const counts = data.severityCounts || {};
    const entries = Array.isArray(data.entries) ? data.entries : [];
    const evidenceAllowed = can('VIEW_DIAGNOSTIC_EVIDENCE');
    const summary = card({
        title: 'Summary',
        actions: h('div', { class: 'pill-row' },
            data.outcome ? pill('Grading ' + words(data.outcome).toLowerCase(), OUTCOME_TONES[data.outcome] || 'neutral') : null,
            data.coverage ? pill('Evidence ' + words(data.coverage).toLowerCase(), COVERAGE_TONES[data.coverage] || 'neutral') : null),
    },
    kpiRow(
        kpi('Errors', fmtNum(counts.ERROR || 0, 0), 'Stopped a sub-question from being graded'),
        kpi('Warnings', fmtNum(counts.WARNING || 0, 0), 'Worth a look before releasing marks'),
        kpi('Info', fmtNum(counts.INFO || 0, 0), 'For the record')),
    data.summary ? h('pre', { class: 'summary-text' }, data.summary) : null,
    codeList(data.codeCounts),
    state.me && !state.me.scope.allSections
        ? h('p', { class: 'footnote' }, 'Only entries for students in your sections are listed; run-wide entries are visible to all-sections staff.')
        : null);

    if (entries.length === 0) {
        replace(ctx.main, header, summary, emptyState({
            iconName: 'check', tone: 'ok', title: 'Nothing to report',
            body: 'No diagnostics were recorded for the students you can see.',
        }));
        return;
    }

    const columns = [
        { key: 'index', label: '#', numeric: true, sort: (e) => e.index, render: (e) => String(e.index) },
        { key: 'severity', label: 'Severity', sort: (e) => ['ERROR', 'WARNING', 'INFO'].indexOf(e.severity), render: (e) => severityPill(e.severity) },
        { key: 'stage', label: 'Stage', sort: (e) => e.stage, render: (e) => e.stage || '—' },
        { key: 'code', label: 'Code', sort: (e) => e.code, render: (e) => h('code', { class: 'code-inline' }, e.code || '') },
        { key: 'student', label: 'Student', sort: (e) => e.student, render: (e) => e.student || h('span', { class: 'muted' }, 'Whole run') },
        { key: 'item', label: 'Item', sort: (e) => e.part || e.question, render: (e) => e.part || e.question || '—' },
        { key: 'tester', label: 'Tester', sort: (e) => e.tester, render: (e) => e.tester || '—' },
        { key: 'detail', label: 'Detail', className: 'cell-wrap cell-detail', render: (e) => e.detail || '' },
    ];
    if (evidenceAllowed) {
        columns.push({
            key: 'evidence', label: 'Evidence',
            render: (e) => button('Evidence', {
                small: true, iconName: 'file',
                ariaLabel: 'Evidence for entry ' + e.index
                    + (Array.isArray(e.evidence) && e.evidence.length ? ' (' + e.evidence.join(', ') + ')' : ''),
                onClick: () => openEvidence(runId, e),
            }),
        });
    }
    const table = sortableTable(columns, {
        rows: entries, caption: 'Diagnostic entries', sortKey: 'index', sortDir: 'asc', rowHeader: false,
        className: 'diag-table', empty: 'No entries match the filter.',
    });

    let severity = null;
    let query = '';
    const count = h('p', { class: 'toolbar-count', 'aria-live': 'polite' }, countText(entries.length, entries.length, 'entry', 'entries'));
    const apply = () => {
        const q = query.trim().toLowerCase();
        const rows = entries.filter((e) => (!severity || e.severity === severity)
            && (!q || [e.code, e.student, e.question, e.part, e.tester, e.detail, e.stage]
                .some((v) => String(v || '').toLowerCase().includes(q))));
        table.setRows(rows);
        count.textContent = countText(rows.length, entries.length, 'entry', 'entries');
    };
    const toolbar = h('div', { class: 'toolbar' },
        segmented({
            label: 'Severity',
            value: null,
            options: [
                { value: null, label: 'All' },
                { value: 'ERROR', label: 'Errors (' + (counts.ERROR || 0) + ')' },
                { value: 'WARNING', label: 'Warnings (' + (counts.WARNING || 0) + ')' },
                { value: 'INFO', label: 'Info (' + (counts.INFO || 0) + ')' },
            ],
            onChange: (value) => { severity = value; apply(); },
        }),
        h('div', { class: 'search-box' },
            h('label', { for: 'diag-search', class: 'sr-only' }, 'Search diagnostics'),
            icon('search'),
            h('input', {
                type: 'search', id: 'diag-search', class: 'input input-search', placeholder: 'Code, student, tester…',
                autocomplete: 'off', spellcheck: 'false',
                oninput: debounce((event) => { query = event.target.value; apply(); }, 120),
            })),
        count);

    replace(ctx.main, header, summary,
        h('section', { class: 'card card-flush', 'aria-label': 'Diagnostic entries' }, toolbar, table.element));
}

function codeList(codeCounts) {
    const entries = Object.entries(codeCounts || {}).filter(([, n]) => n > 0).sort((a, b) => b[1] - a[1]);
    if (entries.length === 0) {
        return null;
    }
    return h('div', { class: 'code-counts' },
        h('h3', { class: 'subhead' }, 'By code'),
        h('ul', { class: 'chips' }, entries.map(([code, n]) => h('li', { class: 'chip' },
            h('code', null, code), h('span', { class: 'chip-count' }, String(n))))));
}

async function openEvidence(runId, entry) {
    try {
        const body = await api.get(path('runs', runId, 'diagnostics', entry.index));
        showText('Diagnostic #' + entry.index + (entry.code ? ' · ' + entry.code : ''), body.details,
            'Includes whatever the program printed. Shown as plain text.');
    } catch (error) {
        toastError(error);
    }
}
