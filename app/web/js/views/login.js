/**
 * #/login: a brand panel explaining what each role can see, and the sign-in form. When the
 * server runs with web.demo.logins=true it also offers one-click sample accounts, clearly
 * marked as a local demo.
 */
import { api } from '../api.js';
import { h, replace, uid } from '../dom.js';
import { icon, roleBadge } from '../ui.js';

const ROLE_SUMMARY = [
    { role: 'ADMIN', label: 'Administrator', text: 'Every section, user accounts, roles and the audit log.' },
    { role: 'PROFESSOR', label: 'Professor', text: 'Their sections (all of them as coordinator): results, analytics, grading runs and exports.' },
    { role: 'TA', label: 'Teaching assistant', text: 'Results, analytics and diagnostics for assigned sections only, plus a marks export for them.' },
    { role: 'STUDENT', label: 'Student', text: 'Their own marks and test outcomes, set against the class mean and median.' },
];

export function render(ctx) {
    const info = ctx.publicInfo || {};
    const course = info.course || 'IS442';

    const usernameInput = h('input', {
        id: 'login-username', name: 'username', type: 'text', class: 'input', required: true,
        autocomplete: 'username', autocapitalize: 'none', spellcheck: 'false', maxlength: '120',
    });
    const passwordInput = h('input', {
        id: 'login-password', name: 'password', type: 'password', class: 'input', required: true,
        autocomplete: 'current-password', maxlength: '256',
    });
    const reveal = h('button', {
        type: 'button', class: 'icon-button input-addon', 'aria-pressed': 'false',
        'aria-controls': 'login-password', 'aria-label': 'Show password',
        onclick: () => {
            const show = passwordInput.type === 'password';
            passwordInput.type = show ? 'text' : 'password';
            reveal.setAttribute('aria-pressed', String(show));
            reveal.setAttribute('aria-label', show ? 'Hide password' : 'Show password');
            replace(reveal, icon(show ? 'eyeOff' : 'eye'));
            passwordInput.focus();
        },
    }, icon('eye'));

    // Stays in the page so assistive technology announces each new message.
    const message = h('div', { class: 'login-message', id: 'login-message', 'aria-live': 'assertive' });
    const submit = h('button', { type: 'submit', class: 'button button-primary button-block' }, h('span', null, 'Sign in'));
    const demoButtons = [];

    function showMessage(text, kind) {
        replace(message, text ? h('p', { class: ['callout', kind === 'locked' ? 'callout-warn' : 'callout-bad'] },
            icon(kind === 'locked' ? 'lock' : 'alert'), h('span', null, text)) : null);
        if (text) {
            usernameInput.setAttribute('aria-describedby', 'login-message');
        } else {
            usernameInput.removeAttribute('aria-describedby');
        }
    }

    function setBusy(busy) {
        submit.disabled = busy;
        submit.setAttribute('aria-busy', String(busy));
        replace(submit, h('span', null, busy ? 'Signing in…' : 'Sign in'));
        demoButtons.forEach((b) => { b.disabled = busy; });
    }

    async function signIn(username, password) {
        setBusy(true);
        showMessage(null);
        try {
            await api.post('/api/login', { username, password });
            await ctx.onSignedIn();
        } catch (error) {
            if (!ctx.alive()) {
                return;
            }
            if (error.status === 429) {
                showMessage(error.message || 'Too many failed sign-ins for this account. Wait a few minutes, then try again.', 'locked');
            } else if (error.status === 401) {
                showMessage(error.message || 'The username or password is not correct.');
            } else {
                showMessage(error.message || 'Sign-in failed.');
            }
            passwordInput.value = '';
            passwordInput.focus();
        } finally {
            if (ctx.alive()) {
                setBusy(false);
            }
        }
    }

    const form = h('form', {
        class: 'login-form', novalidate: true,
        onsubmit: (event) => {
            event.preventDefault();
            const username = usernameInput.value.trim();
            const password = passwordInput.value;
            if (!username || !password) {
                showMessage('Enter your username and password.');
                (username ? passwordInput : usernameInput).focus();
                return;
            }
            signIn(username, password);
        },
    },
    h('div', { class: 'field' }, h('label', { class: 'field-label', for: 'login-username' }, 'Username'), usernameInput),
    h('div', { class: 'field' }, h('label', { class: 'field-label', for: 'login-password' }, 'Password'),
        h('div', { class: 'input-group' }, passwordInput, reveal)),
    message,
    submit);

    const headingId = uid('login-title');
    const panel = h('div', { class: 'login-panel' },
        h('section', { class: 'card login-card', 'aria-labelledby': headingId },
            h('div', { class: 'card-body' },
                h('h1', { class: 'login-title', id: headingId, tabindex: '-1' }, 'Sign in'),
                h('p', { class: 'muted' }, 'Use the course account your instructor gave you.'),
                form)),
        demoSection(info, (account) => signIn(account.username, info.demoPassword), demoButtons));

    const brand = h('section', { class: 'login-brand', 'aria-label': 'About Auto-Grader' },
        h('div', { class: 'login-brand-inner' },
            h('div', { class: 'brand-lockup' },
                h('img', { src: 'favicon.svg', alt: '', width: '40', height: '40', class: 'brand-lockup-mark' }),
                h('div', null,
                    h('p', { class: 'brand-lockup-name' }, 'Auto-Grader'),
                    h('p', { class: 'brand-lockup-course' }, course + ' · Java programming assessments'))),
            h('p', { class: 'login-purpose' },
                'Marks, test outcomes and class analytics for every grading run, limited to the sections you are responsible for.'),
            h('h2', { class: 'login-roles-title' }, 'What each role can do'),
            h('ul', { class: 'role-list' }, ROLE_SUMMARY.map((r) => h('li', null,
                roleBadge(r.role, r.label), h('span', { class: 'role-list-text' }, r.text)))),
            h('p', { class: 'login-footnote' }, 'Runs on this computer only. Access is checked by the server on every request.')));

    replace(ctx.main, h('div', { class: 'login' }, brand, panel));
    usernameInput.focus();
}

/** The local-demo account grid, or nothing when the server does not offer it. */
function demoSection(info, onPick, buttons) {
    const accounts = Array.isArray(info.demoAccounts) ? info.demoAccounts : [];
    if (info.demoLogins !== true || accounts.length === 0 || typeof info.demoPassword !== 'string') {
        return null;
    }
    const titleId = uid('demo-title');
    const grid = h('ul', { class: 'demo-grid' });
    for (const account of accounts) {
        const name = account.displayName || account.username;
        const scope = account.scope || '';
        const button = h('button', {
            type: 'button', class: 'demo-account',
            'aria-label': 'Sign in as ' + name + ' (' + (account.roleLabel || account.role || '') + (scope ? ', ' + scope : '') + ')',
            onclick: () => onPick(account),
        },
        roleBadge(account.role, account.roleLabel),
        h('span', { class: 'demo-name' }, name),
        h('span', { class: 'demo-meta' }, account.username),
        scope ? h('span', { class: 'demo-scope' }, scope) : null);
        buttons.push(button);
        grid.appendChild(h('li', null, button));
    }
    return h('section', { class: 'demo', 'aria-labelledby': titleId },
        h('div', { class: 'demo-head' },
            h('h2', { class: 'demo-title', id: titleId }, 'Sample accounts (local demo)'),
            h('span', { class: 'demo-tag' }, 'Demo only')),
        h('p', { class: 'demo-note' },
            'Shown because this server runs with ', h('code', null, 'web.demo.logins=true'),
            '. Each button signs in with the shared sample password. Turn it off before real use.'),
        grid);
}
