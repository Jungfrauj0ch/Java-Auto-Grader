/**
 * Hash router. Routes look like "#/students/2023-2024-fen.lai.2022"; patterns use ":name" for a
 * path parameter. Parameters are URI-decoded and only ever used as text or re-encoded API paths.
 */

/** Splits the current hash into a path ("/students/x") and its query parameters. */
export function parseHash(hash = window.location.hash) {
    const raw = hash.replace(/^#/, '') || '/';
    const [pathPart, queryPart] = raw.split('?', 2);
    const path = ('/' + pathPart.replace(/^\/+/, '')).replace(/\/+$/, '') || '/';
    return { path, query: new URLSearchParams(queryPart || '') };
}

function decode(segment) {
    try {
        return decodeURIComponent(segment);
    } catch (ignored) {
        return segment;
    }
}

/** Finds the first route whose pattern matches the path; returns {route, params} or null. */
export function match(routes, path) {
    const parts = path.split('/').filter(Boolean);
    for (const route of routes) {
        const pattern = route.path.split('/').filter(Boolean);
        if (pattern.length !== parts.length) {
            continue;
        }
        const params = {};
        let ok = true;
        for (let i = 0; i < pattern.length; i++) {
            if (pattern[i].startsWith(':')) {
                params[pattern[i].slice(1)] = decode(parts[i]);
            } else if (pattern[i] !== parts[i]) {
                ok = false;
                break;
            }
        }
        if (ok) {
            return { route, params };
        }
    }
    return null;
}

/** Builds a hash link from segments, encoding each one: link('students', name). */
export function link(...segments) {
    return '#/' + segments.map((s) => encodeURIComponent(String(s))).join('/');
}

export function navigate(hash, { replace = false } = {}) {
    const target = hash.startsWith('#') ? hash : '#' + hash;
    if (replace) {
        window.history.replaceState(null, '', target);
        window.dispatchEvent(new HashChangeEvent('hashchange'));
    } else if (window.location.hash === target) {
        window.dispatchEvent(new HashChangeEvent('hashchange'));
    } else {
        window.location.hash = target;
    }
}

/** Calls handler(parsed) now and on every hash change. */
export function startRouter(handler) {
    window.addEventListener('hashchange', () => handler(parseHash()));
    handler(parseHash());
}
