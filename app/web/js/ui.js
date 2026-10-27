/**
 * Shared interface pieces: icons, toasts, dialogs, cards, pills, segmented controls and the
 * loading / empty / error / forbidden states every screen uses.
 */
import { h, svg, replace, uid, token } from './dom.js';

// ----------------------------------------------------------------------- icons

// 24x24 stroke icons drawn for this app. Each entry is a list of [element, attributes].
const ICONS = {
    check: [['path', { d: 'M5 12.5l4.5 4.5L19 7.5' }]],
    cross: [['path', { d: 'M6.5 6.5l11 11M17.5 6.5l-11 11' }]],
    alert: [['path', { d: 'M12 3.8L2.9 19.6h18.2z' }], ['path', { d: 'M12 10v4.4M12 16.9v.2' }]],
    clock: [['circle', { cx: 12, cy: 12, r: 8.5 }], ['path', { d: 'M12 7.5V12l3 2' }]],
    minus: [['path', { d: 'M6 12h12' }]],
    half: [['circle', { cx: 12, cy: 12, r: 8.5 }], ['path', { d: 'M12 3.5a8.5 8.5 0 0 1 0 17z', class: 'icon-fill' }]],
    ban: [['circle', { cx: 12, cy: 12, r: 8.5 }], ['path', { d: 'M6 6l12 12' }]],
    code: [['path', { d: 'M8.5 7.5L4 12l4.5 4.5M15.5 7.5L20 12l-4.5 4.5' }]],
    menu: [['path', { d: 'M4 7h16M4 12h16M4 17h16' }]],
    logout: [['path', { d: 'M14.5 4h3.5a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-3.5' }], ['path', { d: 'M10 16.5L5.5 12 10 7.5M5.5 12H16' }]],
    download: [['path', { d: 'M12 4v11M7.5 10.5L12 15l4.5-4.5M5 20h14' }]],
    play: [['path', { d: 'M8 5.5v13l10.5-6.5z' }]],
    stop: [['rect', { x: 6.5, y: 6.5, width: 11, height: 11, rx: 1.5 }]],
    refresh: [['path', { d: 'M19.5 12a7.5 7.5 0 1 1-2.2-5.3' }], ['path', { d: 'M19.5 4.5v4.5H15' }]],
    search: [['circle', { cx: 11, cy: 11, r: 6.5 }], ['path', { d: 'M16 16l4 4' }]],
    eye: [['path', { d: 'M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z' }], ['circle', { cx: 12, cy: 12, r: 2.8 }]],
    eyeOff: [['path', { d: 'M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z' }], ['path', { d: 'M4 4l16 16' }]],
    lock: [['rect', { x: 5, y: 11, width: 14, height: 9, rx: 2 }], ['path', { d: 'M8.5 11V8a3.5 3.5 0 0 1 7 0v3' }]],
    info: [['circle', { cx: 12, cy: 12, r: 8.5 }], ['path', { d: 'M12 11v5M12 7.9v.2' }]],
    file: [['path', { d: 'M7 3.5h7l4.5 4.5v12.5H7z' }], ['path', { d: 'M14 3.5V8h4.5' }]],
    chevronRight: [['path', { d: 'M9.5 6l6 6-6 6' }]],
    chevronLeft: [['path', { d: 'M14.5 6l-6 6 6 6' }]],
    chevronDown: [['path', { d: 'M6 9.5l6 6 6-6' }]],
    users: [['circle', { cx: 9, cy: 8, r: 3.5 }], ['path', { d: 'M2.5 20c.8-3.5 3.4-5.5 6.5-5.5s5.7 2 6.5 5.5M16 4.8a3.5 3.5 0 0 1 0 6.4M18 14.8c1.8.7 3 2.4 3.5 5.2' }]],
    key: [['circle', { cx: 8, cy: 15, r: 3.5 }], ['path', { d: 'M10.5 12.5L19 4M16 7l2.5 2.5' }]],
    plus: [['path', { d: 'M12 5v14M5 12h14' }]],
    flag: [['path', { d: 'M6 20.5V4M6 4.5h10.5l-2 4 2 4H6' }]],
    scope: [['circle', { cx: 12, cy: 12, r: 8.5 }], ['circle', { cx: 12, cy: 12, r: 3.5 }]],
    arrowLeft: [['path', { d: 'M19 12H5.5M11 6l-6 6 6 6' }]],
    arrowRight: [['path', { d: 'M5 12h13.5M13 6l6 6-6 6' }]],
    book: [['path', { d: 'M4.5 5.5c2.5-1 5-1 7.5.8 2.5-1.8 5-1.8 7.5-.8v13c-2.5-1-5-1-7.5.8-2.5-1.8-5-1.8-7.5-.8z' }], ['path', { d: 'M12 6.3v13' }]],
    chart: [['path', { d: 'M4 20h16' }], ['path', { d: 'M7 16.5v-5M12 16.5v-9M17 16.5v-3' }]],
    shield: [['path', { d: 'M12 3.5l7 2.8v5.2c0 4.4-3 7.7-7 9-4-1.3-7-4.6-7-9V6.3z' }], ['path', { d: 'M9 12l2 2 4-4' }]],
    history: [['path', { d: 'M4.5 12a7.5 7.5 0 1 0 2.2-5.3' }], ['path', { d: 'M4.5 4.5V9H9' }], ['path', { d: 'M12 8v4.3l2.8 1.7' }]],
    trendUp: [['path', { d: 'M4 16.5l5.5-5.5 4 4L20 8.5' }], ['path', { d: 'M15 8.5h5v5' }]],
    trendDown: [['path', { d: 'M4 7.5l5.5 5.5 4-4 6.5 6.5' }], ['path', { d: 'M15 15.5h5v-5' }]],
    edit: [['path', { d: 'M5 19l1-4.2L15.6 5.2a2 2 0 0 1 2.8 0l.4.4a2 2 0 0 1 0 2.8L9.2 18z' }], ['path', { d: 'M5 19h14' }]],
};

