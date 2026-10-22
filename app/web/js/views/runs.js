/**
 * #/runs: the saved grading runs (choose which one the other pages show) and, for users with
 * RUN_GRADING, the grading job panel: start a run, follow its progress and event log, cancel it
 * (CANCEL_GRADING). Progress is polled by jobs.js, so it keeps going while the user is elsewhere.
 */
import { api } from '../api.js';
import { h, replace, fmtRunId, fmtDateTime, fmtNum, isNum, plural } from '../dom.js';
import { state, on, can, isStaff, loadRuns, selectRun, invalidate } from '../state.js';
import * as jobs from '../jobs.js';
import { card, pageHeader, skeleton, emptyState, pill, button, icon, toast, toastError, confirmDialog } from '../ui.js';

const JOB_STATES = {
    QUEUED: ['Queued', 'neutral', 'clock'],
    RUNNING: ['Running', 'info', 'refresh'],
    SUCCEEDED: ['Finished', 'ok', 'check'],
    FAILED: ['Failed', 'bad', 'alert'],
    CANCELLED: ['Cancelled', 'neutral', 'stop'],
};
const MAX_LOG_ROWS = 400;

function jobPill(job) {
    const [label, tone, iconName] = JOB_STATES[job.state] || [String(job.state || 'Unknown'), 'neutral', 'info'];
    return pill(label, tone, iconName);
}

export function render(ctx) {
    const cleanups = [];
    const refresh = button('Refresh', {
        iconName: 'refresh',
        onClick: async () => {
            refresh.disabled = true;
            try {
                invalidate();
                await loadRuns();
                if (jobList) {
                    await jobList.reload();
                }
                toast('Run list refreshed.', 'info', 2500);
            } catch (error) {
                toastError(error);
            } finally {
                refresh.disabled = false;
            }
        },
    });
    const header = pageHeader(isStaff() ? 'Grading runs' : 'Runs',
        isStaff() ? 'Choose the run the other pages show' : 'Grading runs that include your submission', refresh);
    const runsArea = h('div', { class: 'runs-area' });
    const panel = can('RUN_GRADING') ? jobPanel(cleanups) : null;
    const jobList = can('RUN_GRADING') ? jobHistory() : null;
    replace(ctx.main, header, panel ? panel.element : null, runsArea, jobList ? jobList.element : null);

    const renderRuns = () => {
        if (ctx.alive()) {
            replace(runsArea, runsCard());
        }
    };
    if (state.runs === null) {
        replace(runsArea, skeleton('table'));
        loadRuns().catch((error) => {
            if (ctx.alive()) {
                replace(runsArea, emptyState({ iconName: 'alert', tone: 'bad', title: 'Could not load runs', body: error.message }));
            }
        });
    } else {
        renderRuns();
    }
    cleanups.push(on('runs', renderRuns), on('run', renderRuns));

    if (jobList) {
        // Pick up a job someone else (or another tab) started, then list recent jobs.
        jobs.resume().then((body) => jobList.show(body)).catch((error) => jobList.fail(error));
        cleanups.push(jobs.onJobUpdate((snapshot) => {
            if (snapshot && jobs.isTerminal(snapshot.job)) {
                jobList.reload().catch(() => { /* shown inside the card */ });
            }
        }));
    }
    return () => cleanups.forEach((fn) => fn());
}

// ------------------------------------------------------------------ saved runs

