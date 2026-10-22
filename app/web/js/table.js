/**
 * A sortable data table. Column headers are buttons (keyboard operable) and the active column
 * carries aria-sort. Cell content comes from each column's render(row), which must return text
 * or nodes built with h().
 */
import { h, replace } from './dom.js';
import { icon } from './ui.js';

/**
 * columns: [{key, label, sort?: row => value, render?: row => node|text, numeric?, className?,
 *            headerClass?, srLabel?}]
 * options: {rows, caption, sortKey, sortDir ('asc'|'desc'), rowAttrs?: row => attrs, empty?: node,
 *           className?}
 * Returns {element, setRows(rows)}.
 */
export function sortableTable(columns, options) {
    let rows = options.rows || [];
    let sortKey = options.sortKey || null;
    let sortDir = options.sortDir || 'asc';

    const thead = h('thead');
    const tbody = h('tbody');
    const table = h('table', { class: ['data-table', options.className || ''] },
        options.caption ? h('caption', { class: 'sr-only' }, options.caption) : null, thead, tbody);
    const wrap = h('div', { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': options.caption || 'Table' }, table);

    function compare(a, b) {
        const column = columns.find((c) => c.key === sortKey);
        if (!column || !column.sort) {
            return 0;
        }
        const x = column.sort(a);
        const y = column.sort(b);
        // Missing values always sort last, whichever the direction.
        const xMissing = x === null || x === undefined || (typeof x === 'number' && !Number.isFinite(x));
        const yMissing = y === null || y === undefined || (typeof y === 'number' && !Number.isFinite(y));
        if (xMissing || yMissing) {
            return xMissing === yMissing ? 0 : xMissing ? 1 : -1;
        }
        let result;
        if (typeof x === 'number' && typeof y === 'number') {
            result = x - y;
        } else {
            result = String(x).localeCompare(String(y), undefined, { numeric: true, sensitivity: 'base' });
        }
        return sortDir === 'asc' ? result : -result;
    }

    function renderHead() {
        replace(thead, h('tr', null, columns.map((column) => {
            const active = column.key === sortKey;
            const attrs = {
                scope: 'col',
                class: [column.numeric ? 'num' : '', column.headerClass || ''],
                'aria-sort': column.sort ? (active ? (sortDir === 'asc' ? 'ascending' : 'descending') : 'none') : null,
            };
            if (!column.sort) {
                return h('th', attrs, column.label);
            }
            return h('th', attrs, h('button', {
                type: 'button',
                class: ['sort-button', active ? 'is-active' : ''],
                onclick: () => {
                    if (sortKey === column.key) {
                        sortDir = sortDir === 'asc' ? 'desc' : 'asc';
                    } else {
                        sortKey = column.key;
                        sortDir = column.numeric ? 'desc' : 'asc';
                    }
                    render();
                    // Keep focus on the header that was activated after re-rendering.
                    const again = thead.querySelector('[data-key="' + CSS.escape(column.key) + '"]');
                    if (again) {
                        again.focus();
                    }
                },
                dataset: { key: column.key },
                'aria-label': column.srLabel || null,
            }, column.label, h('span', { class: ['sort-mark', active && sortDir === 'asc' ? 'is-asc' : ''] },
                icon('chevronDown'))));
        })));
    }

    function renderBody() {
        const sorted = sortKey ? [...rows].sort(compare) : rows;
        if (sorted.length === 0) {
            replace(tbody, h('tr', null, h('td', { class: 'table-empty', colspan: String(columns.length) },
                options.empty || 'Nothing to show.')));
            return;
        }
        replace(tbody, sorted.map((row) => h('tr', options.rowAttrs ? options.rowAttrs(row) : null,
            columns.map((column, i) => {
                const content = column.render ? column.render(row) : row[column.key];
                const cls = [column.numeric ? 'num' : '', column.className || ''];
                return i === 0 && options.rowHeader !== false
                    ? h('th', { scope: 'row', class: cls }, content)
                    : h('td', { class: cls }, content);
            }))));
    }

    function render() {
        renderHead();
        renderBody();
    }

    render();
    return {
        element: wrap,
        setRows(next) {
            rows = next;
            renderBody();
        },
    };
}
