/**
 * Thin client for the dashboard API (see app/web/API.md).
 *
 * - Sends the session cookie (same origin) and, on every POST/PUT/DELETE, the X-CSRF-Token
 *   handed out by /api/login and /api/me.
 * - Turns the error envelope {"error": {status, code, message}} into an ApiError.
 * - Reports a lost session (401 other than a failed sign-in) to the app, which shows sign-in.
 */

let csrfToken = null;
let sessionLostHandler = null;

/** A failed request: HTTP status, the envelope's code, and a readable message. */
export class ApiError extends Error {
    constructor(status, code, message) {
        super(message);
        this.name = 'ApiError';
        this.status = status;
        this.code = code;
    }
}

export function setCsrfToken(token) {
    csrfToken = typeof token === 'string' && token ? token : null;
}

/** Called once with (error) when a request comes back 401 for an expired or missing session. */
export function onSessionLost(handler) {
    sessionLostHandler = handler;
}

/** Joins URL path segments, encoding each one so ids from data can never change the route. */
export function path(...segments) {
    return '/api/' + segments.map((s) => encodeURIComponent(String(s))).join('/');
}

/** Appends a query string, skipping null and empty values. */
export function withQuery(url, params) {
    const query = new URLSearchParams();
    for (const [key, value] of Object.entries(params || {})) {
        if (value !== null && value !== undefined && value !== '') {
            query.set(key, String(value));
        }
    }
    const text = query.toString();
    return text ? url + '?' + text : url;
}

const FALLBACK_MESSAGES = {
    400: 'The request was not accepted.',
    401: 'Please sign in again.',
    403: 'You do not have access to that.',
    404: 'That item was not found.',
    405: 'That action is not supported.',
    409: 'That conflicts with the current state. Refresh and try again.',
    413: 'The request was too large.',
    429: 'Too many attempts. Try again in a few minutes.',
    500: 'The server hit an unexpected error.',
    501: 'This action is not available on this server yet.',
};

async function errorFrom(response) {
    let code = 'http_' + response.status;
    let message = FALLBACK_MESSAGES[response.status] || 'Request failed (HTTP ' + response.status + ').';
    try {
        const body = await response.json();
        if (body && body.error) {
            if (typeof body.error.code === 'string') {
                code = body.error.code;
            }
            if (typeof body.error.message === 'string' && body.error.message.trim()) {
                message = body.error.message;
            }
        }
    } catch (ignored) {
        // not JSON: keep the fallback message
    }
    return new ApiError(response.status, code, message);
}

async function send(method, url, body, options = {}) {
    const headers = { Accept: options.accept || 'application/json' };
    const init = { method, headers, credentials: 'same-origin', cache: 'no-store', signal: options.signal };
    if (method !== 'GET') {
        headers['Content-Type'] = 'application/json';
        init.body = JSON.stringify(body === undefined ? {} : body);
        if (csrfToken) {
            headers['X-CSRF-Token'] = csrfToken;
        }
    }
    let response;
    try {
        response = await fetch(url, init);
    } catch (error) {
        if (error && error.name === 'AbortError') {
            throw error;
        }
        throw new ApiError(0, 'network', 'Cannot reach the grading server. Is it still running?');
    }
    if (!response.ok) {
        const error = await errorFrom(response);
        if (response.status === 401 && error.code !== 'invalid_credentials' && sessionLostHandler) {
            sessionLostHandler(error);
        }
        throw error;
    }
    return response;
}

async function json(method, url, body, options) {
    const response = await send(method, url, body, options);
    if (response.status === 204) {
        return {};
    }
    try {
        return await response.json();
    } catch (error) {
        throw new ApiError(response.status, 'bad_response', 'The server sent an unreadable response.');
    }
}

export const api = {
    get: (url, options) => json('GET', url, undefined, options),
    post: (url, body, options) => json('POST', url, body, options),
    put: (url, body, options) => json('PUT', url, body, options),
    del: (url, options) => json('DELETE', url, undefined, options),

    /**
     * Downloads a file the server streams as an attachment. Fetching (rather than following a
     * link) lets a 403 or 404 show as a message instead of a saved error page. A POST sends an
     * empty JSON body with the CSRF token, like any other change.
     */
    async download(url, fallbackName, { method = 'GET' } = {}) {
        const response = await send(method, url, undefined, { accept: 'text/csv, */*' });
        const blob = await response.blob();
        const name = fileNameFrom(response.headers.get('Content-Disposition')) || fallbackName;
        const href = URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = href;
        link.download = name;
        document.body.appendChild(link);
        link.click();
        link.remove();
        setTimeout(() => URL.revokeObjectURL(href), 10000);
        return name;
    },
};

/** Picks a plain file name out of Content-Disposition, ignoring anything path-like. */
function fileNameFrom(header) {
    if (!header) {
        return null;
    }
    const match = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(header);
    if (!match) {
        return null;
    }
    let name = match[1];
    try {
        name = decodeURIComponent(name);
    } catch (ignored) {
        // keep the raw value
    }
    name = name.replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_').trim();
    return name || null;
}
