/**
 * Course scoresheet export (EXPORT_COURSE_SCORESHEET with every section): previews how the
 * course template configured on the server would be filled from a run, then downloads it.
 * The preview and the download run the same reconciliation on the server, so a template edited
 * in between is checked again. Template cells come from the instructor's file and are only ever
 * shown as text.
 */
import { api, path } from '../api.js';
import { h, fmtNum, fmtRunId } from '../dom.js';
import { state, can } from '../state.js';
import { openDialog, toast, toastError, icon } from '../ui.js';
import { kpi, kpiRow } from './common.js';

/** The sheet covers the whole course, so the server also requires access to every section. */
export function canExportScoresheet() {
    return can('EXPORT_COURSE_SCORESHEET') && Boolean(state.me && state.me.scope.allSections);
}

/** Loads the preview for a run and shows it, with a download when the template reconciles. */
export async function openScoresheetExport(runId, trigger) {
    trigger.disabled = true;
    let preview;
    try {
        preview = await api.get(path('runs', runId, 'export', 'scoresheet'));
    } catch (error) {
        toastError(error);
        return;
    } finally {
        trigger.disabled = false;
    }
    const actions = [{ label: 'Close', kind: 'secondary' }];
    if (preview.canExport === true) {
        actions.push({ label: 'Download CSV', kind: 'primary', onClick: () => download(runId) });
    }
    openDialog({ title: 'Course scoresheet', wide: true, content: body(preview), actions });
}

/** Throws on failure so the dialog stays open and shows the error. */
async function download(runId) {
    const name = await api.download(path('runs', runId, 'export', 'scoresheet'),
        'course-scoresheet-' + runId + '.csv', { method: 'POST' });
    toast('Downloaded ' + name + '.', 'success');
}

function body(p) {
    const intro = h('p', { class: 'muted' },
        'Fills the course template with the final totals from run ' + fmtRunId(p.runId)
        + ' for every student in the run; the section filter does not apply. Existing marks are never '
        + 'overwritten or rescaled, and nothing is saved on the server.');
    if (p.problem) {
        return [intro, callout('warn', 'alert', p.problem)];
    }
    const conflicts = list(p.conflicts);
    const warnings = list(p.warnings);
    const changes = list(p.changes);
    return [
        intro,
        h('p', null, 'Template ', h('code', { class: 'code-inline' }, p.template)),
        kpiRow(
            kpi('Template rows', fmtNum(p.rows, 0)),
            kpi('Matched', fmtNum(p.matched, 0), 'Students with a result'),
            kpi('Marks to fill', fmtNum(p.changeCount, 0), 'Blank marks only'),
            kpi('Warnings', fmtNum(p.warningCount, 0)),
            kpi('Conflicts', fmtNum(p.conflictCount, 0))),
        p.canExport
            ? callout('ok', 'check', p.warningCount > 0
                ? 'Ready to download. Read the warnings below before uploading the file to the course site.'
                : 'Ready to download.')
            : callout('bad', 'alert', 'Resolve the conflicts below in the template or the run, then open this preview again.'),
        conflicts.length ? section('Conflicts', p.conflictCount, conflicts.length,
            h('ul', { class: 'note-list' }, conflicts.map((c) => note('bad', 'cross', c)))) : null,
        changes.length ? section('Marks to fill', p.changeCount, changes.length, changeTable(changes)) : null,
        warnings.length ? section('Warnings', p.warningCount, warnings.length,
            h('ul', { class: 'note-list' }, warnings.map((w) => note('warn', 'flag', w)))) : null,
    ];
}

function changeTable(changes) {
    return h('div', { class: 'table-wrap' },
        h('table', { class: 'data-table compact' },
            h('caption', { class: 'sr-only' }, 'Marks the export fills in'),
            h('thead', null, h('tr', null,
                h('th', { scope: 'col', class: 'num' }, 'Row'),
                h('th', { scope: 'col' }, 'Username'),
                h('th', { scope: 'col', class: 'num' }, 'Mark'))),
            h('tbody', null, changes.map((c) => h('tr', null,
                h('td', { class: 'num' }, fmtNum(c.row, 0)),
                h('th', { scope: 'row' }, String(c.username || '')),
                h('td', { class: 'num' }, String(c.after || '')))))));
}

/** A titled part of the preview; notes when the server sent only the first of many items. */
function section(title, total, shown, content) {
    return h('div', null,
        h('h3', { class: 'subhead' }, title),
        content,
        shown < total ? h('p', { class: 'footnote' }, 'Showing the first ' + fmtNum(shown, 0) + ' of ' + fmtNum(total, 0) + '.') : null);
}

function callout(tone, iconName, text) {
    return h('p', { class: 'callout callout-' + tone }, icon(iconName), h('span', null, text));
}

function note(tone, iconName, text) {
    return h('li', { class: 'note note-' + tone }, icon(iconName), h('span', null, String(text)));
}

function list(value) {
    return Array.isArray(value) ? value : [];
}
