/**
 * Entry point: boots the session, draws the app bar and scope ribbon, and renders the screen for
 * the current hash route. Navigation is built from the permissions /api/me returns; hiding a
 * link is only a convenience, because the server checks every request.
 */
import { api, onSessionLost } from './api.js';
import { h, replace, initials, fmtRunId } from './dom.js';
import { startRouter, match, navigate, parseHash } from './router.js';
import {
    state, on, setSession, clearSession, signedIn, can, isStaff, scopeSummary, loadRuns,
    selectRun, selectSection, visibleSections, invalidate,
} from './state.js';
import * as jobs from './jobs.js';
import { icon, toast, toastError, segmented, roleBadge, ROLE_TONES, forbiddenState, notFoundState, errorState } from './ui.js';

import * as loginView from './views/login.js';
import * as overviewView from './views/overview.js';
import * as studentsView from './views/students.js';
import * as studentView from './views/student.js';
import * as questionsView from './views/questions.js';
import * as sectionsView from './views/sections.js';
import * as runsView from './views/runs.js';
import * as diagnosticsView from './views/diagnostics.js';
import * as usersView from './views/admin-users.js';
import * as rolesView from './views/admin-roles.js';
import * as auditView from './views/admin-audit.js';
import * as meView from './views/me.js';

/**
 * perm: permission needed (null: any signed-in user). run/section: whether the ribbon's run
 * selector and section control apply to this screen. nav: which nav item is highlighted.
 */
const ROUTES = [
    { path: '/login', view: loginView, public: true, title: 'Sign in' },
    { path: '/overview', view: overviewView, perm: 'VIEW_ANALYTICS', run: true, section: true, nav: 'overview', title: 'Overview' },
    { path: '/students', view: studentsView, perm: 'VIEW_CLASS_RESULTS', run: true, section: true, nav: 'students', title: 'Students' },
    { path: '/students/:username', view: studentView, perm: 'VIEW_CLASS_RESULTS', run: true, nav: 'students', title: 'Student' },
    { path: '/questions', view: questionsView, perm: 'VIEW_ANALYTICS', run: true, section: true, nav: 'questions', title: 'Questions' },
    { path: '/sections', view: sectionsView, perm: 'VIEW_SECTIONS', nav: 'sections', title: 'Sections' },
    { path: '/runs', view: runsView, perm: 'VIEW_RUNS', nav: 'runs', title: 'Runs' },
    { path: '/diagnostics', view: diagnosticsView, perm: 'VIEW_DIAGNOSTICS', run: true, nav: 'diagnostics', title: 'Diagnostics' },
    { path: '/admin/users', view: usersView, perm: 'MANAGE_USERS', nav: 'admin', title: 'Users' },
    { path: '/admin/roles', view: rolesView, perm: null, nav: 'admin', title: 'Roles and permissions' },
    { path: '/admin/audit', view: auditView, perm: 'VIEW_AUDIT_LOG', nav: 'admin', title: 'Audit log' },
    { path: '/me', view: meView, perm: 'VIEW_OWN_RESULT', nav: 'me', title: 'My results' },
];

/** Top navigation, in display order, each shown only when the user holds its permission. */
function navItems() {
    const items = [];
    const add = (key, label, href, show) => {
        if (show) {
            items.push({ key, label, href });
        }
    };
    const selfOnly = state.me && state.me.scope.selfOnly;
    add('overview', 'Overview', '#/overview', can('VIEW_ANALYTICS'));
    add('students', 'Students', '#/students', can('VIEW_CLASS_RESULTS'));
    add('questions', 'Questions', '#/questions', can('VIEW_ANALYTICS'));
    add('me', 'My results', '#/me', can('VIEW_OWN_RESULT') && selfOnly);
    add('sections', 'Sections', '#/sections', can('VIEW_SECTIONS'));
    add('runs', 'Runs', '#/runs', can('VIEW_RUNS') && !selfOnly);
    add('diagnostics', 'Diagnostics', '#/diagnostics', can('VIEW_DIAGNOSTICS'));
    add('admin', 'Admin', can('MANAGE_USERS') ? '#/admin/users' : '#/admin/audit', can('MANAGE_USERS') || can('VIEW_AUDIT_LOG'));
    return items;
}

