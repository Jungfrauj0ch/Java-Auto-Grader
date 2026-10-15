/**
 * Pieces several screens share: cached loaders for run data, the "no runs yet" state, the
 * run/section subtitle, KPI tiles and the admin sub-navigation.
 */
import { api, path, withQuery } from '../api.js';
import { h, replace, fmtRunId, plural } from '../dom.js';
import { state, can, cached, currentRun, visibleSections } from '../state.js';
import { emptyState, pageHeader, icon } from '../ui.js';

/** GET /api/runs/{id}: questions, parts, visible sections and the scoped student rows. */
export function getRun(runId) {
    return cached('run:' + runId, () => api.get(path('runs', runId)));
}

/** GET /api/runs/{id}/analytics, for one section or (null) every visible one. */
export function getAnalytics(runId, section) {
    return cached('analytics:' + runId + ':' + (section || ''),
        () => api.get(withQuery(path('runs', runId, 'analytics'), { section })));
}

/** "Section G1", or "Unassigned" for students the roster did not place in a section. */
export function sectionName(section) {
    if (!section) {
        return 'No section';
    }
    return String(section).toLowerCase() === 'unassigned' ? 'Unassigned' : 'Section ' + section;
}

/** Which students the current screen covers, e.g. "Section G1" or "All sections". */
export function scopeLabel() {
    if (state.section) {
        return 'Section ' + state.section;
    }
    if (state.me && state.me.scope.allSections) {
        return 'All sections';
    }
    const sections = visibleSections();
    if (sections.length === 1) {
        return 'Section ' + sections[0];
    }
    return sections.length ? 'Your sections (' + sections.join(', ') + ')' : 'Your sections';
}

/** Subtitle for run-based screens: run time, then the students covered. */
export function runSubtitle(extra) {
    const run = currentRun();
    const parts = [];
    if (run) {
        parts.push('Run ' + fmtRunId(run.runId) + (run.latest ? ' (latest)' : ''));
    }
    parts.push(scopeLabel());
    if (extra) {
        parts.push(extra);
    }
    return parts.join(' · ');
}

/** What to show before any run has been saved; staff are told how to create one. */
export function noRunsState() {
    if (can('RUN_GRADING')) {
        return emptyState({
            iconName: 'history',
            title: 'No grading runs yet',
            body: ['Start one from the Runs page, or run ', h('code', null, 'grade run'),
                ' on the grading machine. Saved runs appear here automatically.'],
            actions: h('a', { class: 'button button-primary', href: '#/runs' }, icon('play'), h('span', null, 'Go to Runs')),
        });
    }
    if (state.me && state.me.scope.selfOnly) {
        return emptyState({
            iconName: 'history',
            title: 'No results published yet',
            body: 'Your marks appear here once your course staff have run grading.',
        });
    }
    return emptyState({
        iconName: 'history',
        title: 'No grading runs yet',
        body: ['A professor or administrator needs to run grading first (from the Runs page, or with ',
            h('code', null, 'grade run'), ' on the grading machine).'],
    });
}

/**
 * Returns the selected run id, or renders the page title with the "no runs" state and returns
 * null so the caller can stop.
 */
export function requireRun(ctx, title) {
    if (state.runId) {
        return state.runId;
    }
    replace(ctx.main, pageHeader(title), noRunsState());
    return null;
}

/** A KPI tile: label, the value, and an optional supporting line. */
export function kpi(label, value, sub, extra) {
    return h('div', { class: 'kpi', role: 'group', 'aria-label': label },
        h('p', { class: 'kpi-label' }, label),
        h('p', { class: 'kpi-value' }, value),
        sub ? h('p', { class: 'kpi-sub' }, sub) : null,
        extra || null);
}

export function kpiRow(...tiles) {
    return h('div', { class: 'kpis' }, tiles);
}

/** Sub-navigation for the administration pages, limited to what the user may open. */
export function adminTabs(active) {
    const tabs = [];
    if (can('MANAGE_USERS')) {
        tabs.push({ key: 'users', label: 'Users', href: '#/admin/users', iconName: 'users' });
    }
    tabs.push({ key: 'roles', label: 'Roles and permissions', href: '#/admin/roles', iconName: 'shield' });
    if (can('VIEW_AUDIT_LOG')) {
        tabs.push({ key: 'audit', label: 'Audit log', href: '#/admin/audit', iconName: 'history' });
    }
    return h('nav', { class: 'subnav', 'aria-label': 'Administration' },
        tabs.map((tab) => h('a', {
            class: 'subnav-link', href: tab.href, 'aria-current': tab.key === active ? 'page' : null,
        }, icon(tab.iconName), h('span', null, tab.label))));
}

/** "3 students" / "Showing 2 of 3 students" for a toolbar's live count. */
export function countText(shown, total, noun, many) {
    return shown === total ? plural(total, noun, many) : 'Showing ' + shown + ' of ' + plural(total, noun, many);
}
