/**
 * #/admin/roles: the role and permission matrix from GET /api/permissions, read-only. Any
 * signed-in user may open it; the signed-in user's own role column is highlighted.
 */
import { api } from '../api.js';
import { h, replace } from '../dom.js';
import { state, can } from '../state.js';
import { card, pageHeader, skeleton, icon, roleBadge } from '../ui.js';
import { adminTabs } from './common.js';

export async function render(ctx) {
    const showTabs = can('MANAGE_USERS') || can('VIEW_AUDIT_LOG');
    const header = pageHeader(showTabs ? 'Administration' : 'Roles and permissions',
        'What each role may do. Section scope then limits which students it applies to.');
    replace(ctx.main, header, showTabs ? adminTabs('roles') : null, skeleton('table'));
    const data = await api.get('/api/permissions');
    if (!ctx.alive()) {
        return;
    }
    const permissions = Array.isArray(data.permissions) ? data.permissions : [];
    const roles = Array.isArray(data.roles) ? data.roles : [];
    const myRole = state.me ? state.me.user.role : null;

    const table = h('table', { class: 'data-table matrix' },
        h('caption', { class: 'sr-only' }, 'Permissions granted to each role'),
        h('thead', null, h('tr', null,
            h('th', { scope: 'col' }, 'Permission'),
            roles.map((r) => h('th', { scope: 'col', class: ['matrix-role', r.name === myRole ? 'is-mine' : ''] },
                roleBadge(r.name, r.label), r.name === myRole ? h('span', { class: 'matrix-you' }, 'your role') : null)))),
        h('tbody', null, permissions.map((p) => h('tr', null,
            h('th', { scope: 'row', class: 'matrix-permission' },
                h('code', { class: 'code-inline' }, p.name),
                h('span', { class: 'matrix-description' }, p.description || '')),
            roles.map((r) => {
                const granted = Array.isArray(r.permissions) && r.permissions.includes(p.name);
                return h('td', { class: ['matrix-cell', granted ? 'is-granted' : '', r.name === myRole ? 'is-mine' : ''] },
                    granted ? icon('check', 'Granted') : h('span', { class: 'matrix-no' }, h('span', { 'aria-hidden': 'true' }, '–'),
                        h('span', { class: 'sr-only' }, 'Not granted')));
            })))));

    replace(ctx.main, header, showTabs ? adminTabs('roles') : null,
        card({ title: 'Permission matrix', className: 'card-flush-body' },
            h('div', { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': 'Permission matrix' }, table)),
        h('p', { class: 'footnote' },
            'Teaching assistants and professors only see the sections they are assigned (a professor with every section is the course coordinator). '
            + 'Students only ever see their own result.'));
}
