/**
 * DOM building and formatting helpers.
 *
 * Every piece of server data reaches the page through h()/svg(), which only ever create text
 * nodes and set attributes. Nothing in the app assigns HTML strings, so a test description,
 * a student's printed output or a username can never become markup.
 */

const SVG_NS = 'http://www.w3.org/2000/svg';

// Properties that must be set on the element rather than as attributes.
const PROPERTIES = new Set(['value', 'checked', 'selected', 'indeterminate']);

/** Only same-origin relative links, in-app hash links and blob downloads are allowed. */
export function safeUrl(url) {
    const text = String(url);
    if (text.startsWith('#') || text.startsWith('blob:')) {
        return text;
    }
    if (text.startsWith('/') && !text.startsWith('//') && !text.startsWith('/\\')) {
        return text;
    }
    if (/^[A-Za-z0-9_./-]+$/.test(text) && !text.includes('..')) {
        return text;
    }
    return '#/';
}

function applyAttrs(el, attrs) {
    if (!attrs) {
        return;
    }
    for (const [key, value] of Object.entries(attrs)) {
        if (value === undefined || value === null || value === false || PROPERTIES.has(key)) {
            continue;
        }
        if (key.startsWith('on')) {
            if (typeof value !== 'function') {
                throw new TypeError('Event handlers must be functions: ' + key);
            }
            el.addEventListener(key.slice(2).toLowerCase(), value);
        } else if (key === 'style') {
            // The CSP forbids inline style attributes; styles are classes or CSSOM writes.
            throw new TypeError('Use classes or element.style instead of a style attribute');
        } else if (key === 'class') {
            const names = Array.isArray(value) ? value.filter(Boolean).join(' ') : String(value);
            if (names) {
                el.setAttribute('class', names);
            }
        } else if (key === 'dataset') {
            for (const [name, data] of Object.entries(value)) {
                el.dataset[name] = String(data);
            }
        } else if (key === 'href' || key === 'src' || key === 'action') {
            el.setAttribute(key, safeUrl(value));
        } else if (value === true) {
            el.setAttribute(key, '');
        } else {
            el.setAttribute(key, String(value));
        }
    }
}

/** Sets value/checked/selected after the children exist, so a select can pick its option. */
function applyProperties(el, attrs) {
    if (!attrs) {
        return;
    }
    for (const key of PROPERTIES) {
        if (Object.prototype.hasOwnProperty.call(attrs, key) && attrs[key] !== undefined && attrs[key] !== null) {
            el[key] = attrs[key];
        }
    }
}

function append(el, children) {
    for (const child of children) {
        if (child === null || child === undefined || child === false || child === true) {
            continue;
        }
        if (Array.isArray(child)) {
            append(el, child);
        } else if (child instanceof Node) {
            el.appendChild(child);
        } else {
            el.appendChild(document.createTextNode(String(child)));
        }
    }
}

/**
 * Creates an HTML element. Attributes whose value is null, undefined or false are skipped;
 * "onclick"-style keys take functions and become event listeners; strings become text nodes.
 */
export function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    applyAttrs(el, attrs);
    append(el, children);
    applyProperties(el, attrs);
    return el;
}

/** Same as h() for SVG elements. */
export function svg(tag, attrs, ...children) {
    const el = document.createElementNS(SVG_NS, tag);
    applyAttrs(el, attrs);
    append(el, children);
    return el;
}

/** Removes every child of an element, then appends the given children. */
export function replace(el, ...children) {
    while (el.firstChild) {
        el.removeChild(el.firstChild);
    }
    append(el, children);
    return el;
}

let idCounter = 0;

/** A unique id for label/aria wiring. */
export function uid(prefix = 'id') {
    idCounter += 1;
    return prefix + '-' + idCounter;
}

// ------------------------------------------------------------------ formatting

const DASH = '—';

export function isNum(value) {
    return typeof value === 'number' && Number.isFinite(value);
}

/** A number with up to `digits` decimals, trailing zeros dropped; a dash when unavailable. */
export function fmtNum(value, digits = 1) {
    if (!isNum(value)) {
        return DASH;
    }
    return value.toLocaleString(undefined, { maximumFractionDigits: digits, minimumFractionDigits: 0 });
}

/** A value already on a 0-100 scale. */
export function fmtPct(value, digits = 1) {
    return isNum(value) ? fmtNum(value, digits) + '%' : DASH;
}

/** A 0-1 rate shown as a percentage. */
export function fmtRate(value, digits = 0) {
    return isNum(value) ? fmtNum(value * 100, digits) + '%' : DASH;
}

export function fmtMarks(awarded, max) {
    return fmtNum(awarded, 2) + ' / ' + fmtNum(max, 2);
}

/** Run ids look like 20261013-120000; show them as a readable date when they do. */
export function fmtRunId(runId) {
    const m = /^(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})(\d{2})(-\d+)?$/.exec(String(runId || ''));
    if (!m) {
        return String(runId || '');
    }
    const date = new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), Number(m[4]), Number(m[5]), Number(m[6]));
    return fmtDateTime(date) + (m[7] ? ' (' + m[7].slice(1) + ')' : '');
}

/** ISO date-time (local run time or UTC instant) as a short local string. */
export function fmtDateTime(value) {
    if (!value) {
        return DASH;
    }
    const date = value instanceof Date ? value : new Date(value);
    if (Number.isNaN(date.getTime())) {
        return String(value);
    }
    return date.toLocaleString(undefined, {
        day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit',
    });
}

/** Up to two initials from a display name, e.g. "Prof. Lim (course coordinator)" gives "PL". */
export function initials(name) {
    const words = String(name || '?').replace(/\(.*?\)/g, ' ').split(/[\s._-]+/)
        .map((w) => w.replace(/[^\p{L}\p{N}]/gu, '')).filter(Boolean);
    if (words.length === 0) {
        return '?';
    }
    const first = words[0][0];
    const last = words.length > 1 ? words[words.length - 1][0] : '';
    return (first + last).toUpperCase();
}

export function plural(n, word, many) {
    return fmtNum(n, 0) + ' ' + (n === 1 ? word : (many || word + 's'));
}

/** Lower-case CSS-safe token for class names built from server enums, e.g. "COMPILE_ERROR". */
export function token(value) {
    return String(value || '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
}

/** Case-insensitive id comparison (sections are saved with their original case). */
export function sameId(a, b) {
    return String(a === null || a === undefined ? '' : a).toLowerCase()
        === String(b === null || b === undefined ? '' : b).toLowerCase();
}

/** Delays fn until calls stop for ms milliseconds (search boxes). */
export function debounce(fn, ms = 150) {
    let timer = null;
    return (...args) => {
        clearTimeout(timer);
        timer = setTimeout(() => fn(...args), ms);
    };
}

/** Visually hidden text for screen readers. */
export function srOnly(text) {
    return h('span', { class: 'sr-only' }, text);
}
