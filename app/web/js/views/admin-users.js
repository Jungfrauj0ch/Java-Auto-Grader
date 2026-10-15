/**
 * #/admin/users (MANAGE_USERS): every account with inline editing of display name, role,
 * section assignment and active state; an add-user form; and a password reset. The server
 * validates everything again (last-admin protection, TA sections, password length).
 */
import { api, path } from '../api.js';
import { h, replace, uid, debounce, sameId } from '../dom.js';
import { navigate, parseHash } from '../router.js';
import { state, setSession } from '../state.js';
import { card, pageHeader, skeleton, button, roleBadge, toast, toastError, openDialog, icon, field } from '../ui.js';
import { adminTabs, countText } from './common.js';

const MIN_PASSWORD = 8;
const ROLE_ORDER = ['ADMIN', 'PROFESSOR', 'TA', 'STUDENT'];

/** Whether the role can be given every section (admins always have them). */
function allowsAllSections(role) {
    return role === 'ADMIN' || role === 'PROFESSOR';
}

/** Client-side checks that mirror the server's rules, so mistakes are explained before saving. */
export function validateUser(draft) {
    if (draft.role === 'TA' && !draft.allSections && draft.sections.length === 0) {
        return 'A teaching assistant needs at least one section.';
    }
    if (!draft.displayName.trim()) {
        return 'Enter a display name.';
    }
    return null;
}

export async function render(ctx) {
    const header = pageHeader('Administration', 'Accounts, roles and section assignments');
    replace(ctx.main, header, adminTabs('users'), skeleton('table'));
    const data = await api.get('/api/admin/users');
    if (!ctx.alive()) {
        return;
    }
    const roles = Array.isArray(data.roles) && data.roles.length
        ? data.roles : ROLE_ORDER.map((name) => ({ name, label: name }));
    const sections = Array.isArray(data.sections) ? data.sections : [];
    const users = (Array.isArray(data.users) ? data.users : []).slice().sort((a, b) =>
        ROLE_ORDER.indexOf(a.role) - ROLE_ORDER.indexOf(b.role)
        || String(a.username).localeCompare(String(b.username)));

    const tbody = h('tbody');
    const rows = [];
    const count = h('p', { class: 'toolbar-count', 'aria-live': 'polite' });
    let query = '';

    const applyFilter = () => {
        const q = query.trim().toLowerCase();
        let shown = 0;
        for (const row of rows) {
            const user = row.user();
            const match = !q || [user.username, user.displayName, user.roleLabel, user.role]
                .some((v) => String(v || '').toLowerCase().includes(q));
            row.element.hidden = !match;
            shown += match ? 1 : 0;
        }
        count.textContent = countText(shown, rows.length, 'account');
    };

    const addRow = (user, prepend) => {
        const row = userRow(user, { roles, sections, onSaved: afterSave });
        rows.push(row);
        if (prepend) {
            tbody.insertBefore(row.element, tbody.firstChild);
        } else {
            tbody.appendChild(row.element);
        }
    };
    users.forEach((u) => addRow(u, false));

    const table = h('div', { class: 'table-wrap', tabindex: '0', role: 'region', 'aria-label': 'User accounts' },
        h('table', { class: 'data-table users-table' },
            h('caption', { class: 'sr-only' }, 'User accounts. Change a row, then choose Save for that row.'),
            h('thead', null, h('tr', null,
                h('th', { scope: 'col' }, 'Account'),
                h('th', { scope: 'col' }, 'Display name'),
                h('th', { scope: 'col' }, 'Role'),
                h('th', { scope: 'col' }, 'Sections'),
                h('th', { scope: 'col' }, 'Active'),
                h('th', { scope: 'col' }, h('span', { class: 'sr-only' }, 'Actions')))),
            tbody));

    const toolbar = h('div', { class: 'toolbar' },
        h('div', { class: 'search-box' },
            h('label', { for: 'user-search', class: 'sr-only' }, 'Search accounts'),
            icon('search'),
            h('input', {
                type: 'search', id: 'user-search', class: 'input input-search', placeholder: 'Search accounts',
                autocomplete: 'off', spellcheck: 'false',
                oninput: debounce((event) => { query = event.target.value; applyFilter(); }, 120),
            })),
        count);

    replace(ctx.main, header, adminTabs('users'),
        h('section', { class: 'card card-flush', 'aria-label': 'User accounts' }, toolbar, table),
        addUserCard({ roles, sections, onCreated: (user) => { addRow(user, true); applyFilter(); } }),
        h('p', { class: 'footnote' }, 'Changes apply to that user’s next request. Resetting a password signs the user out everywhere.'));
    applyFilter();

    async function afterSave(user) {
        // Editing yourself can change what you may see: refresh the session and redraw.
        if (state.me && sameId(user.username, state.me.user.username)) {
            try {
                setSession(await api.get('/api/me'));
                navigate('#' + parseHash().path);
            } catch (error) {
                toastError(error);
            }
        }
    }
}