/** An inline SVG icon; decorative unless a label is given. */
export function icon(name, label) {
    const parts = ICONS[name] || ICONS.info;
    const attrs = { class: 'icon icon-' + name, viewBox: '0 0 24 24', focusable: 'false' };
    if (label) {
        attrs.role = 'img';
        attrs['aria-label'] = label;
    } else {
        attrs['aria-hidden'] = 'true';
    }
    return svg('svg', attrs, parts.map(([tag, a]) => svg(tag, a)));
}

// ---------------------------------------------------------------------- toasts

/**
 * Shows a short notice. index.html holds two persistent live regions (polite for notices,
 * assertive for errors) so screen readers announce each toast as it is added.
 */
export function toast(message, kind = 'info', timeout = 5000) {
    const region = document.getElementById(kind === 'error' ? 'toast-alerts' : 'toast-notes');
    if (!region) {
        return;
    }
    const item = h('div', { class: ['toast', 'toast-' + kind] },
        icon(kind === 'error' ? 'alert' : kind === 'success' ? 'check' : 'info'),
        h('p', { class: 'toast-text' }, message));
    const close = () => item.remove();
    item.appendChild(h('button', { type: 'button', class: 'icon-button toast-close', 'aria-label': 'Dismiss', onclick: close },
        icon('cross')));
    region.appendChild(item);
    while (region.children.length > 4) {
        region.firstElementChild.remove();
    }
    if (timeout > 0) {
        setTimeout(close, kind === 'error' ? timeout * 2 : timeout);
    }
}

/** Reports a failed request: a toast with the server's message. */
export function toastError(error) {
    if (error && error.name === 'AbortError') {
        return;
    }
    toast(error && error.message ? error.message : 'Something went wrong.', 'error');
}

// --------------------------------------------------------------------- dialogs