/** The start page for the signed-in user. */
function homePath() {
    if (!signedIn()) {
        return '#/login';
    }
    if (state.me.scope.selfOnly && can('VIEW_OWN_RESULT')) {
        return '#/me';
    }
    if (can('VIEW_ANALYTICS')) {
        return '#/overview';
    }
    if (can('VIEW_CLASS_RESULTS')) {
        return '#/students';
    }
    if (can('VIEW_OWN_RESULT')) {
        return '#/me';
    }
    if (can('VIEW_RUNS')) {
        return '#/runs';
    }
    return '#/sections';
}

// ------------------------------------------------------------------- the shell

const appbar = document.getElementById('appbar');
const ribbon = document.getElementById('ribbon');
const main = document.getElementById('main');

let currentRoute = null;
let currentParsed = null;
let teardown = null;
let renderToken = 0;
let returnTo = null;
let menuOpen = false;

function renderAppbar() {
    if (!signedIn()) {
        appbar.hidden = true;
        replace(appbar);
        return;
    }
    const { user } = state.me;
    const active = currentRoute ? currentRoute.nav : null;
    const navId = 'primary-nav';
    const menuButton = h('button', {
        type: 'button', class: 'icon-button menu-button', 'aria-controls': navId,
        'aria-expanded': String(menuOpen), 'aria-label': 'Menu',
        onclick: () => {
            menuOpen = !menuOpen;
            renderAppbar();
        },
    }, icon(menuOpen ? 'cross' : 'menu'));

    const nav = h('nav', { class: ['nav', menuOpen ? 'is-open' : ''], id: navId, 'aria-label': 'Main' },
        h('ul', { class: 'nav-list' }, navItems().map((item) => h('li', null,
            h('a', { href: item.href, class: 'nav-link', 'aria-current': item.key === active ? 'page' : null }, item.label)))));

    const jobSlot = h('div', { class: 'job-slot' });
    renderJobPill(jobSlot);

    const tone = ROLE_TONES[user.role] || 'other';
    replace(appbar,
        h('div', { class: 'appbar-inner' },
            h('a', { class: 'brand', href: '#/', 'aria-label': 'Auto-Grader home' },
                h('img', { src: 'favicon.svg', alt: '', class: 'brand-mark', width: '28', height: '28' }),
                h('span', { class: 'brand-name' }, 'Auto-Grader')),
            h('span', { class: 'course-chip', title: 'Course' }, (state.publicInfo && state.publicInfo.course) || 'IS442'),
            menuButton,
            nav,
            h('div', { class: 'appbar-end' },
                jobSlot,
                h('div', { class: 'user-chip', title: 'Signed in as ' + user.username },
                    h('span', { class: ['avatar', 'role-' + tone], 'aria-hidden': 'true' }, initials(user.displayName || user.username)),
                    h('span', { class: 'user-text' },
                        h('span', { class: 'user-name' }, user.displayName || user.username),
                        roleBadge(user.role, user.roleLabel))),
                h('button', { type: 'button', class: 'button button-ghost signout', onclick: signOut },
                    icon('logout'), h('span', { class: 'signout-label' }, 'Sign out')))));
    appbar.hidden = false;
}

function renderJobPill(slot) {
    const snapshot = jobs.currentJob();
    if (!snapshot || jobs.isTerminal(snapshot.job)) {
        replace(slot);
        return;
    }
    const { job } = snapshot;
    const progress = job.total ? job.done + '/' + job.total : '';
    replace(slot, h('a', { href: '#/runs', class: 'job-pill', title: job.stage || 'Grading' },
        h('span', { class: 'job-dot', 'aria-hidden': 'true' }),
        h('span', null, 'Grading' + (progress ? ' ' + progress : ''))));
}

