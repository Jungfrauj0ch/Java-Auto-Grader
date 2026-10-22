/**
 * #/sections: the class sections the user may see, grouped by course, with their teaching
 * staff. Student counts and mean percentages come from the latest run and only appear for
 * users allowed to see class results.
 */
import { api } from '../api.js';
import { h, replace, fmtNum, fmtPct, isNum, plural, sameId } from '../dom.js';
import { state, can, teaches, isStaff, selectSection, visibleSections } from '../state.js';
import { navigate } from '../router.js';
import { pageHeader, skeleton, emptyState, icon, pill } from '../ui.js';
import { meter } from '../charts.js';

export async function render(ctx) {
    const header = pageHeader('Class sections', sectionsSubtitle());
    replace(ctx.main, header, skeleton());
    const body = await api.get('/api/sections');
    if (!ctx.alive()) {
        return;
    }
    const courses = Array.isArray(body.courses) ? body.courses.filter((c) => Array.isArray(c.sections) && c.sections.length) : [];
    if (courses.length === 0) {
        replace(ctx.main, header, emptyState({
            iconName: 'book', title: 'No sections to show',
            body: isStaff() ? 'You are not assigned to any section yet. Ask an administrator to add you.' : 'You are not listed in a section yet.',
        }));
        return;
    }
    replace(ctx.main, header, courses.map((course) => courseBlock(course)));
}

function sectionsSubtitle() {
    if (!state.me) {
        return null;
    }
    const { scope } = state.me;
    if (scope.selfOnly) {
        return 'Your section and its teaching team';
    }
    if (scope.allSections) {
        return 'Every section in the course';
    }
    return 'Sections you are assigned to';
}

function courseBlock(course) {
    const headingId = 'course-' + String(course.code || 'course').replace(/[^A-Za-z0-9_-]/g, '_');
    const sections = [...course.sections].sort((a, b) => Number(isMine(b)) - Number(isMine(a)));
    return h('section', { class: 'course-block', 'aria-labelledby': headingId },
        h('h2', { class: 'course-title', id: headingId }, course.code || 'Course',
            h('span', { class: 'course-count' }, plural(course.sections.length, 'section'))),
        h('ul', { class: 'section-grid' }, sections.map((s) => h('li', null, sectionCard(s)))));
}

/** A section the user belongs to: assigned in their scope, or listed among its staff. */
function isMine(section) {
    if (!state.me) {
        return false;
    }
    if (state.me.scope.selfOnly || teaches(section.id)) {
        return true;
    }
    const me = String(state.me.user.username || '').toLowerCase();
    const listed = (list) => Array.isArray(list) && list.some((p) => String(p.username || '').toLowerCase() === me);
    return listed(section.professors) || listed(section.tas);
}

function sectionCard(section) {
    const mine = isMine(section);
    const selfOnly = state.me && state.me.scope.selfOnly;
    const people = (list) => (Array.isArray(list) && list.length
        ? h('ul', { class: 'people' }, list.map((p) => h('li', { class: 'people-item' },
            h('span', { class: 'people-name' }, p.displayName || p.username),
            p.displayName && p.username ? h('span', { class: 'people-handle' }, p.username) : null)))
        : h('p', { class: 'muted small' }, 'None assigned'));
    const hasStats = isNum(section.students) || isNum(section.meanPercent);
    // The run may have saved the section name in a different case; select it as the run has it.
    const runSection = can('VIEW_ANALYTICS') ? visibleSections().find((v) => sameId(v, section.id)) : null;

    return h('article', { class: ['section-card', mine ? 'is-mine' : ''], 'aria-label': 'Section ' + section.id },
        h('header', { class: 'section-card-head' },
            h('span', { class: 'section-id' }, section.id),
            h('div', { class: 'section-card-titles' },
                h('h3', { class: 'section-title' }, section.title || section.id),
                section.course ? h('p', { class: 'section-course' }, section.course) : null),
            mine ? pill(selfOnly ? 'Your section' : 'You teach this', 'accent', 'check') : null),
        h('div', { class: 'section-card-body' },
            h('div', { class: 'section-staff' },
                h('h4', { class: 'mini-title' }, 'Professors'), people(section.professors)),
            h('div', { class: 'section-staff' },
                h('h4', { class: 'mini-title' }, 'Teaching assistants'), people(section.tas))),
        hasStats ? h('footer', { class: 'section-card-foot' },
            h('div', { class: 'section-stat' }, h('span', { class: 'section-stat-label' }, 'Students'),
                h('strong', { class: 'num' }, isNum(section.students) ? fmtNum(section.students, 0) : '—')),
            h('div', { class: 'section-stat section-stat-grow' }, h('span', { class: 'section-stat-label' }, 'Mean (latest run)'),
                h('span', { class: 'cell-bar' }, h('strong', { class: 'num' }, fmtPct(section.meanPercent)),
                    meter(isNum(section.meanPercent) ? section.meanPercent / 100 : null, 'primary'))),
            runSection ? h('button', {
                type: 'button', class: 'button button-ghost button-small',
                'aria-label': 'Open the overview for section ' + section.id,
                onclick: () => {
                    selectSection(runSection);
                    navigate('#/overview');
                },
            }, h('span', null, 'Overview'), icon('arrowRight')) : null) : null);
}
