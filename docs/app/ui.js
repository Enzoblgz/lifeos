(function () {
  'use strict';
  const L = window.LifeOS;
  const URL_ = 'https://mpivoorbztrqzfbwqlfb.supabase.co';
  const ANON = 'eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Im1waXZvb3JienRycXpmYndxbGZiIiwicm9sZSI6ImFub24iLCJpYXQiOjE3ODM5MzM0NzYsImV4cCI6MjA5OTUwOTQ3Nn0.xV8mzwHgXV6VleCL16lWmw7fissyCZsSu9bLrTUA6hk';
  const sb = window.supabase.createClient(URL_, ANON);
  const root = document.getElementById('root');
  const layer = document.getElementById('layer');

  let user = null, engine = null, status = 'syncing', lastSyncAt = 0;
  let channel = null, syncTimer = null, clockTimer = null, lastId = 0;
  let tab = 'home'; // home | plan | notes | why
  let date = L.today();
  let hideDone = false;
  let catFilter = 'all'; // all | cours | perso | echeances
  let monthJump = false;
  let notesBox = 'notes', query = '';
  let editor = null;

  const nextId = () => (lastId = Math.max(Date.now(), lastId + 1));
  const state = () => engine.view();
  const act = op => engine.dispatch(op);
  const fmt = (k, opts) => L.dateOf(k).toLocaleDateString('fr-FR', opts || { weekday: 'long', day: 'numeric', month: 'long' });

  function h(sel, props, ...kids) {
    const [tag, ...cls] = sel.split('.');
    const el = document.createElement(tag || 'div');
    if (cls.length) el.className = cls.join(' ');
    for (const [k, v] of Object.entries(props || {})) {
      if (k.startsWith('on')) el[k] = v;
      else if (v !== false && v != null) el[k] = v;
    }
    el.append(...kids.flat(Infinity).filter(x => x !== null && x !== false && x !== undefined));
    return el;
  }

  function catOf(block) {
    if (block.nn) return 'echeances';
    const n = (block.n || '').toLowerCase();
    if (/cours|colle|td|tp|ds|dm|maths|physique|chimie|info/.test(n)) return 'cours';
    return 'perso';
  }

  function parseStartEnd(t) {
    if (!t) return null;
    const [a, b] = L.range(t);
    const hasEnd = (t.includes('–') || t.includes('-')) && b > a;
    return { start: a, end: hasEnd ? b : Math.min(24 * 60, a + 60) };
  }

  function fmtHm(min) {
    const m = Math.max(0, Math.min(24 * 60, min));
    return `${String(Math.floor(m / 60)).padStart(2, '0')}h${String(m % 60).padStart(2, '0')}`;
  }

  function syncLabel() {
    if (!navigator.onLine) return 'Hors-ligne';
    if (status === 'syncing') return 'Sync…';
    if (status === 'pending') return 'En attente';
    const t = lastSyncAt ? new Date(lastSyncAt).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' }) : '';
    return t ? `Sync · ${t}` : 'Synchronisé';
  }

  function paintStatus(st) {
    status = st;
    if (st === 'synced') lastSyncAt = Date.now();
    const el = document.getElementById('sync-pill');
    if (el) {
      el.textContent = syncLabel();
      el.className = 'pill-btn' + (!navigator.onLine ? ' warn' : st === 'pending' ? ' warn' : '');
    }
  }

  function openQuickAddMenu() {
    const close = () => layer.replaceChildren();
    layer.replaceChildren(
      h('div.sheet-backdrop', { onclick: e => { if (e.target === e.currentTarget) close(); } },
        h('div.sheet-panel', {},
          h('div.kicker', {}, 'Ajout rapide'),
          h('button.pill-btn.solid', { onclick: () => { close(); openBlockSheet(null, date); } }, 'Nouveau bloc'),
          h('button.pill-btn', { onclick: () => { close(); openNoteSheet(null); } }, 'Note rapide'),
          h('button.pill-btn', { onclick: close }, 'Annuler')
        )
      )
    );
  }

  function openBlockSheet(block, dayKey, defaultHour) {
    const isEdit = !!block;
    const fDate = h('input', { type: 'date', value: block && (block.rec || 'none') === 'none' ? block.d : dayKey });
    const fTitle = h('input', { value: block ? block.n : '', placeholder: 'Titre du bloc' });
    const initRange = block?.t ? `${fmtHm(L.range(block.t)[0])}–${fmtHm((parseStartEnd(block.t)?.end || L.range(block.t)[0] + 60))}` : `${String(defaultHour ?? 9).padStart(2, '0')}h00–${String(Math.min(23, (defaultHour ?? 9) + 1)).padStart(2, '0')}h00`;
    const fTime = h('input', { value: initRange, placeholder: '09h00–10h00' });
    const fNn = h('input', { type: 'checkbox', checked: !!(block && block.nn) });
    const fRec = h('select', {},
      h('option', { value: 'none' }, 'Une fois'),
      h('option', { value: 'daily' }, 'Chaque jour'),
      h('option', { value: 'weekly' }, 'Chaque semaine'),
      h('option', { value: 'monthly' }, 'Chaque mois')
    );
    fRec.value = block ? (block.rec || 'none') : 'none';

    const presets = h('div.chips-bar', {}, [30, 60, 90, 120].map(mins =>
      h('button.chip-filter', {
        type: 'button',
        onclick: () => {
          const start = L.range(fTime.value || '09h00')[0];
          fTime.value = `${fmtHm(start)}–${fmtHm(Math.min(24 * 60, start + mins))}`;
        }
      }, mins === 30 ? '30m' : mins === 60 ? '1h' : mins === 90 ? '1h30' : '2h')
    ));

    const close = () => layer.replaceChildren();
    const save = () => {
      const n = fTitle.value.trim();
      const d = fDate.value;
      if (!n || !d) return fTitle.focus();
      const patch = { d, t: fTime.value.trim(), n, nn: fNn.checked, rec: fRec.value, ri: 1, rd: '' };
      if (!isEdit) act({ type: 'addEvent', ev: { id: nextId(), ...patch } });
      else act({ type: 'editEvent', id: block.id, patch });
      close();
    };

    layer.replaceChildren(
      h('div.sheet-backdrop', { onclick: e => { if (e.target === e.currentTarget) close(); } },
        h('div.sheet-panel', {},
          h('div.section-head', {},
            h('div.kicker', {}, isEdit ? 'Modifier le bloc' : 'Nouveau bloc'),
            h('button.pill-btn', { onclick: close }, 'Fermer')
          ),
          fTitle,
          h('div.chips-bar', {}, fDate, fTime),
          presets,
          h('label', { style: 'display:flex;gap:8px;align-items:center;' }, fNn, h('span', {}, 'Non négociable (NN)')),
          fRec,
          h('div.chips-bar', {},
            h('button.pill-btn.solid', { onclick: save }, 'Enregistrer'),
            isEdit ? h('button.pill-btn', { onclick: () => { act({ type: 'deleteEvent', id: block.id }); close(); } }, 'Supprimer') : null
          )
        )
      )
    );
    fTitle.focus();
  }

    function openNoteSheet(existing) {
    const note = existing
      ? JSON.parse(JSON.stringify(existing))
      : { id: nextId(), title: '', body: '', items: [], pin: false, state: 'active' };
    const box = existing?.state || notesBox || 'notes';
    editor = { note, dirty: false, isNew: !existing };

    const title = h('input', {
      value: note.title || '',
      placeholder: 'Titre',
      oninput: e => { note.title = e.target.value; editor.dirty = true; }
    });
    const body = h('textarea', {
      rows: 10,
      value: note.body || '',
      placeholder: 'Contenu…',
      oninput: e => { note.body = e.target.value; editor.dirty = true; }
    });

    const close = () => {
      if (editor?.dirty && (note.title.trim() || note.body.trim())) {
        act({ type: 'saveNote', note: { ...note, ts: Date.now() } });
      }
      editor = null;
      layer.replaceChildren();
    };

    const moveNote = (opType) => {
      if (existing) {
        act({ type: opType, id: existing.id });
      }
      editor = null;
      layer.replaceChildren();
    };

    const actions = [
      h('button.pill-btn.solid', { onclick: close }, 'Enregistrer')
    ];

    if (existing) {
      if (box === 'notes') {
        actions.push(
          h('button.pill-btn', { onclick: () => moveNote('archiveNote') }, 'Archiver'),
          h('button.pill-btn.warn', { onclick: () => moveNote('trashNote') }, 'Corbeille')
        );
      } else if (box === 'notes_arch') {
        actions.push(
          h('button.pill-btn', { onclick: () => moveNote('restoreNote') }, 'Restaurer'),
          h('button.pill-btn.warn', { onclick: () => moveNote('trashNote') }, 'Corbeille')
        );
      } else {
        actions.push(
          h('button.pill-btn', { onclick: () => moveNote('restoreNote') }, 'Restaurer'),
          h('button.pill-btn.warn', { onclick: () => moveNote('deleteNote') }, 'Supprimer')
        );
      }
    }

    layer.replaceChildren(
      h('div.sheet-backdrop', { onclick: e => { if (e.target === e.currentTarget) close(); } },
        h('div.sheet-panel', {},
          h('div.section-head', {},
            h('div.kicker', {}, box === 'notes_trash' ? 'Note · Corbeille' : box === 'notes_arch' ? 'Note · Archive' : 'Note'),
            h('button.pill-btn', { onclick: close }, 'Fermer')
          ),
          title,
          body,
          h('div.chips-bar', {}, ...actions)
        )
      )
    );
  }


  function renderHome(s) {
    const today = L.today();
    const blocks = L.blocksOn(s, today);
    const done = L.checks(s, today);
    const doneCount = blocks.filter(b => done.has(L.normId(b.id))).length;
    const now = new Date();
    const nowMin = now.getHours() * 60 + now.getMinutes();
    const cur = L.current(blocks, nowMin);
    const curBlock = cur.i >= 0 ? blocks[cur.i] : null;
    const nextBlock = blocks.find(b => L.range(b.t || '23h59')[0] > nowMin && b.id !== curBlock?.id) || null;

    let progressPct = 0;
    if (curBlock) {
      const rng = parseStartEnd(curBlock.t);
      if (rng) progressPct = Math.max(0, Math.min(100, ((nowMin - rng.start) / Math.max(1, rng.end - rng.start)) * 100));
    }

    const visibleBlocks = blocks.filter(b => !hideDone || !done.has(L.normId(b.id)));
    const upcoming = L.list(s, 'events')
      .filter(e => (e.rec || 'none') === 'none' && e.d > today)
      .sort((a, b) => a.d.localeCompare(b.d))
      .slice(0, 4);

    const hero = h('div.top-hero', {},
      h('div', {},
        h('div.clock-big', {}, now.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' })),
        h('div.date-sub', {}, fmt(today))
      ),
      h('div.top-actions', {},
        h('button.pill-btn.solid', { onclick: () => { tab = 'why'; render(); } }, `STREAK · ${L.streakNow(s)}`),
        h('button.pill-btn', { id: 'sync-pill', onclick: () => engine.sync() }, syncLabel())
      )
    );

    const nowCard = h('div.life-card.clickable.now-card', { onclick: () => { date = today; tab = 'plan'; render(); } },
      h('div.kicker', {}, cur.mode === 'now' && curBlock ? 'MAINTENANT' : 'PROCHAIN BLOC'),
      h('div.now-top', {},
        h('div.now-title', {}, curBlock ? curBlock.n : 'Aucun bloc en cours'),
        curBlock?.t ? h('div.now-time', {}, curBlock.t) : null
      ),
      curBlock ? h('div.progress-track', {}, h('div.progress-fill', { style: `width:${progressPct}%` })) : null,
      h('div.next-line', {}, nextBlock ? `ENSUITE · ${nextBlock.t || ''} ${nextBlock.n}` : 'ENSUITE · Rien de planifié')
    );

    const todayCol = h('div.stack', {},
      h('div.section-head', {},
        h('div.kicker', {}, `Aujourd'hui · ${doneCount}/${blocks.length}`),
        doneCount > 0 ? h('button.pill-btn', { onclick: () => { hideDone = !hideDone; render(); } }, hideDone ? `Voir faits (${doneCount})` : 'Masquer faits') : null
      ),
      blocks.length ? h('div.progress-track', {}, h('div.progress-fill', { style: `width:${Math.round((doneCount / blocks.length) * 100)}%` })) : null,
      ...(visibleBlocks.length ? visibleBlocks.map(b => {
        const isDone = done.has(L.normId(b.id));
        return h('div.block-row' + (isDone ? '.done' : ''), {},
          h('button.check-box', { onclick: () => act({ type: 'check', date: today, id: L.normId(b.id), done: !isDone }) }, isDone ? '✕' : ''),
          h('div.block-time', {}, b.t || '—'),
          h('button.block-name', { onclick: () => openBlockSheet(b, today) }, b.n),
          b.nn ? h('span.nn-badge', {}, 'NN') : h('span')
        );
      }) : [h('div.life-card', {}, h('div.next-line', {}, 'Aucun bloc à afficher.'))])
    );

    const sideCol = h('div.stack', {},
      h('div.life-card', {},
        h('div.kicker', {}, 'À venir'),
        h('div.stack', { style: 'margin-top:10px;gap:8px;' },
          ...(upcoming.length ? upcoming.map(e =>
            h('button.pill-btn', { style: 'text-align:left;border-radius:12px;', onclick: () => { date = e.d; tab = 'plan'; render(); } },
              `${fmt(e.d, { day: 'numeric', month: 'short' })} · ${e.t || ''} ${e.n}`
            )
          ) : [h('div.next-line', {}, 'Rien à venir.')])
        )
      ),
      h('div.life-card', {},
        h('div.kicker', {}, 'Clôture'),
        h('div.next-line', { style: 'margin:8px 0 12px;' }, `Limite sommeil : ${L.cutoff(s)}`),
        h('button.pill-btn.solid', {
          disabled: L.dayStatus(s) !== 'ready',
          onclick: () => act({ type: 'closeDay', at: Date.now() })
        }, 'Close the day')
      )
    );

    return [hero, nowCard, h('div.home-grid', {}, todayCol, sideCol)];
  }

  function renderPlan(s) {
    const monday = L.monday(date);
    const days = [0, 1, 2, 3, 4, 5, 6].map(i => L.addDays(monday, i));
    const now = new Date();
    const nowMin = now.getHours() * 60 + now.getMinutes();
    const isToday = date === L.today();

    const chips = h('div.chips-bar', {},
      ...[
        ['all', 'Tout'],
        ['cours', 'Cours'],
        ['perso', 'Perso'],
        ['echeances', 'Échéances']
      ].map(([k, lbl]) => h('button.chip-filter' + (catFilter === k ? '.on' : ''), { onclick: () => { catFilter = k; render(); } }, lbl)),
      h('button.chip-filter', { onclick: () => { date = L.today(); render(); } }, 'Aujourd’hui'),
      h('button.chip-filter' + (monthJump ? '.on' : ''), { onclick: () => { monthJump = !monthJump; render(); } }, monthJump ? 'Masquer mois' : 'Mois')
    );

    const strip = h('div.week-strip', {}, days.map(k => {
      const dayBlocks = L.blocksOn(s, k);
      const cats = [...new Set(dayBlocks.map(catOf))].slice(0, 3);
      const colorMap = { cours: 'var(--cat-cours)', perso: 'var(--cat-perso)', echeances: 'var(--cat-echeances)' };
      return h('button.day-pill' + (k === date ? '.sel' : ''), { onclick: () => { date = k; render(); } },
        h('div.kicker', {}, fmt(k, { weekday: 'short' })),
        h('div', { style: 'font-weight:900;' }, String(L.dateOf(k).getDate())),
        h('div.day-dots', {}, cats.map(c => h('span.dot', { style: `background:${colorMap[c]}` })))
      );
    }));

    const dayBlocks = L.blocksOn(s, date).filter(b => catFilter === 'all' || catOf(b) === catFilter);
    const timeline = h('div.timeline-wrap', { id: 'tl-scroll' },
      isToday ? h('div.now-line', { style: `top:${8 + (nowMin / 60) * 54}px` }) : null,
      ...Array.from({ length: 24 }, (_, hr) => {
        const matching = dayBlocks.filter(b => Math.floor(L.range(b.t || '00h00')[0] / 60) === hr);
        return h('div.hour-row', {},
          h('div.hour-lbl', {}, `${String(hr).padStart(2, '0')}:00`),
          h('div.hour-slot', { onclick: () => openBlockSheet(null, date, hr) },
            matching.length
              ? matching.map(b => h('button.ev-pill', {
                  style: `border-left:3px solid ${catOf(b) === 'cours' ? 'var(--cat-cours)' : catOf(b) === 'echeances' ? 'var(--cat-echeances)' : 'var(--cat-perso)'}`,
                  onclick: e => { e.stopPropagation(); openBlockSheet(b, date); }
                }, `${b.t || ''} · ${b.n}`))
              : null
          )
        );
      })
    );

    const kids = [
      h('div.section-head', {}, h('h1', { style: 'font-size:26px;' }, fmt(date)), h('button.pill-btn', { id: 'sync-pill', onclick: () => engine.sync() }, syncLabel())),
      chips,
      strip
    ];
    if (monthJump) {
      const first = L.addDays(date, -14);
      kids.push(h('div.life-card', {},
        h('div.kicker', { style: 'margin-bottom:8px;' }, 'Saut rapide (±14j)'),
        h('div.chips-bar', {}, Array.from({ length: 15 }, (_, i) => {
          const k = L.addDays(first, i * 2);
          return h('button.chip-filter', { onclick: () => { date = k; monthJump = false; render(); } }, fmt(k, { day: 'numeric', month: 'short' }));
        }))
      ));
    }
    kids.push(timeline);
    return kids;
  }

  function renderNotes(s) {
    const q = query.trim().toLowerCase();
    const list = L.list(s, notesBox).filter(n => !q || `${n.title || ''} ${n.body || ''}`.toLowerCase().includes(q));
    return [
      h('div.section-head', {},
        h('h1', { style: 'font-size:26px;' }, 'Notes'),
        h('button.pill-btn.solid', { onclick: () => openNoteSheet(null) }, '+ Nouvelle note')
      ),
      h('div.chips-bar', {},
        ...[['notes', 'Actives'], ['notes_arch', 'Archive'], ['notes_trash', 'Corbeille']].map(([k, lbl]) =>
          h('button.chip-filter' + (notesBox === k ? '.on' : ''), { onclick: () => { notesBox = k; render(); } }, lbl)
        )
      ),
      h('input', { value: query, placeholder: 'Rechercher…', oninput: e => { query = e.target.value; render(); } }),
      h('div.notes-masonry', {}, list.map(n => h('button.note-card', { onclick: () => openNoteSheet(n) },
        h('strong', {}, n.title || '(Sans titre)'),
        h('div.next-line', {}, (n.body || '').slice(0, 180))
      )))
    ];
  }

  function renderWhy(s) {
    const input = h('textarea', { rows: 3, placeholder: 'Pourquoi tu te lèves le matin' });
    const texts = L.list(s, 'why').filter(w => w.type === 'txt');
    return [
      h('h1', { style: 'font-size:26px;' }, 'Pourquoi'),
      ...texts.map(w => h('div.life-card', {}, h('div', {}, w.text))),
      input,
      h('div.chips-bar', {},
        h('button.pill-btn.solid', { onclick: () => { if (input.value.trim()) act({ type: 'addWhy', text: input.value.trim() }); } }, 'Ajouter'),
        h('button.pill-btn', { onclick: logout }, 'Se déconnecter')
      )
    ];
  }

  function render() {
    if (!engine) return;
    const s = state();
    const viewKids = tab === 'home' ? renderHome(s) : tab === 'plan' ? renderPlan(s) : tab === 'notes' ? renderNotes(s) : renderWhy(s);
    const dock = h('div.dock-wrap', {},
      h('div.dock-bar', {},
        ...[['home', 'Accueil'], ['plan', 'PlanCal'], ['notes', 'Notes'], ['why', 'Streak']].map(([k, lbl]) =>
          h('button.dock-btn' + (tab === k ? '.on' : ''), { onclick: () => { tab = k; render(); } }, lbl)
        )
      ),
      h('button.fab-plus', { title: 'Ajout rapide', onclick: openQuickAddMenu }, '+')
    );
    root.replaceChildren(h('div.shell', {}, ...viewKids), dock);
    if (tab === 'plan') {
      const tl = document.getElementById('tl-scroll');
      if (tl && !tl.dataset.scrolled) {
        tl.dataset.scrolled = '1';
        tl.scrollTop = Math.max(0, (new Date().getHours() - 1) * 54);
      }
    }
  }

  const store = {
    get: k => { try { return JSON.parse(localStorage.getItem(k)); } catch { return null; } },
    set: (k, v) => { try { localStorage.setItem(k, JSON.stringify(v)); } catch {} }
  };
  const backend = {
    async stamp() { const { data, error } = await sb.from('user_state').select('updated_at').eq('user_id', user.id).maybeSingle(); if (error) throw error; return data?.updated_at; },
    async read() { const { data, error } = await sb.from('user_state').select('data,updated_at').eq('user_id', user.id).maybeSingle(); if (error) throw error; return data; },
    async write(data, expected) {
      const q = expected
        ? sb.from('user_state').update({ data }).eq('user_id', user.id).eq('updated_at', expected)
        : sb.from('user_state').insert({ user_id: user.id, data });
      const { data: rows, error } = await q.select('updated_at');
      if (error) throw error;
      return rows.length ? rows[0].updated_at : null;
    }
  };

  function teardown() {
    clearInterval(syncTimer); clearInterval(clockTimer);
    if (channel) { try { sb.removeChannel(channel); } catch {} channel = null; }
  }

  function start(u) {
    if (engine) return;
    user = u;
    store.set('lifeos_user', { id: u.id });
    const key = 'lifeos_v2_' + u.id;
    engine = L.createSync({ backend, load: () => store.get(key), save: v => store.set(key, v), onChange: render, onStatus: paintStatus });
    render();
    engine.sync();
    channel = sb.channel('user_state:' + u.id)
      .on('postgres_changes', { event: '*', schema: 'public', table: 'user_state', filter: `user_id=eq.${u.id}` }, () => engine.sync())
      .subscribe();
    syncTimer = setInterval(() => { if (!document.hidden) engine.sync(); }, 10000);
    clockTimer = setInterval(() => { if (!document.hidden && !layer.firstChild) render(); }, 60000);
  }

  async function logout() {
    teardown();
    try { localStorage.removeItem('lifeos_user'); localStorage.removeItem('lifeos_v2_' + user.id); } catch {}
    await sb.auth.signOut();
    location.reload();
  }

  function authScreen() {
    const email = h('input', { type: 'email', placeholder: 'Email' });
    const pass = h('input', { type: 'password', placeholder: 'Mot de passe' });
    const err = h('div.next-line');
    const go = async signup => {
      err.textContent = '';
      const creds = { email: email.value.trim(), password: pass.value };
      const { data, error } = signup ? await sb.auth.signUp(creds) : await sb.auth.signInWithPassword(creds);
      if (error) return (err.textContent = error.message);
      if (!data.session) return (err.textContent = 'Confirme ton email.');
      start(data.session.user);
    };
    root.replaceChildren(h('form.auth', { onsubmit: e => { e.preventDefault(); go(false); } },
      h('div.clock-big', { style: 'font-size:28px;' }, 'LIFEOS'),
      email, pass, err,
      h('button.pill-btn.solid', { type: 'submit' }, 'Se connecter'),
      h('button.pill-btn', { type: 'button', onclick: () => go(true) }, 'Créer un compte')
    ));
  }

  (async () => {
    const { data } = await sb.auth.getSession().catch(() => ({ data: {} }));
    const u = data?.session?.user || (!navigator.onLine ? store.get('lifeos_user') : null);
    u ? start(u) : authScreen();
  })();

  if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => {});
})();