function renderRibbon() {
    if (!signedIn() || !currentRoute || currentRoute.public) {
        ribbon.hidden = true;
        replace(ribbon);
        return;
    }
    // Rebuilding the ribbon replaces its controls; remember which one had focus so keyboard
    // users stay where they were after changing the run or section.
    const focused = ribbon.contains(document.activeElement) ? document.activeElement : null;
    const refocus = focused ? (focused.id === 'ribbon-run' ? '#ribbon-run' : focused.classList.contains('segment') ? '.segment[aria-checked="true"]' : null) : null;

    const controls = h('div', { class: 'ribbon-controls' });
    const runs = state.runs || [];
    if (currentRoute.run && isStaff() && runs.length > 0) {
        const select = h('select', {
            id: 'ribbon-run', class: 'select select-compact',
            onchange: (event) => selectRun(event.target.value),
        }, runs.map((run) => h('option', { value: run.runId, selected: run.runId === state.runId },
            fmtRunId(run.runId) + (run.latest ? ' · latest' : ''))));
        controls.appendChild(h('div', { class: 'ribbon-field' },
            h('label', { for: 'ribbon-run', class: 'ribbon-label' }, 'Run'), select));
    }
    if (currentRoute.section && isStaff() && state.runId) {
        const sections = visibleSections();
        if (sections.length > 1) {
            const allLabel = state.me.scope.allSections ? 'All sections' : 'All mine';
            controls.appendChild(h('div', { class: 'ribbon-field' },
                h('span', { class: 'ribbon-label', id: 'ribbon-section-label' }, 'Section'),
                segmented({
                    label: 'Section',
                    options: [{ value: null, label: allLabel }, ...sections.map((s) => ({ value: s, label: s }))],
                    value: state.section,
                    onChange: selectSection,
                })));
        } else if (sections.length === 1) {
            controls.appendChild(h('div', { class: 'ribbon-field' },
                h('span', { class: 'ribbon-label' }, 'Section'), h('span', { class: 'ribbon-static' }, sections[0])));
        }
    }
    const { user } = state.me;
    const summary = scopeSummary();
    const roleText = user.roleLabel || user.role || '';
    const rest = summary.startsWith(roleText) ? summary.slice(roleText.length) : ' · ' + summary;
    replace(ribbon, h('div', { class: 'ribbon-inner' },
        h('p', { class: 'ribbon-scope' }, icon('scope'), h('span', { class: 'sr-only' }, 'Your access: '),
            h('strong', null, roleText), rest),
        controls.childElementCount ? controls : null));
    ribbon.hidden = false;
    if (refocus) {
        const target = ribbon.querySelector(refocus);
        if (target) {
            target.focus();
        }
    }
}

// ---------------------------------------------------------------------- routing

async function route(parsed) {
    currentParsed = parsed;
    if (parsed.path === '/' || parsed.path === '') {
        navigate(homePath(), { replace: true });
        return;
    }
    const found = match(ROUTES, parsed.path);
    const target = found ? found.route : null;

    if (!signedIn() && !(target && target.public)) {
        returnTo = '#' + parsed.path;
        navigate('#/login', { replace: true });
        return;
    }
    if (signedIn() && target && target.public) {
        navigate(homePath(), { replace: true });
        return;
    }

    const isNavigation = currentRoute !== null;
    menuOpen = false;
    currentRoute = target || { path: parsed.path, nav: null, title: 'Not found' };
    document.body.classList.remove('is-booting');
    document.body.classList.toggle('is-signed-out', !signedIn());
    document.title = (target ? target.title : 'Not found') + ' · Auto-Grader';
    renderAppbar();
    renderRibbon();
    renderView(found, parsed);
    if (isNavigation && signedIn()) {
        main.focus({ preventScroll: true });
        window.scrollTo(0, 0);
    }
}

/** Renders the current route's screen into <main>, tearing down the previous one. */
function renderView(found, parsed) {
    if (teardown) {
        try {
            teardown();
        } catch (error) {
            console.error(error);
        }
        teardown = null;
    }
    renderToken += 1;
    const token = renderToken;
    const controller = new AbortController();
    const cleanups = [() => controller.abort()];
    teardown = () => cleanups.forEach((fn) => fn());

    if (!found) {
        replace(main, notFoundState());
        return;
    }
    const { route: target, params } = found;
    if (target.perm && !can(target.perm)) {
        replace(main, forbiddenState());
        return;
    }
    const ctx = {
        main,
        params,
        query: parsed.query,
        signal: controller.signal,
        alive: () => token === renderToken,
        rerender: () => {
            if (token === renderToken) {
                renderView(found, parsed);
            }
        },
        onSignedIn: completeSignIn,
        publicInfo: state.publicInfo,
    };
    try {
        const cleanup = target.view.render(ctx);
        if (typeof cleanup === 'function') {
            cleanups.push(cleanup);
        } else if (cleanup && typeof cleanup.then === 'function') {
            cleanup.then((fn) => {
                if (typeof fn === 'function') {
                    if (token === renderToken) {
                        cleanups.push(fn);
                    } else {
                        fn();
                    }
                }
            }).catch((error) => {
                if (token === renderToken && error.name !== 'AbortError') {
                    replace(main, errorState(error, ctx.rerender));
                }
            });
        }
    } catch (error) {
        console.error(error);
        replace(main, errorState(error, ctx.rerender));
    }
}

