/**
 * Shared client state: who is signed in, what they may do, the saved runs they can see, and the
 * run and section currently selected in the scope ribbon. Views read it; the ribbon and the
 * runs screen change it. Changes are announced through a tiny event bus.
 *
 * Nothing here is a security boundary: permissions only decide what to show. The server checks
 * every request again.
 */
import { api, setCsrfToken } from './api.js';

const listeners = new Map();
const cache = new Map();

export const state = {
    publicInfo: null,
    me: null,
    runs: null,
    runId: null,
    section: null,
};

/** Subscribes to 'session', 'runs', 'run' or 'section'; returns an unsubscribe function. */
export function on(event, handler) {
    if (!listeners.has(event)) {
        listeners.set(event, new Set());
    }
    listeners.get(event).add(handler);
    return () => listeners.get(event).delete(handler);
}

function emit(event, detail) {
    for (const handler of listeners.get(event) || []) {
        try {
            handler(detail);
        } catch (error) {
            console.error(error);
        }
    }
}

// --------------------------------------------------------------------- session

/** Stores the /api/me response (or the same shape built after sign-in). */
export function setSession(me) {
    const user = me.user || {};
    const scope = me.scope || {};
    state.me = {
        user,
        permissions: new Set(Array.isArray(me.permissions) ? me.permissions : []),
        scope: {
            allSections: scope.allSections === true,
            sections: Array.isArray(scope.sections) ? scope.sections.map(String) : [],
            selfOnly: scope.selfOnly === true,
        },
        sessionExpiresAt: me.sessionExpiresAt || null,
    };
    setCsrfToken(me.csrfToken);
    emit('session', state.me);
}

export function clearSession() {
    state.me = null;
    state.runs = null;
    state.runId = null;
    state.section = null;
    cache.clear();
    setCsrfToken(null);
    emit('session', null);
}

export function signedIn() {
    return state.me !== null;
}

export function can(permission) {
    if (state.me === null || !state.me.permissions.has(permission)) {
        return false;
    }
    // Grading jobs cover the whole class; the server enforces the same scope check.
    return !['RUN_GRADING', 'CANCEL_GRADING'].includes(permission) || state.me.scope.allSections;
}

/** True for anyone who sees other students (staff); false for a student limited to themselves. */
export function isStaff() {
    return state.me !== null && !state.me.scope.selfOnly;
}

/** Teaches this section (assigned to it), as opposed to seeing it through all-sections access. */
export function teaches(sectionId) {
    if (!state.me) {
        return false;
    }
    const wanted = String(sectionId).toLowerCase();
    return state.me.scope.sections.some((s) => s.toLowerCase() === wanted);
}

/** One line describing what the signed-in user can see, e.g. "Teaching assistant · Section G1 only". */
export function scopeSummary() {
    if (!state.me) {
        return '';
    }
    const { user, scope } = state.me;
    const role = user.roleLabel || user.role || 'Signed in';
    let reach;
    if (scope.selfOnly) {
        reach = 'your own results only';
    } else if (scope.allSections) {
        reach = 'all sections';
    } else if (scope.sections.length === 0) {
        reach = 'no sections assigned';
    } else if (scope.sections.length === 1) {
        reach = 'Section ' + scope.sections[0] + ' only';
    } else {
        reach = 'Sections ' + scope.sections.join(', ');
    }
    return role + ' · ' + reach;
}

// ------------------------------------------------------------------------ runs

function prefKey() {
    return state.me ? 'ag.prefs.' + String(state.me.user.username || '').toLowerCase() : null;
}

function readPrefs() {
    const key = prefKey();
    if (!key) {
        return {};
    }
    try {
        const value = JSON.parse(window.localStorage.getItem(key) || '{}');
        return value && typeof value === 'object' ? value : {};
    } catch (ignored) {
        return {};
    }
}

function writePrefs() {
    const key = prefKey();
    if (!key) {
        return;
    }
    try {
        window.localStorage.setItem(key, JSON.stringify({ runId: state.runId, section: state.section }));
    } catch (ignored) {
        // storage unavailable (private window, blocked site data): selections just are not remembered
    }
}

/** Loads the saved runs the user may see and keeps (or picks) the selected run. */
export async function loadRuns() {
    if (!can('VIEW_RUNS')) {
        state.runs = [];
        state.runId = null;
        emit('runs', state.runs);
        return state.runs;
    }
    const body = await api.get('/api/runs');
    const runs = Array.isArray(body.runs) ? body.runs : [];
    state.runs = runs;
    const prefs = readPrefs();
    const has = (id) => id && runs.some((r) => r.runId === id);
    let runId = has(state.runId) ? state.runId : has(prefs.runId) ? prefs.runId : null;
    if (!runId && runs.length > 0) {
        const latest = runs.find((r) => r.latest === true);
        runId = (latest || runs[0]).runId;
    }
    const changed = runId !== state.runId;
    state.runId = runId;
    if (state.section === null && prefs.section && sectionsOf(runId).includes(prefs.section)) {
        state.section = prefs.section;
    }
    if (state.section !== null && !sectionsOf(runId).includes(state.section)) {
        state.section = null;
    }
    emit('runs', runs);
    if (changed) {
        emit('run', runId);
    }
    return runs;
}

function sectionsOf(runId) {
    const run = (state.runs || []).find((r) => r.runId === runId);
    return run && Array.isArray(run.sections) ? run.sections.map(String) : [];
}

export function currentRun() {
    return (state.runs || []).find((r) => r.runId === state.runId) || null;
}

/** Sections of the selected run the user may look at (the server already filtered them). */
export function visibleSections() {
    return sectionsOf(state.runId);
}

export function selectRun(runId) {
    if (runId === state.runId) {
        return;
    }
    state.runId = runId;
    if (state.section !== null && !sectionsOf(runId).includes(state.section)) {
        state.section = null;
    }
    writePrefs();
    emit('run', runId);
}

/** null means every visible section. */
export function selectSection(section) {
    const value = section || null;
    if (value === state.section) {
        return;
    }
    state.section = value;
    writePrefs();
    emit('section', value);
}

// ----------------------------------------------------------------------- cache

/**
 * Memoises a request by key for the lifetime of the session, so moving between screens does not
 * refetch the same run. A failed request is forgotten so it can be retried.
 */
export function cached(key, loader) {
    if (!cache.has(key)) {
        const promise = loader().catch((error) => {
            cache.delete(key);
            throw error;
        });
        cache.set(key, promise);
    }
    return cache.get(key);
}

/** Drops cached responses whose key starts with the prefix (all of them when omitted). */
export function invalidate(prefix = '') {
    for (const key of [...cache.keys()]) {
        if (key.startsWith(prefix)) {
            cache.delete(key);
        }
    }
}
