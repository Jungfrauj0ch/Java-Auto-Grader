/**
 * Charts drawn as plain HTML bars. Colours come from CSS classes (see the chart
 * section of app.css), so light and dark themes both work and the CSP needs no inline styles.
 * Positions computed here are written through element.style (CSSOM),
 * never through a style attribute.
 */
import { h, fmtNum, fmtPct, fmtRate, isNum } from './dom.js';

// ------------------------------------------------------------------ bar lists

/**
 * Horizontal bars on a 0..1 scale (facility, pass rate).
 * items: [{label, sublabel?, value, valueText?, tone?, href?, title?}]
 */
export function barList(items, { ariaLabel, scaleLabel } = {}) {
    const list = h('ul', { class: 'bar-list', 'aria-label': ariaLabel });
    for (const item of items) {
        const fill = h('span', { class: ['bar-fill', 'tone-' + (item.tone || 'primary')] });
        const value = isNum(item.value) ? Math.max(0, Math.min(1, item.value)) : 0;
        fill.style.width = (value * 100).toFixed(1) + '%';
        const labelNode = item.href
            ? h('a', { href: item.href, class: 'bar-label-text' }, item.label)
            : h('span', { class: 'bar-label-text' }, item.label);
        list.appendChild(h('li', { class: 'bar-row', title: item.title || null },
            h('div', { class: 'bar-label' }, labelNode, item.sublabel ? h('span', { class: 'bar-sublabel' }, item.sublabel) : null),
            h('span', { class: 'bar-track', 'aria-hidden': 'true' }, fill),
            h('span', { class: 'bar-value' }, item.valueText || fmtRate(item.value)),
            item.extra || null));
    }
    if (scaleLabel) {
        list.appendChild(h('li', { class: 'bar-scale', 'aria-hidden': 'true' }, h('span'), h('span', { class: 'bar-scale-axis' },
            h('span', null, '0%'), h('span', null, '50%'), h('span', null, '100%')), h('span', null, scaleLabel)));
    }
    return list;
}

/** A thin inline meter for table cells, value 0..1. */
export function meter(value, tone = 'primary') {
    const fill = h('span', { class: ['meter-fill', 'tone-' + tone] });
    fill.style.width = (isNum(value) ? Math.max(0, Math.min(1, value)) * 100 : 0).toFixed(1) + '%';
    return h('span', { class: 'meter', 'aria-hidden': 'true' }, fill);
}

// ---------------------------------------------------------------- status mix

const STATUS_GROUPS = [
    { key: 'full', label: 'Full marks', statuses: ['FULL_MARKS'] },
    { key: 'partial', label: 'Partial', statuses: ['PARTIAL'] },
    { key: 'zero', label: 'Zero', statuses: ['ZERO'] },
    { key: 'error', label: 'Compile, runtime or timeout', statuses: ['COMPILE_ERROR', 'RUNTIME_ERROR', 'TIMEOUT'] },
    { key: 'missing', label: 'Missing or not graded', statuses: ['MISSING', 'NOT_GRADED'] },
];

/** One stacked bar of sub-question outcomes across all students, with a legend that carries the counts. */
export function statusMix(statusTotals) {
    const totals = statusTotals || {};
    const groups = STATUS_GROUPS.map((g) => ({
        ...g, count: g.statuses.reduce((s, k) => s + (isNum(totals[k]) ? totals[k] : 0), 0),
    }));
    const sum = groups.reduce((s, g) => s + g.count, 0);
    const bar = h('div', { class: 'stack', 'aria-hidden': 'true' });
    for (const group of groups) {
        if (group.count > 0) {
            const segment = h('span', { class: 'stack-seg seg-' + group.key, title: group.label + ': ' + group.count });
            segment.style.flexGrow = String(group.count);
            bar.appendChild(segment);
        }
    }
    const legend = h('ul', { class: 'stack-legend' }, groups.map((g) => h('li', null,
        h('span', { class: 'key key-seg seg-' + g.key, 'aria-hidden': 'true' }),
        h('span', { class: 'stack-legend-label' }, g.label),
        h('span', { class: 'stack-legend-value' }, fmtNum(g.count, 0) + (sum ? ' · ' + fmtRate(g.count / sum) : '')))));
    return h('div', { class: 'status-mix' }, sum ? bar : h('p', { class: 'muted' }, 'No graded sub-questions.'), legend);
}

// ------------------------------------------------------------ comparison track

/**
 * A 0-100 track with markers, e.g. a student's percentage against the class mean and median.
 * marks: [{label, value, kind: 'you'|'mean'|'median'}]
 */
export function comparisonTrack(marks) {
    const track = h('div', { class: 'track', 'aria-hidden': 'true' },
        h('span', { class: 'track-tick track-tick-50' }));
    for (const mark of marks) {
        if (!isNum(mark.value)) {
            continue;
        }
        const pin = h('span', { class: 'track-mark mark-' + mark.kind });
        pin.style.left = Math.max(0, Math.min(100, mark.value)).toFixed(2) + '%';
        track.appendChild(pin);
    }
    const legend = h('ul', { class: 'track-legend' }, marks.map((mark) => h('li', null,
        h('span', { class: 'key key-mark mark-' + mark.kind, 'aria-hidden': 'true' }),
        h('span', null, mark.label), h('strong', { class: 'num' }, fmtPct(mark.value)))));
    return h('div', { class: 'comparison' }, track,
        h('div', { class: 'track-scale', 'aria-hidden': 'true' }, h('span', null, '0%'), h('span', null, '50%'), h('span', null, '100%')),
        legend);
}