/**
 * Opens a modal dialog. `content` is a node (or nodes); `actions` are buttons
 * {label, kind, onClick}. An onClick returning false (or a promise of false) keeps it open.
 * Resolves with the label of the action that closed it, or null when dismissed.
 */
export function openDialog({ title, content, actions = [], wide = false, className = '' }) {
    const titleId = uid('dialog-title');
    const previous = document.activeElement;
    const dialog = h('dialog', { class: ['dialog', wide ? 'dialog-wide' : '', className], 'aria-labelledby': titleId });
    let resolveResult;
    const result = new Promise((resolve) => { resolveResult = resolve; });
    let closedWith = null;

    const close = (label) => {
        closedWith = label;
        if (dialog.open) {
            dialog.close();
        }
    };
    dialog.addEventListener('close', () => {
        dialog.remove();
        if (previous && typeof previous.focus === 'function' && document.contains(previous)) {
            previous.focus();
        }
        resolveResult(closedWith);
    });
    // A click on the backdrop (outside the panel) dismisses.
    dialog.addEventListener('click', (event) => {
        if (event.target === dialog) {
            close(null);
        }
    });

    const buttons = actions.map((action) => {
        const button = h('button', {
            type: 'button',
            class: ['button', 'button-' + (action.kind || 'secondary')],
            onclick: async () => {
                if (!action.onClick) {
                    close(action.label);
                    return;
                }
                button.disabled = true;
                try {
                    const keep = await action.onClick();
                    if (keep !== false) {
                        close(action.label);
                    }
                } catch (error) {
                    // keep the dialog open so the user can correct and retry
                    toastError(error);
                } finally {
                    button.disabled = false;
                }
            },
        }, action.label);
        return button;
    });

    dialog.appendChild(h('div', { class: 'dialog-panel' },
        h('header', { class: 'dialog-head' },
            h('h2', { id: titleId, class: 'dialog-title' }, title),
            h('button', { type: 'button', class: 'icon-button', 'aria-label': 'Close', onclick: () => close(null) }, icon('cross'))),
        h('div', { class: 'dialog-body' }, content),
        buttons.length ? h('footer', { class: 'dialog-foot' }, buttons) : null));
    document.body.appendChild(dialog);
    dialog.showModal();
    return { dialog, close, result };
}

/** Shows text (tester output, diagnostic evidence) as preformatted text. Never parsed as HTML. */
export function showText(title, text, note) {
    return openDialog({
        title,
        wide: true,
        content: [
            note ? h('p', { class: 'muted small' }, note) : null,
            h('pre', { class: 'pre-block', tabindex: '0' }, text === null || text === undefined || text === '' ? '(empty)' : String(text)),
        ],
        actions: [{ label: 'Close', kind: 'primary' }],
    });
}

export async function confirmDialog(title, message, confirmLabel = 'Confirm', kind = 'primary', cancelLabel = 'Cancel') {
    const { result } = openDialog({
        title,
        content: h('p', null, message),
        actions: [{ label: cancelLabel, kind: 'secondary' }, { label: confirmLabel, kind }],
    });
    return (await result) === confirmLabel;
}

// ---------------------------------------------------------------- building blocks

/** A surface card with an optional heading row. */
export function card({ title, subtitle, actions, className = '', id, headingLevel = 'h2' }, ...body) {
    const headingId = id || (title ? uid('card') : null);
    return h('section', { class: ['card', className], 'aria-labelledby': headingId },
        title ? h('header', { class: 'card-head' },
            h('div', { class: 'card-titles' },
                h(headingLevel, { class: 'card-title', id: headingId }, title),
                subtitle ? h('p', { class: 'card-subtitle' }, subtitle) : null),
            actions ? h('div', { class: 'card-actions' }, actions) : null) : null,
        h('div', { class: 'card-body' }, body));
}