// ---------------------------------------------------------------- user rows

/** Section checkboxes plus the "all sections" switch, shared by rows and the add form. */
function sectionPicker({ sections, role, allSections, selected, label, onChange }) {
    const groupId = uid('sections');
    const all = h('input', { type: 'checkbox', class: 'checkbox', id: groupId + '-all', checked: allSections, onchange: () => { sync(); onChange(); } });
    const boxes = sections.map((s) => h('input', {
        type: 'checkbox', class: 'checkbox', id: groupId + '-' + uid('s'), value: s.id,
        checked: selected.some((x) => sameId(x, s.id)),
        onchange: onChange,
    }));
    const element = h('fieldset', { class: 'section-picker' },
        h('legend', { class: 'sr-only' }, label),
        h('label', { class: 'check check-all', for: all.id }, all, h('span', null, 'All sections')),
        h('span', { class: 'check-group' }, sections.map((s, i) => h('label', { class: 'check', for: boxes[i].id, title: s.title || s.id },
            boxes[i], h('span', null, s.id)))));
    let currentRole = role;
    function sync() {
        const roleAllows = allowsAllSections(currentRole);
        if (currentRole === 'ADMIN') {
            all.checked = true;
        } else if (!roleAllows) {
            all.checked = false;
        }
        all.disabled = !roleAllows || currentRole === 'ADMIN';
        boxes.forEach((b) => { b.disabled = all.checked; });
    }
    sync();
    return {
        element,
        setRole(next) {
            currentRole = next;
            sync();
        },
        value() {
            return {
                allSections: all.checked,
                sections: all.checked ? [] : boxes.filter((b) => b.checked).map((b) => b.value),
            };
        },
    };
}

function roleSelect(roles, value, label, onChange) {
    return h('select', { class: 'select select-compact', 'aria-label': label, onchange: onChange },
        roles.map((r) => h('option', { value: r.name, selected: r.name === value }, r.label || r.name)));
}

