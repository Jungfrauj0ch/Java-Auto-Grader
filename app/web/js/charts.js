/**
 * Charts drawn as inline SVG or plain HTML bars. Colours come from CSS classes (see the chart
 * section of app.css), so light and dark themes both work and the CSP needs no inline styles.
 * Positions computed here are written through SVG geometry attributes or element.style (CSSOM),
 * never through a style attribute.
 */
import { h, svg, fmtNum, fmtPct, fmtRate, isNum, uid } from './dom.js';

// ------------------------------------------------------------------- histogram

/** A rounded-top column: square at the baseline, 4px rounded data end. */
function columnPath(x, y, width, base) {
    const height = base - y;
    if (height <= 0 || width <= 0) {
        return '';
    }
    const r = Math.min(4, height, width / 2);
    return 'M' + x + ',' + base + 'V' + (y + r) + 'Q' + x + ',' + y + ' ' + (x + r) + ',' + y
        + 'H' + (x + width - r) + 'Q' + (x + width) + ',' + y + ' ' + (x + width) + ',' + (y + r)
        + 'V' + base + 'Z';
}

/** Smooth curve through points (Catmull-Rom converted to cubic Bezier segments). */
function smoothPath(points) {
    if (points.length === 0) {
        return '';
    }
    let d = 'M' + points[0][0].toFixed(1) + ',' + points[0][1].toFixed(1);
    for (let i = 0; i < points.length - 1; i++) {
        const p0 = points[i - 1] || points[i];
        const p1 = points[i];
        const p2 = points[i + 1];
        const p3 = points[i + 2] || p2;
        const c1 = [p1[0] + (p2[0] - p0[0]) / 6, p1[1] + (p2[1] - p0[1]) / 6];
        const c2 = [p2[0] - (p3[0] - p1[0]) / 6, p2[1] - (p3[1] - p1[1]) / 6];
        d += 'C' + c1.map((v) => v.toFixed(1)).join(',') + ' ' + c2.map((v) => v.toFixed(1)).join(',')
            + ' ' + p2[0].toFixed(1) + ',' + p2[1].toFixed(1);
    }
    return d;
}

/** A round axis maximum and tick step for counts. */
function niceScale(max) {
    if (!(max > 0)) {
        return { max: 1, step: 1 };
    }
    const target = max / 4;
    const magnitude = Math.pow(10, Math.floor(Math.log10(target)));
    const step = [1, 2, 2.5, 5, 10].map((m) => m * magnitude).find((s) => s >= target) || magnitude * 10;
    const wholeStep = Math.max(1, step);
    return { max: Math.ceil(max / wholeStep) * wholeStep, step: wholeStep };
}

/**
 * Histogram of percentages with the fitted normal curve and mean/median markers.
 * histogram: HistogramView {bins: [{label, start, end, count, expected}], total, maxCount, maxExpected}
 * stats: StatsView over percentages (mean, median).
 */