/** The title row of a screen. */
export function pageHeader(title, subtitle, actions) {
    return h('header', { class: 'page-head' },
        h('div', { class: 'page-titles' },
            h('h1', { class: 'page-title', tabindex: '-1' }, title),
            subtitle ? h('p', { class: 'page-subtitle' }, subtitle) : null),
        actions ? h('div', { class: 'page-actions' }, actions) : null);
}

export function button(label, { kind = 'secondary', iconName, onClick, disabled, type = 'button', small, ariaLabel } = {}) {
    return h('button', {
        type,
        class: ['button', 'button-' + kind, small ? 'button-small' : ''],
        onclick: onClick,
        disabled: disabled === true,
        'aria-label': ariaLabel,
    }, iconName ? icon(iconName) : null, label ? h('span', null, label) : null);
}

/** A small rounded label; `tone` picks the colour (ok, warn, bad, info, neutral, accent). */
export function pill(label, tone = 'neutral', iconName) {
    return h('span', { class: ['pill', 'pill-' + tone] }, iconName ? icon(iconName) : null, label);
}

const STATUS = {
    FULL_MARKS: ['ok', 'check'],
    PARTIAL: ['warn', 'half'],
    ZERO: ['bad', 'cross'],
    TIMEOUT: ['bad', 'clock'],
    RUNTIME_ERROR: ['bad', 'alert'],
    COMPILE_ERROR: ['bad', 'code'],
    MISSING: ['neutral', 'ban'],
    NOT_GRADED: ['neutral', 'minus'],
};

/** Sub-question status (marking.GradeStatus) as icon + label. */
export function statusPill(status, label) {
    const [tone, iconName] = STATUS[status] || ['neutral', 'info'];
    return pill(label || String(status || 'Unknown'), tone, iconName);
}

const OUTCOMES = {
    PASSED: ['ok', 'check'],
    FAILED: ['bad', 'cross'],
    EXCEPTION: ['bad', 'alert'],
    NOT_RUN: ['neutral', 'minus'],
};

/** Test-case outcome (marking.TestOutcome) as icon + label. */
export function outcomeBadge(outcome, label) {
    const [tone, iconName] = OUTCOMES[outcome] || ['neutral', 'info'];
    return h('span', { class: ['outcome', 'outcome-' + tone] }, icon(iconName), h('span', null, label || String(outcome || '')));
}

export const ROLE_TONES = { ADMIN: 'admin', PROFESSOR: 'professor', TA: 'ta', STUDENT: 'student' };

export function roleBadge(role, label) {
    return h('span', { class: ['role-badge', 'role-' + (ROLE_TONES[role] || 'other')] }, label || String(role || ''));
}

/**
 * A single-choice segmented control (radio group) with arrow-key movement.
 * options: [{value, label}]; calls onChange(value) when the choice changes.
 */
export function segmented({ label, options, value, onChange, className = '' }) {
    const group = h('div', { class: ['segmented', className], role: 'radiogroup', 'aria-label': label });
    const buttons = options.map((option) => h('button', {
        type: 'button',
        role: 'radio',
        class: 'segment',
        'aria-checked': String(option.value === value),
        tabindex: option.value === value ? '0' : '-1',
        dataset: { value: option.value === null ? '' : String(option.value) },
        onclick: () => choose(option.value, true),
    }, option.label));
    if (!buttons.some((b) => b.getAttribute('tabindex') === '0') && buttons.length) {
        buttons[0].setAttribute('tabindex', '0');
    }
    function choose(next, notify) {
        buttons.forEach((b, i) => {
            const selected = options[i].value === next;
            b.setAttribute('aria-checked', String(selected));
            b.setAttribute('tabindex', selected ? '0' : '-1');
        });
        if (notify && next !== value) {
            value = next;
            onChange(next);
        }
    }
    group.addEventListener('keydown', (event) => {
        const index = buttons.indexOf(document.activeElement);
        if (index < 0) {
            return;
        }
        let next = -1;
        if (event.key === 'ArrowRight' || event.key === 'ArrowDown') {
            next = (index + 1) % buttons.length;
        } else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') {
            next = (index - 1 + buttons.length) % buttons.length;
        } else if (event.key === 'Home') {
            next = 0;
        } else if (event.key === 'End') {
            next = buttons.length - 1;
        }
        if (next >= 0) {
            event.preventDefault();
            buttons[next].focus();
            choose(options[next].value, true);
        }
    });
    group.append(...buttons);
    return group;
}