function userRow(initial, { roles, sections, onSaved }) {
    let user = initial;
    const element = h('tr');

    function draw() {
        const isSelf = state.me && sameId(user.username, state.me.user.username);
        const nameInput = h('input', {
            type: 'text', class: 'input input-compact', value: user.displayName || '', maxlength: '120',
            'aria-label': 'Display name for ' + user.username, oninput: changed,
        });
        const role = roleSelect(roles, user.role, 'Role for ' + user.username, () => {
            picker.setRole(role.value);
            changed();
        });
        const picker = sectionPicker({
            sections, role: user.role, allSections: user.allSections === true,
            selected: Array.isArray(user.sections) ? user.sections : [],
            label: 'Sections for ' + user.username, onChange: changed,
        });
        const activeId = uid('active');
        const active = h('input', {
            type: 'checkbox', class: 'switch', id: activeId, checked: user.active !== false, disabled: isSelf,
            onchange: changed,
        });
        const save = button('Save', { kind: 'primary', small: true, disabled: true, ariaLabel: 'Save changes to ' + user.username });
        const reset = button('Reset password', { kind: 'ghost', small: true, iconName: 'key', ariaLabel: 'Reset password for ' + user.username });
        const note = h('p', { class: 'row-note', 'aria-live': 'polite' });

        function draft() {
            const sectionValue = picker.value();
            return {
                displayName: nameInput.value,
                role: role.value,
                allSections: sectionValue.allSections,
                sections: sectionValue.sections,
                active: active.checked,
            };
        }

        function changed() {
            const d = draft();
            const original = {
                displayName: user.displayName || '',
                role: user.role,
                allSections: user.allSections === true || user.role === 'ADMIN',
                sections: (user.allSections || user.role === 'ADMIN') ? [] : (user.sections || []).map(String).sort(),
                active: user.active !== false,
            };
            const dirty = d.displayName !== original.displayName || d.role !== original.role
                || d.allSections !== original.allSections || d.active !== original.active
                || d.sections.slice().sort().join('|') !== original.sections.join('|');
            save.disabled = !dirty;
            element.classList.toggle('is-dirty', dirty);
            note.textContent = dirty ? 'Unsaved changes' : '';
        }

        save.addEventListener('click', async () => {
            const d = draft();
            const problem = validateUser(d);
            if (problem) {
                note.textContent = problem;
                toast(problem, 'error');
                return;
            }
            save.disabled = true;
            try {
                const body = await api.put(path('admin', 'users', user.username), {
                    displayName: d.displayName.trim(), role: d.role, allSections: d.allSections,
                    sections: d.sections, active: d.active,
                });
                user = body.user || { ...user, ...d };
                draw();
                toast('Saved ' + user.username + '.', 'success', 3000);
                onSaved(user);
            } catch (error) {
                toastError(error);
                changed();
            }
        });
        reset.addEventListener('click', () => resetPassword(user));

        replace(element,
            h('th', { scope: 'row', class: 'account-cell' },
                h('span', { class: 'account-name' }, user.username),
                isSelf ? h('span', { class: 'tag' }, 'you') : null,
                h('span', { class: 'account-role' }, roleBadge(user.role, user.roleLabel))),
            h('td', null, nameInput),
            h('td', null, role),
            h('td', null, picker.element),
            h('td', null, h('label', { class: 'switch-label', for: activeId }, active,
                h('span', { class: 'switch-text' }, user.active !== false ? 'Active' : 'Inactive')),
            isSelf ? h('span', { class: 'row-hint' }, 'You cannot deactivate yourself') : null),
            h('td', { class: 'cell-action' }, h('div', { class: 'button-row' }, save, reset), note));
        element.classList.toggle('is-inactive', user.active === false);
        element.classList.remove('is-dirty');
    }

    draw();
    return { element, user: () => user };
}

// ----------------------------------------------------------------- dialogs

function passwordField(labelText, autocomplete = 'new-password') {
    const input = h('input', { type: 'password', class: 'input', autocomplete, minlength: String(MIN_PASSWORD), maxlength: '256', required: true });
    input.id = uid('pw');
    const toggle = h('button', {
        type: 'button', class: 'icon-button input-addon', 'aria-pressed': 'false', 'aria-label': 'Show password',
        'aria-controls': input.id,
        onclick: () => {
            const show = input.type === 'password';
            input.type = show ? 'text' : 'password';
            toggle.setAttribute('aria-pressed', String(show));
            toggle.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
            replace(toggle, icon(show ? 'eyeOff' : 'eye'));
        },
    }, icon('eye'));
    const element = h('div', { class: 'field' },
        h('label', { class: 'field-label', for: input.id }, labelText),
        h('div', { class: 'input-group' }, input, toggle));
    return { element, input };
}

