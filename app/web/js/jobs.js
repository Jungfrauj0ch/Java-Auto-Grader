/**
 * Follows a grading job by polling GET /api/jobs/{id}?after=n about once a second until it
 * finishes. Lives outside the runs screen so progress keeps updating (and the app bar shows it)
 * while the user looks at other pages.
 */
import { api, path, withQuery } from './api.js';

const TERMINAL = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED']);
const MAX_EVENTS = 800;
const POLL_MS = 1000;

const listeners = new Set();
let tracked = null; // {job, events, next, timer, failures}
let finishedHandler = null;

export function isTerminal(job) {
    return !job || TERMINAL.has(job.state);
}

/** The followed job and its event log, or null. */
export function currentJob() {
    return tracked ? { job: tracked.job, events: tracked.events, error: tracked.error || null } : null;
}

/** handler({job, events}) on every update; returns an unsubscribe function. */
export function onJobUpdate(handler) {
    listeners.add(handler);
    return () => listeners.delete(handler);
}

/** Called once with the job when a followed job reaches a terminal state. */
export function onJobFinished(handler) {
    finishedHandler = handler;
}

function notify() {
    const snapshot = currentJob();
    for (const handler of listeners) {
        try {
            handler(snapshot);
        } catch (error) {
            console.error(error);
        }
    }
}

/** Starts following a job (replacing any other). A finished job is shown but not polled. */
export function follow(job) {
    stop();
    tracked = { job, events: [], next: 0, timer: null, failures: 0 };
    notify();
    if (!isTerminal(job)) {
        schedule(0);
    }
}

function schedule(delay) {
    if (tracked) {
        tracked.timer = setTimeout(poll, delay);
    }
}

async function poll() {
    const current = tracked;
    if (!current) {
        return;
    }
    try {
        const body = await api.get(withQuery(path('jobs', current.job.id), { after: current.next }));
        if (tracked !== current) {
            return; // replaced or stopped while waiting
        }
        current.failures = 0;
        if (body.job) {
            current.job = body.job;
        }
        if (Array.isArray(body.events) && body.events.length) {
            current.events.push(...body.events);
            if (current.events.length > MAX_EVENTS) {
                current.events.splice(0, current.events.length - MAX_EVENTS);
            }
        }
        if (Number.isInteger(body.next)) {
            current.next = body.next;
        }
        notify();
        if (isTerminal(current.job)) {
            current.timer = null;
            if (finishedHandler) {
                finishedHandler(current.job);
            }
            return;
        }
        schedule(POLL_MS);
    } catch (error) {
        if (tracked !== current) {
            return;
        }
        current.failures += 1;
        // 401 is handled by the API layer (back to sign-in); 403/404 will not get better.
        if (error.status === 401 || error.status === 403 || error.status === 404 || current.failures >= 10) {
            current.timer = null;
            current.error = error;
            notify();
            return;
        }
        schedule(Math.min(POLL_MS * 2 ** current.failures, 10000));
    }
}

/** Stops polling and forgets the job (sign-out). */
export function stop() {
    if (tracked && tracked.timer) {
        clearTimeout(tracked.timer);
    }
    tracked = null;
    notify();
}

/** Starts a grading run for the configured submissions and follows it. */
export async function startGrading() {
    const body = await api.post('/api/jobs', {});
    follow(body.job);
    return body.job;
}

export async function cancelJob(id) {
    const body = await api.post(path('jobs', id, 'cancel'), {});
    if (tracked && tracked.job.id === id && body.job) {
        tracked.job = body.job;
        notify();
    }
    return body.job;
}

/** Picks up a job that was already running when the page loaded. */
export async function resume() {
    const body = await api.get('/api/jobs');
    const already = tracked && !tracked.error && body.current && tracked.job.id === body.current.id;
    if (body.current && !isTerminal(body.current) && !already) {
        follow(body.current);
    }
    return body;
}