/** A labelled form field wrapping an input/select. */
export function field(labelText, control, { hint, className = '' } = {}) {
    if (!control.id) {
        control.id = uid('field');
    }
    const hintNode = hint ? h('p', { class: 'field-hint', id: control.id + '-hint' }, hint) : null;
    if (hintNode) {
        control.setAttribute('aria-describedby', hintNode.id);
    }
    return h('div', { class: ['field', className] }, h('label', { for: control.id, class: 'field-label' }, labelText), control, hintNode);
}

// ------------------------------------------------------------------- states

/** Placeholder blocks shown while a screen loads. */
export function skeleton(kind = 'page') {
    const bar = (cls) => h('div', { class: ['skeleton', cls] });
    const wrap = h('div', { class: 'skeleton-wrap', 'aria-busy': 'true', 'aria-label': 'Loading' });
    if (kind === 'table') {
        wrap.append(bar('skeleton-line skeleton-wide'), ...Array.from({ length: 6 }, () => bar('skeleton-row')));
    } else {
        wrap.append(
            h('div', { class: 'skeleton-tiles' }, Array.from({ length: 4 }, () => bar('skeleton-tile'))),
            bar('skeleton-chart'),
            ...Array.from({ length: 3 }, () => bar('skeleton-row')));
    }
    return wrap;
}

export function emptyState({ title, body, actions, iconName = 'file', tone = 'neutral', level = 'h2' }) {
    return h('div', { class: ['state', 'state-' + tone] },
        h('div', { class: 'state-icon' }, icon(iconName)),
        h(level, { class: 'state-title' }, title),
        body ? (Array.isArray(body) ? h('div', { class: 'state-body' }, body) : h('p', { class: 'state-body' }, body)) : null,
        actions ? h('div', { class: 'state-actions' }, actions) : null);
}

export function forbiddenState(message) {
    return emptyState({
        iconName: 'lock',
        tone: 'warn',
        level: 'h1',
        title: 'Not available for your role',
        body: message || 'Your account does not include access to this page. Ask a course administrator if you need it.',
        actions: h('a', { class: 'button button-secondary', href: '#/' }, 'Go to your start page'),
    });
}

export function notFoundState(what) {
    return emptyState({
        iconName: 'search',
        level: 'h1',
        title: 'Page not found',
        body: what || 'There is no page at this address.',
        actions: h('a', { class: 'button button-secondary', href: '#/' }, 'Go to your start page'),
    });
}

/** The state for a failed load: forbidden and not-found get their own wording. */
export function errorState(error, onRetry) {
    if (error && error.status === 403) {
        return forbiddenState(error.message);
    }
    if (error && error.status === 404) {
        return notFoundState(error.message);
    }
    return emptyState({
        iconName: 'alert',
        tone: 'bad',
        level: 'h1',
        title: 'Could not load this page',
        body: error && error.message ? error.message : 'Something went wrong.',
        actions: onRetry ? button('Try again', { iconName: 'refresh', onClick: onRetry }) : null,
    });
}

/** Replaces a container's content with a skeleton, runs the loader, then shows its result or an error. */
export async function loadInto(container, loader, { kind = 'page', isAlive = () => true } = {}) {
    replace(container, skeleton(kind));
    try {
        const node = await loader();
        if (isAlive()) {
            replace(container, node);
        }
    } catch (error) {
        if (error && error.name === 'AbortError') {
            return;
        }
        if (isAlive()) {
            replace(container, errorState(error, () => loadInto(container, loader, { kind, isAlive })));
        }
    }
}

export { token };