function resetPassword(user) {
    const first = passwordField('New password');
    const second = passwordField('Repeat new password');
    const message = h('p', { class: 'form-error', 'aria-live': 'assertive' });
    const { dialog } = openDialog({
        title: 'Reset password for ' + user.username,
        content: [
            h('p', { class: 'muted' }, 'At least ' + MIN_PASSWORD + ' characters. The user is signed out everywhere and must use the new password.'),
            first.element, second.element, message,
        ],
        actions: [
            { label: 'Cancel', kind: 'secondary' },
            {
                label: 'Set password', kind: 'primary',
                onClick: async () => {
                    const password = first.input.value;
                    if (password.length < MIN_PASSWORD) {
                        message.textContent = 'Use at least ' + MIN_PASSWORD + ' characters.';
                        first.input.focus();
                        return false;
                    }
                    if (password !== second.input.value) {
                        message.textContent = 'The two passwords do not match.';
                        second.input.focus();
                        return false;
                    }
                    try {
                        await api.post(path('admin', 'users', user.username, 'password'), { password });
                    } catch (error) {
                        message.textContent = error.message;
                        return false;
                    }
                    toast('Password changed. ' + user.username + ' has been signed out everywhere.', 'success');
                    return true;
                },
            },
        ],
    });
    first.input.focus();
    return dialog;
}

// ------------------------------------------------------------------ add user

function addUserCard({ roles, sections, onCreated }) {
    const username = h('input', { type: 'text', class: 'input', required: true, autocomplete: 'off', autocapitalize: 'none', spellcheck: 'false', maxlength: '120' });
    const displayName = h('input', { type: 'text', class: 'input', required: true, autocomplete: 'off', maxlength: '120' });
    const defaultRole = roles.some((r) => r.name === 'TA') ? 'TA' : roles[0].name;
    const role = roleSelect(roles, defaultRole, 'Role', () => picker.setRole(role.value));
    role.removeAttribute('aria-label');
    role.classList.remove('select-compact');
    const picker = sectionPicker({
        sections, role: defaultRole, allSections: false, selected: [], label: 'Sections', onChange: () => {},
    });
    const password = passwordField('Initial password');
    const message = h('p', { class: 'form-error', 'aria-live': 'assertive' });
    const submit = h('button', { type: 'submit', class: 'button button-primary' }, icon('plus'), h('span', null, 'Create account'));

    const form = h('form', {
        class: 'form-grid', novalidate: true,
        onsubmit: async (event) => {
            event.preventDefault();
            message.textContent = '';
            const sectionValue = picker.value();
            const draft = {
                username: username.value.trim(),
                displayName: displayName.value.trim(),
                role: role.value,
                allSections: sectionValue.allSections,
                sections: sectionValue.sections,
                password: password.input.value,
            };
            const problem = !draft.username ? 'Enter a username.'
                : /\s|,/.test(draft.username) ? 'Usernames cannot contain spaces or commas.'
                    : validateUser({ ...draft, active: true })
                        || (draft.password.length < MIN_PASSWORD ? 'The initial password needs at least ' + MIN_PASSWORD + ' characters.' : null);
            if (problem) {
                message.textContent = problem;
                return;
            }
            submit.disabled = true;
            try {
                const body = await api.post('/api/admin/users', draft);
                onCreated(body.user);
                toast('Created ' + body.user.username + '.', 'success');
                form.reset();
                role.value = defaultRole;
                picker.setRole(defaultRole);
                username.focus();
            } catch (error) {
                message.textContent = error.message;
            } finally {
                submit.disabled = false;
            }
        },
    },
    field('Username', username, { hint: 'What they type to sign in, e.g. ta.g3' }),
    field('Display name', displayName),
    field('Role', role),
    h('div', { class: 'field field-span' }, h('span', { class: 'field-label' }, 'Sections'), picker.element,
        h('p', { class: 'field-hint' }, 'Admins always cover every section; professors may (course coordinators); TAs need at least one.')),
    password.element,
    h('div', { class: 'form-actions field-span' }, message, submit));

    return card({ title: 'Add an account', subtitle: 'Students are usually added from the roster; staff accounts are added here', className: 'add-user' },
        form);
}