function runsCard() {
    const runs = state.runs || [];
    const staff = isStaff();
    if (runs.length === 0) {
        return emptyState({
            iconName: 'history',
            title: 'No grading runs yet',
            body: can('RUN_GRADING')
                ? ['Use Start grading run above, or run ', h('code', null, 'grade run'), ' on the grading machine. New runs appear here.']
                : staff
                    ? 'A professor or administrator needs to run grading first.'
                    : 'Your marks appear once your course staff have run grading.',
        });
    }
    const showSource = runs.some((r) => r.source);
    const rows = runs.map((run) => {
        const selected = run.runId === state.runId;
        let action;
        if (!staff) {
            action = h('a', { class: 'text-link', href: '#/me?run=' + encodeURIComponent(run.runId) }, 'My result');
        } else if (selected) {
            action = h('span', { class: 'selected-mark' }, icon('check'), h('span', null, 'Showing'));
        } else {
            action = button('Show this run', {
                kind: 'secondary', small: true,
                ariaLabel: 'Show run ' + fmtRunId(run.runId),
                onClick: () => {
                    selectRun(run.runId);
                    toast('Now showing the run from ' + fmtRunId(run.runId) + '.', 'success', 3000);
                },
            });
        }
        return h('tr', { class: selected && staff ? 'is-selected' : null },
            h('th', { scope: 'row' },
                h('span', { class: 'run-name' }, run.createdAt ? fmtDateTime(run.createdAt) : fmtRunId(run.runId)),
                h('span', { class: 'run-id' }, run.runId),
                run.latest ? pill('Latest', 'accent') : null),
            h('td', { class: 'num' }, fmtNum(run.students, 0)),
            h('td', null, Array.isArray(run.sections) && run.sections.length
                ? h('span', { class: 'chips' }, run.sections.map((s) => h('span', { class: 'chip' }, s))) : '—'),
            showSource ? h('td', { class: 'cell-wrap' }, run.source ? h('code', { class: 'code-inline' }, run.source) : '—') : null,
            h('td', { class: 'cell-action' }, action));
    });
    return card({ title: 'Saved runs', subtitle: plural(runs.length, 'run') + ', newest first', className: 'card-flush-body' },
        h('div', { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': 'Saved runs' },
            h('table', { class: 'data-table runs-table' },
                h('caption', { class: 'sr-only' }, 'Saved grading runs'),
                h('thead', null, h('tr', null,
                    h('th', { scope: 'col' }, 'Run'),
                    h('th', { scope: 'col', class: 'num' }, staff ? 'Students' : 'Your rows'),
                    h('th', { scope: 'col' }, 'Sections'),
                    showSource ? h('th', { scope: 'col' }, 'Submissions folder') : null,
                    h('th', { scope: 'col' }, h('span', { class: 'sr-only' }, 'Action')))),
                h('tbody', null, rows))));
}

// ------------------------------------------------------------------- job panel

function jobPanel(cleanups) {
    const startButton = button('Start grading run', { kind: 'primary', iconName: 'play', onClick: start });
    const cancelButton = can('CANCEL_GRADING') ? button('Cancel', { kind: 'danger', iconName: 'stop', onClick: cancel }) : null;
    const status = h('div', { class: 'job-status' });
    const progressFill = h('span', { class: 'progress-fill' });
    const progress = h('div', { class: 'progress', role: 'progressbar', 'aria-label': 'Grading progress', 'aria-valuemin': '0' }, progressFill);
    const progressText = h('p', { class: 'job-progress-text' });
    const message = h('p', { class: 'job-message' });
    const meta = h('p', { class: 'job-meta' });
    const errorBox = h('div', { class: 'job-error' });
    // A polite live region that only changes on stage changes and completion, so screen
    // readers are not flooded with per-student progress.
    const announcer = h('p', { class: 'sr-only', 'aria-live': 'polite' });
    // The visible log is not a live region (aria-live off), for the same reason.
    const log = h('ol', { class: 'event-log', role: 'log', 'aria-live': 'off', 'aria-label': 'Job events', tabindex: '0' });
    const logWrap = h('details', { class: 'event-log-wrap' }, h('summary', null, 'Event log'), log);
    const body = h('div', { class: 'job-body' }, status, progress, progressText, message, meta, errorBox, logWrap);
    const element = card({
        title: 'Grading job',
        subtitle: 'Grades the configured submissions folder with the configured testers',
        actions: h('div', { class: 'button-row' }, cancelButton, startButton),
        className: 'job-card',
    }, body, announcer);

    let shownJobId = null;
    let lastSeq = 0;
    let lastAnnounced = '';

    function update(snapshot) {
        const job = snapshot ? snapshot.job : null;
        const running = job && !jobs.isTerminal(job);
        startButton.disabled = Boolean(running);
        if (cancelButton) {
            cancelButton.hidden = !running;
        }
        element.classList.toggle('is-running', Boolean(running));
        if (!job) {
            replace(status, h('p', { class: 'muted' }, 'No grading job is running.'));
            progress.hidden = true;
            progressText.textContent = '';
            message.textContent = '';
            meta.textContent = '';
            replace(errorBox);
            logWrap.hidden = true;
            return;
        }
        if (job.id !== shownJobId) {
            shownJobId = job.id;
            lastSeq = 0;
            replace(log);
        }
        progress.hidden = false;
        logWrap.hidden = false;
        replace(status, jobPill(job), h('strong', { class: 'job-stage' }, job.stage || (running ? 'Starting' : '')),
            h('span', { class: 'job-id' }, job.id));

        const total = isNum(job.total) && job.total > 0 ? job.total : null;
        const done = isNum(job.done) ? job.done : 0;
        if (total) {
            const ratio = Math.max(0, Math.min(1, done / total));
            progressFill.style.width = (ratio * 100).toFixed(1) + '%';
            progress.setAttribute('aria-valuemax', String(total));
            progress.setAttribute('aria-valuenow', String(Math.min(done, total)));
            progress.setAttribute('aria-valuetext', done + ' of ' + total);
            progress.classList.remove('is-indeterminate');
            progressText.textContent = fmtNum(done, 0) + ' of ' + fmtNum(total, 0) + ' graded · ' + Math.round(ratio * 100) + '%';
        } else {
            progressFill.style.width = job.state === 'SUCCEEDED' ? '100%' : '';
            progress.removeAttribute('aria-valuenow');
            progress.removeAttribute('aria-valuetext');
            progress.classList.toggle('is-indeterminate', Boolean(running));
            progressText.textContent = running ? 'Preparing…' : '';
        }
        message.textContent = job.message || '';
        const started = job.startedAt ? 'Started ' + fmtDateTime(job.startedAt) : '';
        const by = job.startedBy ? ' by ' + job.startedBy : '';
        const finished = job.finishedAt ? ' · ended ' + fmtDateTime(job.finishedAt) : '';
        meta.textContent = started + by + finished;

        if (job.state === 'FAILED' && job.error) {
            replace(errorBox, h('p', { class: 'callout callout-bad' }, icon('alert'), h('span', null, job.error)));
        } else if (job.state === 'SUCCEEDED' && job.runId) {
            replace(errorBox, h('p', { class: 'callout callout-ok' }, icon('check'),
                h('span', null, 'Saved as run ' + fmtRunId(job.runId) + '. '),
                h('a', { href: '#/overview' }, 'Open the overview')));
        } else if (snapshot.error) {
            replace(errorBox, h('p', { class: 'callout callout-warn' }, icon('alert'),
                h('span', null, 'Stopped following this job: ' + snapshot.error.message)));
        } else {
            replace(errorBox);
        }

        appendEvents(snapshot.events || []);

        const announcement = (JOB_STATES[job.state] ? JOB_STATES[job.state][0] : job.state) + (job.stage ? ': ' + job.stage : '');
        if (announcement !== lastAnnounced) {
            lastAnnounced = announcement;
            announcer.textContent = 'Grading job ' + announcement;
        }
    }

    function appendEvents(events) {
        const nearBottom = log.scrollHeight - log.scrollTop - log.clientHeight < 40;
        for (const event of events) {
            const seq = isNum(event.seq) ? event.seq : 0;
            if (seq && seq <= lastSeq) {
                continue;
            }
            lastSeq = Math.max(lastSeq, seq);
            const type = String(event.type || 'log');
            log.appendChild(h('li', { class: ['event', 'event-' + type.replace(/[^a-z]/g, '')] },
                h('span', { class: 'event-type' }, type),
                h('span', { class: 'event-text' }, event.text || '')));
        }
        while (log.children.length > MAX_LOG_ROWS) {
            log.firstElementChild.remove();
        }
        if (nearBottom) {
            log.scrollTop = log.scrollHeight;
        }
    }

    async function start() {
        const ok = await confirmDialog('Start a grading run?',
            'This grades every submission in the configured submissions folder with the configured testers and saves a new run. '
            + 'It can take a few minutes; you can keep using the dashboard meanwhile.',
            'Start grading');
        if (!ok) {
            return;
        }
        startButton.disabled = true;
        try {
            await jobs.startGrading();
            toast('Grading started.', 'info', 3000);
            logWrap.open = true;
        } catch (error) {
            toastError(error);
            if (error.status === 409) {
                jobs.resume().catch(() => { /* the panel keeps its last state */ });
            }
        } finally {
            update(jobs.currentJob());
        }
    }

    async function cancel() {
        const snapshot = jobs.currentJob();
        if (!snapshot || jobs.isTerminal(snapshot.job)) {
            return;
        }
        const ok = await confirmDialog('Cancel this grading run?',
            'Grading stops and no new run is saved. You can start again afterwards.',
            'Cancel grading', 'danger', 'Keep grading');
        if (!ok) {
            return;
        }
        try {
            await jobs.cancelJob(snapshot.job.id);
            toast('Cancelling the grading job…', 'info', 3000);
        } catch (error) {
            toastError(error);
        }
    }

    update(jobs.currentJob());
    cleanups.push(jobs.onJobUpdate(update));
    return { element };
}

// ---------------------------------------------------------------- job history

function jobHistory() {
    const body = h('div', null, skeleton('table'));
    const element = h('details', { class: 'card card-details' },
        h('summary', { class: 'card-details-summary' }, h('span', { class: 'card-title' }, 'Recent grading jobs')),
        body);

    function show(data) {
        const list = data && Array.isArray(data.jobs) ? data.jobs : [];
        if (list.length === 0) {
            replace(body, h('p', { class: 'muted card-pad' }, 'No grading jobs since the server started.'));
            return;
        }
        replace(body, h('div', { class: 'table-wrap' },
            h('table', { class: 'data-table compact' },
                h('caption', { class: 'sr-only' }, 'Recent grading jobs'),
                h('thead', null, h('tr', null,
                    h('th', { scope: 'col' }, 'Job'), h('th', { scope: 'col' }, 'State'), h('th', { scope: 'col' }, 'Started by'),
                    h('th', { scope: 'col' }, 'Started'), h('th', { scope: 'col' }, 'Ended'), h('th', { scope: 'col' }, 'Run'))),
                h('tbody', null, list.map((job) => h('tr', null,
                    h('th', { scope: 'row' }, job.id),
                    h('td', null, jobPill(job)),
                    h('td', null, job.startedBy || '—'),
                    h('td', null, fmtDateTime(job.startedAt)),
                    h('td', null, fmtDateTime(job.finishedAt)),
                    h('td', null, job.runId ? fmtRunId(job.runId) : (job.error ? h('span', { class: 'muted cell-wrap' }, job.error) : '—'))))))));
    }

    function fail(error) {
        replace(body, h('p', { class: 'callout callout-bad card-pad' }, icon('alert'), h('span', null, error.message)));
    }

    async function reload() {
        try {
            show(await api.get('/api/jobs'));
        } catch (error) {
            fail(error);
        }
    }

    return { element, show, fail, reload };
}