export function histogramChart(histogram, stats, { caption = 'Distribution of percentages' } = {}) {
    const bins = (histogram && Array.isArray(histogram.bins)) ? histogram.bins : [];
    const W = 640;
    const H = 288;
    // The top margin holds the mean/median labels above the tallest column's count.
    const m = { top: 44, right: 14, bottom: 42, left: 40 };
    const plotW = W - m.left - m.right;
    const plotH = H - m.top - m.bottom;
    const start = (b) => (isNum(b.start) ? b.start : b.binStart);
    const end = (b) => (isNum(b.end) ? b.end : b.binEnd);
    const lo = bins.length && isNum(start(bins[0])) ? start(bins[0]) : 0;
    const hi = bins.length && isNum(end(bins[bins.length - 1])) ? end(bins[bins.length - 1]) : 100;
    const span = hi - lo || 1;
    const maxCount = Math.max(0, ...bins.map((b) => (isNum(b.count) ? b.count : 0)));
    const maxExpected = Math.max(0, ...bins.map((b) => (isNum(b.expected) ? b.expected : 0)));
    const scale = niceScale(Math.max(maxCount, maxExpected));
    const x = (v) => m.left + ((v - lo) / span) * plotW;
    const y = (v) => m.top + plotH - (v / scale.max) * plotH;
    const base = m.top + plotH;

    const titleId = uid('hist-title');
    const descId = uid('hist-desc');
    const total = histogram && isNum(histogram.total) ? histogram.total : bins.reduce((s, b) => s + (b.count || 0), 0);
    const description = total + ' students. Mean ' + fmtPct(stats && stats.mean) + ', median '
        + fmtPct(stats && stats.median) + '. Bars show students per score band; the line is the fitted normal curve.';

    const chart = svg('svg', {
        class: 'chart chart-histogram', viewBox: '0 0 ' + W + ' ' + H, role: 'img',
        'aria-labelledby': titleId + ' ' + descId, preserveAspectRatio: 'xMidYMid meet',
    }, svg('title', { id: titleId }, caption), svg('desc', { id: descId }, description));

    // Gridlines and count ticks
    const grid = svg('g', { class: 'chart-grid' });
    for (let v = 0; v <= scale.max + 1e-9; v += scale.step) {
        grid.appendChild(svg('line', { x1: m.left, x2: W - m.right, y1: y(v), y2: y(v), class: v === 0 ? 'chart-baseline' : 'chart-gridline' }));
        grid.appendChild(svg('text', { x: m.left - 8, y: y(v) + 4, class: 'chart-tick', 'text-anchor': 'end' }, fmtNum(v, 1)));
    }
    chart.appendChild(grid);

    // Bars, each with a full-height hit area and a native tooltip
    const barLayer = svg('g', { class: 'chart-bars' });
    bins.forEach((bin) => {
        const x0 = x(start(bin));
        const x1 = x(end(bin));
        const count = isNum(bin.count) ? bin.count : 0;
        const tip = bin.label + '%: ' + count + (count === 1 ? ' student' : ' students')
            + (isNum(bin.expected) ? ' (normal curve expects ' + fmtNum(bin.expected, 1) + ')' : '');
        const group = svg('g', { class: 'chart-bin' }, svg('title', null, tip),
            svg('rect', { x: x0, y: m.top, width: Math.max(0, x1 - x0), height: plotH, class: 'chart-hit' }));
        // 1px inset on each side leaves the 2px surface gap between neighbouring bars
        const width = Math.min(Math.max(0, x1 - x0 - 2), 64);
        const left = (x0 + x1) / 2 - width / 2;
        if (count > 0) {
            group.appendChild(svg('path', { d: columnPath(left, y(count), width, base), class: 'chart-bar' }));
            group.appendChild(svg('text', { x: (x0 + x1) / 2, y: y(count) - 6, class: 'chart-value', 'text-anchor': 'middle' }, String(count)));
        }
        group.appendChild(svg('text', { x: (x0 + x1) / 2, y: base + 16, class: 'chart-tick', 'text-anchor': 'middle' }, String(bin.label)));
        barLayer.appendChild(group);
    });
    chart.appendChild(barLayer);

    // Fitted normal curve through the expected count at each bin's midpoint
    const curvePoints = bins.filter((b) => isNum(b.expected))
        .map((b) => [x((start(b) + end(b)) / 2), y(b.expected)]);
    if (curvePoints.length > 1) {
        chart.appendChild(svg('path', { d: smoothPath(curvePoints), class: 'chart-curve' }));
    }

    // Mean and median markers; labels go on opposite sides so they never sit on top of each other
    const mean = stats && isNum(stats.mean) ? stats.mean : null;
    const median = stats && isNum(stats.median) ? stats.median : null;
    const marker = (value, label, cls, side) => {
        const px = x(Math.min(hi, Math.max(lo, value)));
        const anchorStart = side === 'right' ? px < W - m.right - 90 : px < m.left + 90;
        return svg('g', { class: 'chart-marker ' + cls },
            svg('line', { x1: px, x2: px, y1: 20, y2: base }),
            svg('text', { x: anchorStart ? px + 5 : px - 5, y: 16, 'text-anchor': anchorStart ? 'start' : 'end', class: 'chart-marker-label' },
                label + ' ' + fmtPct(value)));
    };
    if (mean !== null) {
        chart.appendChild(marker(mean, 'Mean', 'is-mean', median !== null && median > mean ? 'left' : 'right'));
    }
    if (median !== null) {
        chart.appendChild(marker(median, 'Median', 'is-median', mean !== null && median > mean ? 'right' : 'left'));
    }
    chart.appendChild(svg('text', { x: m.left + plotW / 2, y: H - 6, class: 'chart-axis-title', 'text-anchor': 'middle' }, 'Score (%)'));

    const legend = h('ul', { class: 'chart-legend', 'aria-label': 'Legend' },
        h('li', null, h('span', { class: 'key key-bar', 'aria-hidden': 'true' }), 'Students per band'),
        h('li', null, h('span', { class: 'key key-curve', 'aria-hidden': 'true' }), 'Fitted normal curve'),
        h('li', null, h('span', { class: 'key key-mean', 'aria-hidden': 'true' }), 'Mean'),
        h('li', null, h('span', { class: 'key key-median', 'aria-hidden': 'true' }), 'Median'));

    const table = h('details', { class: 'chart-data' },
        h('summary', null, 'Show data as a table'),
        h('table', { class: 'data-table compact' },
            h('thead', null, h('tr', null, h('th', { scope: 'col' }, 'Band (%)'), h('th', { scope: 'col', class: 'num' }, 'Students'),
                h('th', { scope: 'col', class: 'num' }, 'Expected (normal)'))),
            h('tbody', null, bins.map((b) => h('tr', null,
                h('th', { scope: 'row' }, String(b.label)),
                h('td', { class: 'num' }, fmtNum(b.count, 0)),
                h('td', { class: 'num' }, fmtNum(b.expected, 2)))))));

    return h('figure', { class: 'chart-figure' }, legend, chart, table);
}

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
