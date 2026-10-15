/**
 * #/admin/audit (VIEW_AUDIT_LOG): recent security events (sign-ins, denied requests, exports,
 * account changes), newest first, with a text filter and outcome filter.
 */
import { api, withQuery } from '../api.js';
import { h, replace, fmtDateTime, debounce } from '../dom.js';
import { can } from '../state.js';
import { pageHeader, skeleton, pill, segmented, button, icon, emptyState, toastError } from '../ui.js';
import { sortableTable } from '../table.js';
import { adminTabs, countText } from './common.js';

const LIMITS = [100, 250, 500];

/** Outcome text to a tone; unknown outcomes stay neutral. */
export function outcomeTone(outcome) {
    const text = String(outcome || '').toLowerCase();
    if (/(denied|forbidden|refused|csrf)/.test(text)) {
        return 'warn';
    }
    if (/(fail|error|locked|invalid)/.test(text)) {
        return 'bad';
    }
    if (/(ok|success|allowed|granted|created|saved)/.test(text)) {
        return 'ok';
    }
    return 'neutral';
}

function outcomeGroup(outcome) {
    const tone = outcomeTone(outcome);
    return tone === 'ok' ? 'ok' : tone === 'neutral' ? 'other' : 'problem';
}

export async function render(ctx) {
    const header = pageHeader('Administration', 'Sign-ins, denied requests, exports and account changes');
    const tabs = adminTabs('audit');
    replace(ctx.main, header, tabs, skeleton('table'));

    let limit = LIMITS[0];
    let events = [];
    let query = '';
    let group = null;
    const count = h('p', { class: 'toolbar-count', 'aria-live': 'polite' });
    const table = sortableTable([
        { key: 'at', label: 'Time', sort: (e) => e.at, render: (e) => h('time', { datetime: e.at || '' }, fmtDateTime(e.at)) },
        { key: 'user', label: 'User', sort: (e) => e.user, render: (e) => e.user || '—' },
        { key: 'action', label: 'Action', sort: (e) => e.action, render: (e) => h('code', { class: 'code-inline' }, e.action || '') },
        { key: 'target', label: 'Target', sort: (e) => e.target, className: 'cell-wrap', render: (e) => e.target || '—' },
        { key: 'outcome', label: 'Outcome', sort: (e) => e.outcome, render: (e) => pill(e.outcome || '—', outcomeTone(e.outcome)) },
    ], { rows: [], caption: 'Audit events, newest first', sortKey: 'at', sortDir: 'desc', rowHeader: false, empty: 'No events match.' });

    const apply = () => {
        const q = query.trim().toLowerCase();
        const rows = events.filter((e) => (!group || outcomeGroup(e.outcome) === group)
            && (!q || [e.user, e.action, e.target, e.outcome].some((v) => String(v || '').toLowerCase().includes(q))));
        table.setRows(rows);
        count.textContent = countText(rows.length, events.length, 'event');
    };

    const limitSelect = h('select', {
        class: 'select select-compact', id: 'audit-limit',
        onchange: () => { limit = Number(limitSelect.value); load(); },
    }, LIMITS.map((n) => h('option', { value: String(n), selected: n === limit }, 'Last ' + n)));
    const refresh = button('Refresh', { iconName: 'refresh', small: true, onClick: () => load() });

    async function load() {
        refresh.disabled = true;
        try {
            const body = await api.get(withQuery('/api/admin/audit', { limit }));
            if (!ctx.alive()) {
                return;
            }
            events = Array.isArray(body.events) ? body.events : [];
            apply();
        } catch (error) {
            toastError(error);
        } finally {
            refresh.disabled = false;
        }
    }

    const body = await api.get(withQuery('/api/admin/audit', { limit }));
    if (!ctx.alive()) {
        return;
    }
    events = Array.isArray(body.events) ? body.events : [];
    if (events.length === 0 && can('VIEW_AUDIT_LOG')) {
        replace(ctx.main, header, tabs, emptyState({ iconName: 'history', title: 'No events yet', body: 'Sign-ins and other security events will be listed here.' }));
        return;
    }
    const toolbar = h('div', { class: 'toolbar' },
        h('div', { class: 'search-box' },
            h('label', { for: 'audit-search', class: 'sr-only' }, 'Search events'),
            icon('search'),
            h('input', {
                type: 'search', id: 'audit-search', class: 'input input-search', placeholder: 'User, action, target…',
                autocomplete: 'off', spellcheck: 'false',
                oninput: debounce((event) => { query = event.target.value; apply(); }, 120),
            })),
        segmented({
            label: 'Outcome',
            value: null,
            options: [{ value: null, label: 'All' }, { value: 'ok', label: 'Succeeded' }, { value: 'problem', label: 'Denied or failed' }],
            onChange: (value) => { group = value; apply(); },
        }),
        h('div', { class: 'toolbar-end' },
            h('label', { for: 'audit-limit', class: 'sr-only' }, 'How many events'), limitSelect, refresh),
        count);
    replace(ctx.main, header, tabs, h('section', { class: 'card card-flush', 'aria-label': 'Audit events' }, toolbar, table.element));
    apply();
}