// --------------------------------------------------------------------- session

/** After /api/login succeeds: load the full profile, runs and any running job, then go on. */
async function completeSignIn() {
    const me = await api.get('/api/me');
    setSession(me);
    await afterSession();
    const target = returnTo && returnTo !== '#/login' ? returnTo : homePath();
    returnTo = null;
    navigate(target);
}

async function afterSession() {
    try {
        await loadRuns();
    } catch (error) {
        state.runs = [];
        toastError(error);
    }
    if (can('RUN_GRADING')) {
        jobs.resume().catch(() => { /* the runs screen shows job errors */ });
    }
}

async function signOut() {
    try {
        await api.post('/api/logout', {});
    } catch (ignored) {
        // the session may already be gone; sign out locally regardless
    }
    jobs.stop();
    clearSession();
    toast('Signed out.', 'info');
    navigate('#/login');
}

let handlingLoss = false;
onSessionLost(() => {
    if (handlingLoss || !signedIn()) {
        return;
    }
    handlingLoss = true;
    const parsed = parseHash();
    returnTo = '#' + parsed.path;
    jobs.stop();
    clearSession();
    toast('Your session has ended. Sign in again to continue.', 'info', 8000);
    navigate('#/login', { replace: true });
    handlingLoss = false;
});

// ------------------------------------------------------------- state reactions

on('runs', () => {
    if (signedIn()) {
        renderRibbon();
    }
});
/** Re-renders the current screen in place (run or section changed); focus stays where it is. */
function refreshView() {
    if (currentParsed) {
        renderView(match(ROUTES, currentParsed.path), currentParsed);
    }
}

on('run', () => {
    if (signedIn() && currentRoute && !currentRoute.public) {
        renderRibbon();
        if (currentRoute.run) {
            refreshView();
        }
    }
});
on('section', () => {
    if (signedIn() && currentRoute && !currentRoute.public) {
        renderRibbon();
        if (currentRoute.section) {
            refreshView();
        }
    }
});

jobs.onJobUpdate(() => {
    const slot = appbar.querySelector('.job-slot');
    if (slot) {
        renderJobPill(slot);
    }
});
jobs.onJobFinished(async (job) => {
    if (job.state === 'SUCCEEDED') {
        invalidate();
        try {
            await loadRuns();
            if (job.runId) {
                selectRun(job.runId);
            }
            toast('Grading finished' + (job.runId ? ': run ' + fmtRunId(job.runId) + ' is now selected.' : '.'), 'success', 8000);
        } catch (error) {
            toastError(error);
        }
    } else if (job.state === 'FAILED') {
        toast('Grading failed' + (job.error ? ': ' + job.error : '.'), 'error');
    } else if (job.state === 'CANCELLED') {
        toast('Grading was cancelled.', 'info');
    }
});

// Close the small-screen menu with Escape.
document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && menuOpen) {
        menuOpen = false;
        renderAppbar();
        const button = appbar.querySelector('.menu-button');
        if (button) {
            button.focus();
        }
    }
});

// The skip link focuses <main> without touching the hash (which the router owns).
const skip = document.querySelector('.skip-link');
if (skip) {
    skip.addEventListener('click', (event) => {
        event.preventDefault();
        main.focus();
    });
}

// ------------------------------------------------------------------------ boot

async function boot() {
    try {
        state.publicInfo = await api.get('/api/public');
    } catch (error) {
        state.publicInfo = { appName: 'Auto-Grader', course: 'IS442', demoLogins: false, demoAccounts: [] };
    }
    try {
        const me = await api.get('/api/me');
        setSession(me);
        await afterSession();
    } catch (error) {
        if (error.status !== 401) {
            toastError(error);
        }
    }
    startRouter(route);
}

boot();
