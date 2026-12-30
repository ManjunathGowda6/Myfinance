(() => {
    const TOKEN_KEY = 'finance_rule_jwt';
    const USER_KEY = 'finance_rule_user';

    const TX_INITIAL_LIMIT = 10;

    const state = {
        token: localStorage.getItem(TOKEN_KEY) || null,
        username: localStorage.getItem(USER_KEY) || '',
        googleClientId: '',
        buckets: [],
        borrows: [],
        transactions: [],
        txById: new Map(),
        isFiltered: false,
        activeBucketModal: null,
        txLimit: TX_INITIAL_LIMIT
    };

    const $ = (id) => document.getElementById(id);

    async function withBusy(btn, fn) {
        if (!btn) return fn();
        const prevDisabled = btn.disabled;
        btn.disabled = true;
        try {
            return await fn();
        } finally {
            btn.disabled = prevDisabled;
        }
    }

    const IST_DATE_FMT = new Intl.DateTimeFormat('en-CA', {
        timeZone: 'Asia/Kolkata',
        year: 'numeric',
        month: '2-digit',
        day: '2-digit'
    });

    const IST_CLOCK_FMT = new Intl.DateTimeFormat('en-IN', {
        timeZone: 'Asia/Kolkata',
        day: '2-digit',
        month: 'short',
        year: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        hour12: true
    });

    function todayISO() {
        // Real-time IST (UTC+05:30) YYYY-MM-DD date, never UTC
        return IST_DATE_FMT.format(new Date());
    }

    let lastKnownIstDate = todayISO();
    let istClockTimer = null;

    function startIstClock() {
        const update = () => {
            const el = $('ist-clock');
            if (el) el.textContent = `${IST_CLOCK_FMT.format(new Date())} IST`;
            const currentIstDate = todayISO();
            if (currentIstDate !== lastKnownIstDate) {
                lastKnownIstDate = currentIstDate;
                if ($('split-date')) $('split-date').value = currentIstDate;
                if ($('borrow-date')) $('borrow-date').value = currentIstDate;
            }
        };
        update();
        if (!istClockTimer) {
            istClockTimer = setInterval(update, 1000);
        }
    }

    function showToast(message, type = 'success') {
        const container = $('toast-container');
        const el = document.createElement('div');
        el.className = `toast ${type}`;
        el.textContent = message;
        container.appendChild(el);
        setTimeout(() => el.remove(), 4200);
    }

    async function api(path, options = {}) {
        const headers = { ...(options.headers || {}) };
        if (state.token) {
            headers['Authorization'] = `Bearer ${state.token}`;
        }
        if (!(options.body instanceof FormData) && !headers['Content-Type'] && options.body) {
            headers['Content-Type'] = 'application/json';
        }

        const res = await fetch(path, { ...options, headers });
        if (res.status === 401 && !path.startsWith('/api/auth/')) {
            logout();
            throw new Error('Session expired. Please sign in again.');
        }

        if (!res.ok) {
            let errMsg = `Request failed (${res.status})`;
            try {
                const errJson = await res.json();
                if (errJson.error) errMsg = errJson.error;
            } catch (_) {}
            throw new Error(errMsg);
        }

        const contentType = res.headers.get('content-type') || '';
        if (contentType.includes('application/json')) {
            return res.json();
        }
        return res;
    }

    function switchAuthPanel(panelId) {
        document.querySelectorAll('.auth-panel').forEach((p) => p.classList.add('hidden'));
        $(panelId).classList.remove('hidden');
    }

    function setSession(authData) {
        state.token = authData.token;
        state.username = authData.username;
        localStorage.setItem(TOKEN_KEY, state.token);
        localStorage.setItem(USER_KEY, state.username);
        enterDashboard();
    }

    function logout() {
        if (istClockTimer) {
            clearInterval(istClockTimer);
            istClockTimer = null;
        }
        state.token = null;
        state.username = '';
        localStorage.removeItem(TOKEN_KEY);
        localStorage.removeItem(USER_KEY);
        $('dashboard-view').classList.add('hidden');
        $('auth-view').classList.remove('hidden');
        switchAuthPanel('panel-login');
    }

    // Google Identity Services (lazy-loaded only when configured)
    async function initGoogleSignIn() {
        try {
            const cfg = await api('/api/auth/config');
            state.googleClientId = cfg.googleClientId || '';
            if (!state.googleClientId) return;

            $('google-signin-section').classList.remove('hidden');
            const renderGoogle = () => {
                if (window.google && window.google.accounts && window.google.accounts.id) {
                    window.google.accounts.id.initialize({
                        client_id: state.googleClientId,
                        callback: async (response) => {
                            try {
                                const data = await api('/api/auth/google', {
                                    method: 'POST',
                                    body: JSON.stringify({ idToken: response.credential })
                                });
                                setSession(data);
                                showToast('Signed in with Google!');
                            } catch (err) {
                                showToast(err.message, 'error');
                            }
                        }
                    });
                    window.google.accounts.id.renderButton($('google-btn-container'), {
                        theme: 'filled_black',
                        size: 'large',
                        width: 320,
                        text: 'continue_with'
                    });
                }
            };

            if (window.google && window.google.accounts && window.google.accounts.id) {
                renderGoogle();
            } else {
                const script = document.createElement('script');
                script.src = 'https://accounts.google.com/gsi/client';
                script.async = true;
                script.defer = true;
                script.onload = renderGoogle;
                document.head.appendChild(script);
            }
        } catch (_) {}
    }

    // Auth Event Listeners
    document.querySelectorAll('[data-switch]').forEach((btn) => {
        btn.addEventListener('click', () => switchAuthPanel(btn.getAttribute('data-switch')));
    });

    $('form-login').addEventListener('submit', async (e) => {
        e.preventDefault();
        const btn = e.target.querySelector('button[type="submit"]');
        await withBusy(btn, async () => {
            try {
                const data = await api('/api/auth/login', {
                    method: 'POST',
                    body: JSON.stringify({
                        username: $('login-username').value,
                        password: $('login-password').value
                    })
                });
                setSession(data);
                showToast(`Welcome, ${data.username}!`);
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    $('form-register').addEventListener('submit', async (e) => {
        e.preventDefault();
        try {
            const email = $('reg-email').value.trim();
            const data = await api('/api/auth/register', {
                method: 'POST',
                body: JSON.stringify({
                    username: $('reg-username').value.trim(),
                    email,
                    password: $('reg-password').value
                })
            });
            $('verify-email-input').value = data.email || email;
            $('verify-email-display').textContent = data.email || email;
            switchAuthPanel('panel-verify-otp');
            showToast(data.message);
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    $('form-verify-otp').addEventListener('submit', async (e) => {
        e.preventDefault();
        try {
            const data = await api('/api/auth/verify-otp', {
                method: 'POST',
                body: JSON.stringify({
                    email: $('verify-email-input').value,
                    otp: $('verify-otp-code').value.trim()
                })
            });
            setSession(data);
            showToast('Email verified! Account activated.');
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    $('btn-resend-reg-otp').addEventListener('click', async () => {
        try {
            const data = await api('/api/auth/resend-otp', {
                method: 'POST',
                body: JSON.stringify({ email: $('verify-email-input').value, purpose: 'REGISTER' })
            });
            showToast(data.message);
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    $('form-forgot').addEventListener('submit', async (e) => {
        e.preventDefault();
        try {
            const email = $('forgot-email').value.trim();
            const data = await api('/api/auth/forgot-password', {
                method: 'POST',
                body: JSON.stringify({ email })
            });
            $('reset-email-input').value = email;
            $('reset-email-display').textContent = email;
            switchAuthPanel('panel-reset-otp');
            showToast(data.message);
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    $('form-reset-otp').addEventListener('submit', async (e) => {
        e.preventDefault();
        try {
            const data = await api('/api/auth/reset-password', {
                method: 'POST',
                body: JSON.stringify({
                    email: $('reset-email-input').value,
                    otp: $('reset-otp-code').value.trim(),
                    newPassword: $('reset-new-password').value
                })
            });
            showToast(data.message);
            switchAuthPanel('panel-login');
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    $('btn-resend-reset-otp').addEventListener('click', async () => {
        try {
            const data = await api('/api/auth/resend-otp', {
                method: 'POST',
                body: JSON.stringify({ email: $('reset-email-input').value, purpose: 'RESET_PASSWORD' })
            });
            showToast(data.message);
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    $('btn-logout').addEventListener('click', logout);

    // Dashboard Logic
    async function enterDashboard() {
        $('auth-view').classList.add('hidden');
        $('dashboard-view').classList.remove('hidden');
        $('current-user-label').textContent = `@${state.username}`;
        $('split-date').value = todayISO();
        $('borrow-date').value = todayISO();
        startIstClock();
        await refreshAll();
    }

    function getTxFilterQuery() {
        const params = new URLSearchParams();
        if ($('filter-from').value) params.set('from', $('filter-from').value);
        if ($('filter-to').value) params.set('to', $('filter-to').value);
        if ($('filter-bucket').value && $('filter-bucket').value !== 'ALL') {
            params.set('bucket', $('filter-bucket').value);
        }
        const qs = params.toString();
        return qs ? `?${qs}` : '';
    }

    async function refreshAll() {
        const qs = getTxFilterQuery();
        const dash = await api(`/api/dashboard${qs}`);
        state.isFiltered = Boolean(qs);
        state.buckets = dash.buckets || [];
        state.borrows = dash.borrows || [];
        state.transactions = dash.transactions || [];
        state.txById = new Map(state.transactions.map((t) => [String(t.id), t]));
        renderBuckets(dash);
        renderSplits(dash.splits || []);
        renderBorrows(state.borrows);
        renderTransactions(state.transactions);
        renderDocuments(dash.documents || []);
    }

    function renderBuckets(data) {
        const netEl = $('net-total-value');
        const netVal = Number(data.netTotal || 0);
        netEl.textContent = netVal.toFixed(2);
        netEl.classList.toggle('negative-balance', netVal < 0);

        const html = (data.buckets || []).map((b) => {
            const bal = Number(b.balance);
            const isOthers = b.name === 'Others';
            const title = isOthers ? 'Others (No Control)' : `${b.name} Bucket`;
            return `
                <div class="bucket-card${isOthers ? ' bucket-others' : ''}" role="button" tabindex="0" data-open-bucket="${b.name}">
                    <div class="bucket-top">
                        <span class="bucket-name">${title}</span>
                        <span class="bucket-hint">History →</span>
                    </div>
                    ${isOthers ? '<span class="bucket-sub-tag">Fixed / External • No Auto-Split</span>' : ''}
                    <div class="bucket-balance ${bal < 0 ? 'negative-balance' : ''}">${bal.toFixed(2)}</div>
                    <div class="bucket-actions">
                        <button type="button" class="btn btn-success btn-sm" data-bucket="${b.name}" data-type="DIRECT_IN">+ In</button>
                        <button type="button" class="btn btn-danger btn-sm" data-bucket="${b.name}" data-type="OUT">- Out</button>
                    </div>
                </div>
            `;
        });
        $('buckets-grid').innerHTML = html.join('');
    }

    $('buckets-grid').addEventListener('click', (e) => {
        const txBtn = e.target.closest('button[data-bucket]');
        if (txBtn) {
            e.stopPropagation();
            openBucketModal(txBtn.getAttribute('data-bucket'), txBtn.getAttribute('data-type'));
            return;
        }
        const card = e.target.closest('.bucket-card[data-open-bucket]');
        if (card) openBucketHistory(card.getAttribute('data-open-bucket'));
    });

    $('buckets-grid').addEventListener('keydown', (e) => {
        if ((e.key === 'Enter' || e.key === ' ') && !e.target.closest('button')) {
            const card = e.target.closest('.bucket-card[data-open-bucket]');
            if (card) {
                e.preventDefault();
                openBucketHistory(card.getAttribute('data-open-bucket'));
            }
        }
    });

    async function openBucketHistory(bucketName) {
        state.activeBucketModal = bucketName;
        $('bhist-title').textContent = `${bucketName} Bucket Transactions`;
        $('bhist-count').textContent = 'Loading...';
        $('bhist-tbody').innerHTML = '';
        $('bucket-history-modal').classList.remove('hidden');

        let rows;
        if (!state.isFiltered) {
            rows = state.transactions.filter((t) => t.bucketName === bucketName);
        } else {
            try {
                rows = await api(`/api/transactions?bucket=${encodeURIComponent(bucketName)}`);
            } catch (err) {
                showToast(err.message, 'error');
                return;
            }
        }

        const bucketObj = state.buckets.find((b) => b.name === bucketName);
        const currentBal = bucketObj ? Number(bucketObj.balance) : 0;

        let totalIn = 0;
        let totalOut = 0;
        const html = [];
        for (let i = 0; i < rows.length; i++) {
            const tx = rows[i];
            state.txById.set(String(tx.id), tx);
            const amt = Number(tx.amount);
            const isIn = tx.type === 'SPLIT_IN' || tx.type === 'DIRECT_IN' || tx.type === 'BORROW_IN' || tx.type === 'REFUND_IN';
            if (isIn) totalIn += amt;
            else totalOut += amt;

            const canModify = tx.type === 'DIRECT_IN' || tx.type === 'OUT' || tx.type === 'SPLIT_IN';
            const actionsHtml = canModify
                ? `<div class="action-btns">
                        <button type="button" class="btn btn-ghost btn-sm btn-edit-tx" data-tx-id="${tx.id}">Edit</button>
                        <button type="button" class="btn btn-danger btn-sm btn-del-tx" data-tx-id="${tx.id}">Delete</button>
                   </div>`
                : '<span class="muted-text">—</span>';
            html.push(`
                <tr>
                    <td>${tx.txDate}</td>
                    <td>${tx.type}</td>
                    <td class="num-col ${isIn ? '' : 'negative-balance'}">${isIn ? '+' : '-'}${amt.toFixed(2)}</td>
                    <td>${escapeHtml(tx.description || '')}</td>
                    <td>${actionsHtml}</td>
                </tr>
            `);
        }

        $('bhist-count').textContent = `${rows.length} transaction${rows.length === 1 ? '' : 's'}`;
        $('bhist-summary').innerHTML = `
            <div><span>Total In</span><strong class="in-val">+${totalIn.toFixed(2)}</strong></div>
            <div><span>Total Out</span><strong class="out-val">-${totalOut.toFixed(2)}</strong></div>
            <div><span>Balance</span><strong class="${currentBal < 0 ? 'negative-balance' : ''}">${currentBal.toFixed(2)}</strong></div>
        `;

        $('bhist-tbody').innerHTML = html.length === 0
            ? '<tr><td colspan="5" class="muted-text">No transactions in this bucket yet.</td></tr>'
            : html.join('');
    }

    $('bhist-tbody').addEventListener('click', (e) => {
        const editBtn = e.target.closest('.btn-edit-tx');
        if (editBtn) {
            openEditTxModal(editBtn.getAttribute('data-tx-id'));
            return;
        }
        const delBtn = e.target.closest('.btn-del-tx');
        if (delBtn) {
            deleteSingleTransaction(delBtn.getAttribute('data-tx-id'), delBtn, state.activeBucketModal);
        }
    });

    function openEditTxModal(txId) {
        const tx = state.txById.get(String(txId));
        if (!tx) return;

        $('etx-id').value = tx.id;
        $('etx-title').textContent = `Edit ${tx.bucketName} Transaction`;
        $('etx-amount').value = Number(tx.amount).toFixed(2);
        $('etx-date').value = tx.txDate;
        $('etx-desc').value = tx.description || '';

        const typeSelect = $('etx-type');
        const typeWrap = $('etx-type-wrap');
        if (tx.type === 'SPLIT_IN') {
            typeWrap.classList.add('hidden');
        } else {
            typeWrap.classList.remove('hidden');
            typeSelect.value = tx.type === 'DIRECT_IN' ? 'DIRECT_IN' : 'OUT';
        }

        $('edit-tx-modal').classList.remove('hidden');
        $('etx-amount').focus();
    }

    function closeEditTxModal() {
        $('edit-tx-modal').classList.add('hidden');
    }

    $('btn-close-etx').addEventListener('click', closeEditTxModal);
    $('btn-cancel-etx').addEventListener('click', closeEditTxModal);
    $('edit-tx-modal').addEventListener('click', (e) => {
        if (e.target.id === 'edit-tx-modal') closeEditTxModal();
    });

    $('form-edit-tx').addEventListener('submit', async (e) => {
        e.preventDefault();
        const txId = $('etx-id').value;
        const tx = state.txById.get(String(txId));
        const btn = $('etx-submit-btn');
        const payload = {
            amount: Number($('etx-amount').value),
            date: $('etx-date').value,
            description: $('etx-desc').value
        };
        if (tx && tx.type !== 'SPLIT_IN') {
            payload.type = $('etx-type').value;
        }

        await withBusy(btn, async () => {
            try {
                await api(`/api/transactions/${txId}`, {
                    method: 'PUT',
                    body: JSON.stringify(payload)
                });
                closeEditTxModal();
                showToast('Transaction updated and bucket balance adjusted.');
                await refreshAll();
                if (state.activeBucketModal && !$('bucket-history-modal').classList.contains('hidden')) {
                    await openBucketHistory(state.activeBucketModal);
                }
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    async function deleteSingleTransaction(txId, btn, refreshBucketModalName = null) {
        await withBusy(btn, async () => {
            try {
                await api(`/api/transactions/${txId}`, { method: 'DELETE' });
                showToast('Amount deleted and bucket balance updated.');
                await refreshAll();
                if (refreshBucketModalName && !$('bucket-history-modal').classList.contains('hidden')) {
                    await openBucketHistory(refreshBucketModalName);
                }
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    }

    function closeBucketHistory() {
        state.activeBucketModal = null;
        $('bucket-history-modal').classList.add('hidden');
    }

    $('btn-close-bhist').addEventListener('click', closeBucketHistory);
    $('bucket-history-modal').addEventListener('click', (e) => {
        if (e.target.id === 'bucket-history-modal') closeBucketHistory();
    });

    function openBucketModal(bucketName, type) {
        $('btx-bucket').value = bucketName;
        $('btx-type').value = type;
        $('btx-amount').value = '';
        $('btx-date').value = todayISO();
        $('btx-desc').value = '';
        $('bucket-modal-title').textContent =
            type === 'DIRECT_IN' ? `Add Funds to ${bucketName}` : `Record Expense from ${bucketName}`;
        $('bucket-modal').classList.remove('hidden');
        $('btx-amount').focus();
    }

    function closeBucketModal() {
        $('bucket-modal').classList.add('hidden');
    }

    $('btn-close-modal').addEventListener('click', closeBucketModal);
    $('btn-cancel-modal').addEventListener('click', closeBucketModal);

    $('form-bucket-tx').addEventListener('submit', async (e) => {
        e.preventDefault();
        const btn = $('btx-submit-btn');
        await withBusy(btn, async () => {
            try {
                await api('/api/transactions/bucket', {
                    method: 'POST',
                    body: JSON.stringify({
                        bucketName: $('btx-bucket').value,
                        type: $('btx-type').value,
                        amount: Number($('btx-amount').value),
                        date: $('btx-date').value,
                        description: $('btx-desc').value
                    })
                });
                closeBucketModal();
                showToast('Transaction recorded.');
                await refreshAll();
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    // Live 25/15/50/10 Preview
    $('split-amount').addEventListener('input', () => {
        const val = parseFloat($('split-amount').value);
        if (!val || val <= 0) {
            ['25', '15', '50', '10'].forEach((k) => { $(`prev-${k}`).textContent = '0.00'; });
            return;
        }
        const totalCents = Math.round(val * 100);
        const c25 = Math.round(totalCents * 0.25);
        const c15 = Math.round(totalCents * 0.15);
        const c50 = Math.round(totalCents * 0.50);
        const c10 = totalCents - c25 - c15 - c50;
        $('prev-25').textContent = (c25 / 100).toFixed(2);
        $('prev-15').textContent = (c15 / 100).toFixed(2);
        $('prev-50').textContent = (c50 / 100).toFixed(2);
        $('prev-10').textContent = (c10 / 100).toFixed(2);
    });

    $('form-split').addEventListener('submit', async (e) => {
        e.preventDefault();
        const btn = e.target.querySelector('button[type="submit"]');
        await withBusy(btn, async () => {
            try {
                await api('/api/transactions/split', {
                    method: 'POST',
                    body: JSON.stringify({
                        amount: Number($('split-amount').value),
                        date: $('split-date').value,
                        description: $('split-desc').value
                    })
                });
                $('split-amount').value = '';
                $('split-desc').value = '';
                ['25', '15', '50', '10'].forEach((k) => { $(`prev-${k}`).textContent = '0.00'; });
                showToast('Income split across 25/15/50/10 buckets!');
                await refreshAll();
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    function renderSplits(splits) {
        const countEl = $('shist-count');
        if (countEl) {
            countEl.textContent = `${splits.length} split${splits.length === 1 ? '' : 's'}`;
        }
        const list = $('splits-list');
        if (splits.length === 0) {
            list.innerHTML = '<p class="muted-text">No auto-split transactions yet.</p>';
            return;
        }

        const html = splits.map((s) => {
            const shares = s.shares || {};
            const breakdown = ['25%', '15%', '50%', '10%']
                .map((k) => `${k}: ${Number(shares[k] || 0).toFixed(2)}`)
                .join(' | ');
            return `
                <div class="split-item">
                    <div class="split-item-info">
                        <div class="split-item-title">${s.txDate} — +${Number(s.totalAmount).toFixed(2)} (${escapeHtml(s.description || '')})</div>
                        <div class="split-item-shares">${breakdown}</div>
                    </div>
                    <button type="button" class="btn btn-danger btn-sm btn-del-split" data-split-id="${escapeHtml(s.splitGroupId)}">Delete</button>
                </div>
            `;
        });
        list.innerHTML = html.join('');
    }

    function openSplitHistory() {
        $('split-history-modal').classList.remove('hidden');
    }

    function closeSplitHistory() {
        $('split-history-modal').classList.add('hidden');
    }

    $('btn-open-split-history').addEventListener('click', openSplitHistory);
    $('btn-close-shist').addEventListener('click', closeSplitHistory);
    $('split-history-modal').addEventListener('click', (e) => {
        if (e.target.id === 'split-history-modal') closeSplitHistory();
    });

    $('splits-list').addEventListener('click', (e) => {
        const delBtn = e.target.closest('.btn-del-split');
        if (!delBtn) return;
        const splitGroupId = delBtn.getAttribute('data-split-id');
        withBusy(delBtn, async () => {
            try {
                await api(`/api/transactions/splits/${encodeURIComponent(splitGroupId)}`, {
                    method: 'DELETE'
                });
                showToast('Auto-split deleted from all 4 buckets.');
                await refreshAll();
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    // Borrow & Pending Refunds
    $('form-borrow').addEventListener('submit', async (e) => {
        e.preventDefault();
        const btn = e.target.querySelector('button[type="submit"]');
        await withBusy(btn, async () => {
            try {
                await api('/api/borrows', {
                    method: 'POST',
                    body: JSON.stringify({
                        lenderBucket: $('borrow-lender').value,
                        borrowerBucket: $('borrow-borrower').value,
                        amount: Number($('borrow-amount').value),
                        date: $('borrow-date').value,
                        note: $('borrow-note').value
                    })
                });
                $('borrow-amount').value = '';
                $('borrow-note').value = '';
                showToast('Borrow recorded.');
                await refreshAll();
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    $('toggle-settled').addEventListener('change', () => renderBorrows(state.borrows));

    function renderBorrows(list) {
        const showSettled = $('toggle-settled').checked;
        const filtered = list.filter((b) => showSettled ? true : b.status !== 'SETTLED');
        const container = $('borrows-list');

        if (filtered.length === 0) {
            container.innerHTML = `<p class="muted-text">${showSettled ? 'No borrow records.' : 'No pending refunds.'}</p>`;
            return;
        }

        const html = filtered.map((b) => {
            const rem = Number(b.remainingAmount).toFixed(2);
            const orig = Number(b.originalAmount).toFixed(2);
            const controls = b.status !== 'SETTLED'
                ? `<div class="refund-controls">
                        <input type="number" step="0.01" min="0.01" max="${rem}" value="${rem}" class="refund-input" />
                        <button type="button" class="btn btn-primary btn-sm btn-refund" data-borrow-id="${b.id}">Refund</button>
                   </div>`
                : '';
            return `
                <div class="borrow-item">
                    <div class="borrow-info">
                        <div class="borrow-title">
                            ${b.borrowerBucket} owes ${b.lenderBucket} — Remaining: ${rem}
                            <span class="status-pill status-${b.status}">${b.status}</span>
                        </div>
                        <div class="borrow-meta">
                            Date: ${b.borrowDate} | Original: ${orig}${b.note ? ` | Note: ${escapeHtml(b.note)}` : ''}
                        </div>
                    </div>
                    ${controls}
                </div>
            `;
        });
        container.innerHTML = html.join('');
    }

    $('borrows-list').addEventListener('click', (e) => {
        const refundBtn = e.target.closest('.btn-refund');
        if (!refundBtn) return;
        const borrowId = refundBtn.getAttribute('data-borrow-id');
        const input = refundBtn.parentElement.querySelector('.refund-input');
        withBusy(refundBtn, async () => {
            try {
                await api(`/api/borrows/${borrowId}/refund`, {
                    method: 'POST',
                    body: JSON.stringify({ amount: Number(input.value), date: todayISO() })
                });
                showToast('Refund processed!');
                await refreshAll();
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    // Transactions & PDF Report
    $('btn-filter-tx').addEventListener('click', () => {
        state.txLimit = TX_INITIAL_LIMIT;
        refreshAll();
    });

    function renderTransactions(rows) {
        const tbody = $('tx-tbody');
        if (rows.length === 0) {
            tbody.innerHTML = '<tr><td colspan="6" class="muted-text">No transactions found.</td></tr>';
            return;
        }

        const limit = Math.min(rows.length, state.txLimit);
        const html = [];
        for (let i = 0; i < limit; i++) {
            const tx = rows[i];
            const canModify = tx.type === 'DIRECT_IN' || tx.type === 'OUT' || tx.type === 'SPLIT_IN';
            const actionsHtml = canModify
                ? `<div class="action-btns">
                        <button type="button" class="btn btn-ghost btn-sm btn-edit-tx" data-tx-id="${tx.id}">Edit</button>
                        <button type="button" class="btn btn-danger btn-sm btn-del-tx" data-tx-id="${tx.id}">Delete</button>
                   </div>`
                : '<span class="muted-text">—</span>';
            html.push(`
                <tr>
                    <td>${tx.txDate}</td>
                    <td><strong>${tx.bucketName}</strong></td>
                    <td>${tx.type}</td>
                    <td class="num-col">${Number(tx.amount).toFixed(2)}</td>
                    <td>${escapeHtml(tx.description || '')}</td>
                    <td>${actionsHtml}</td>
                </tr>
            `);
        }

        if (rows.length > limit || limit > TX_INITIAL_LIMIT) {
            const nextTarget = Math.min(rows.length, state.txLimit * 2);
            const showMoreBtn = rows.length > limit
                ? `<button type="button" class="btn btn-ghost btn-sm btn-show-more-tx">Show More (${limit} → ${nextTarget})</button>`
                : '';
            const showLessBtn = limit > TX_INITIAL_LIMIT
                ? `<button type="button" class="btn btn-ghost btn-sm btn-show-less-tx">Show Less</button>`
                : '';
            html.push(`
                <tr>
                    <td colspan="6">
                        <div class="tx-pagination-bar">
                            <span class="tx-pagination-info">Showing ${limit} of ${rows.length}</span>
                            ${showMoreBtn}
                            ${showLessBtn}
                        </div>
                    </td>
                </tr>
            `);
        }
        tbody.innerHTML = html.join('');
    }

    $('tx-tbody').addEventListener('click', (e) => {
        if (e.target.closest('.btn-show-more-tx')) {
            state.txLimit = state.txLimit * 2;
            renderTransactions(state.transactions);
            return;
        }
        if (e.target.closest('.btn-show-less-tx')) {
            state.txLimit = TX_INITIAL_LIMIT;
            renderTransactions(state.transactions);
            return;
        }
        const editBtn = e.target.closest('.btn-edit-tx');
        if (editBtn) {
            openEditTxModal(editBtn.getAttribute('data-tx-id'));
            return;
        }
        const delBtn = e.target.closest('.btn-del-tx');
        if (delBtn) {
            deleteSingleTransaction(delBtn.getAttribute('data-tx-id'), delBtn);
        }
    });

    $('btn-download-pdf').addEventListener('click', async () => {
        const btn = $('btn-download-pdf');
        await withBusy(btn, async () => {
            try {
                const params = new URLSearchParams();
                if ($('filter-from').value) params.set('from', $('filter-from').value);
                if ($('filter-to').value) params.set('to', $('filter-to').value);
                const qs = params.toString();
                const res = await api(`/api/reports/pdf${qs ? '?' + qs : ''}`);
                const blob = await res.blob();
                const url = URL.createObjectURL(blob);
                const a = document.createElement('a');
                a.href = url;
                a.download = `finance-report-${$('filter-from').value || 'all'}.pdf`;
                document.body.appendChild(a);
                a.click();
                a.remove();
                URL.revokeObjectURL(url);
                showToast('PDF report downloaded.');
            } catch (err) {
                showToast(err.message, 'error');
            }
        });
    });

    // Document Vault
    $('form-upload-doc').addEventListener('submit', async (e) => {
        e.preventDefault();
        const fileInput = $('doc-file-input');
        if (!fileInput.files || !fileInput.files[0]) return;

        const formData = new FormData();
        formData.append('file', fileInput.files[0]);

        try {
            await api('/api/documents', { method: 'POST', body: formData });
            fileInput.value = '';
            showToast('Document uploaded to vault.');
            await loadDocuments();
        } catch (err) {
            showToast(err.message, 'error');
        }
    });

    async function loadDocuments() {
        const docs = await api('/api/documents');
        renderDocuments(docs);
    }

    function renderDocuments(docs) {
        const list = $('documents-list');
        if (docs.length === 0) {
            list.innerHTML = '<p class="muted-text">No documents uploaded yet.</p>';
            return;
        }

        const html = docs.map((doc) => {
            const sizeKb = (doc.fileSize / 1024).toFixed(1);
            const dateStr = `${IST_CLOCK_FMT.format(new Date(doc.uploadedAt))} IST`;
            return `
                <div class="doc-item">
                    <div>
                        <strong>${escapeHtml(doc.originalFilename)}</strong>
                        <div class="borrow-meta">${sizeKb} KB | ${doc.contentType} | ${dateStr}</div>
                    </div>
                    <div class="doc-actions">
                        <button type="button" class="btn btn-ghost btn-sm btn-view-doc" data-doc-id="${doc.id}">View</button>
                        <button type="button" class="btn btn-danger btn-sm btn-del-doc" data-doc-id="${doc.id}">Delete</button>
                    </div>
                </div>
            `;
        });
        list.innerHTML = html.join('');
    }

    $('documents-list').addEventListener('click', async (e) => {
        const viewBtn = e.target.closest('.btn-view-doc');
        if (viewBtn) {
            const docId = viewBtn.getAttribute('data-doc-id');
            try {
                const res = await api(`/api/documents/${docId}/view`);
                const blob = await res.blob();
                const url = URL.createObjectURL(blob);
                window.open(url, '_blank', 'noopener');
                setTimeout(() => URL.revokeObjectURL(url), 60000);
            } catch (err) {
                showToast(err.message, 'error');
            }
            return;
        }

        const delBtn = e.target.closest('.btn-del-doc');
        if (delBtn) {
            const docId = delBtn.getAttribute('data-doc-id');
            withBusy(delBtn, async () => {
                try {
                    await api(`/api/documents/${docId}`, { method: 'DELETE' });
                    showToast('Document deleted.');
                    await refreshAll();
                } catch (err) {
                    showToast(err.message, 'error');
                }
            });
        }
    });

    function escapeHtml(str) {
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;');
    }

    // Boot
    initGoogleSignIn();
    if (state.token) {
        enterDashboard().catch(() => logout());
    }
})();
