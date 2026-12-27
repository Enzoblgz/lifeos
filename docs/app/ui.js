/* LifeOS — écran. Les règles sont dans core.js. */
(function () {
  'use strict';
  const L = window.LifeOS;
  const URL_ = 'https://mpivoorbztrqzfbwqlfb.supabase.co';
  const ANON = 'eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Im1waXZvb3JienRycXpmYndxbGZiIiwicm9sZSI6ImFub24iLCJpYXQiOjE3ODM5MzM0NzYsImV4cCI6MjA5OTUwOTQ3Nn0.xV8mzwHgXV6VleCL16lWmw7fissyCZsSu9bLrTUA6hk';
  const sb = window.supabase.createClient(URL_, ANON);
  const root = document.getElementById('root'), layer = document.getElementById('layer');

  let user = null, engine = null, status = 'syncing';
  let channel = null, syncTimer = null, renderTimer = null, lastId = 0;
  let view = 'day', date = L.today(), box = 'notes', query = '', hideDone = false;
  let editor = null; // note ouverte : {note, dirty, timer}
  const nextId = () => (lastId = Math.max(Date.now(), lastId + 1));

  /* h('div.a.b', {onclick}, ...enfants) — tout texte passe par textContent, jamais innerHTML */
  function h(sel, props, ...kids) {
    const [tag, ...cls] = sel.split('.');
    const el = document.createElement(tag || 'div');
    if (cls.length) el.className = cls.join(' ');
    for (const [k, v] of Object.entries(props || {})) {
      if (k.startsWith('on')) el[k] = v; else if (v !== false && v != null) el[k] = v;
    }
    el.append(...kids.flat(Infinity).filter(x => x !== null && x !== false && x !== undefined));
    return el;
  }
  const btn = (text, onclick, cls = '', extra = {}) => h('button' + cls, { type: 'button', onclick, ...extra }, text);
  const label = t => h('div.label', {}, t);
  const state = () => engine.view();
  const act = op => engine.dispatch(op);
  const fmt = (k, o) => L.dateOf(k).toLocaleDateString('fr-FR', o || { weekday: 'long', day: 'numeric', month: 'long' });

  /* ---------- Jour ---------- */
  function upcomingList(s) {
    const t = L.today();
    const items = L.list(s, 'events')
      .filter(e => (e.rec || 'none') === 'none' && e.d > t)
      .sort((a, b) => a.d.localeCompare(b.d) || (a.t ? L.range(a.t)[0] : 1e9) - (b.t ? L.range(b.t)[0] : 1e9))
      .slice(0, 3);
    if (!items.length) return null;
    return h('div.agenda', {}, label('À venir'), items.map(e =>
      h('button.ext.ext-btn', { type: 'button', onclick: () => { date = e.d; render(); } },
        h('span.time', {}, fmt(e.d, { weekday: 'short', day: 'numeric', month: 'short' })),
        h('span', {}, (e.t ? e.t + ' · ' : '') + e.n),
        e.nn ? h('span.tag', {}, 'NN') : h('span.cal', {}, ''))));
  }

  function dayView(s) {
    const isToday = date === L.today(), blocks = L.blocksOn(s, date), done = L.checks(s, date);
    const doneCount = blocks.filter(b => done.has(L.normId(b.id))).length;
    const pct = blocks.length ? Math.round((doneCount / blocks.length) * 100) : 0;
    const shown = hideDone && isToday ? blocks.filter(b => !done.has(L.normId(b.id))) : blocks;
    const now = new Date(), cur = L.current(blocks, now.getHours() * 60 + now.getMinutes());
    const title = !isToday ? fmt(date) : !blocks.length ? 'Journée vide.' : cur.i < 0 ? 'Repos.' : blocks[cur.i].n;
    const kicker = !isToday ? 'Planning' : cur.mode === 'now' && cur.i >= 0 ? 'Maintenant' : cur.mode === 'next' ? 'Prochain bloc' : fmt(date);
    return [
      label(kicker), h('h1', {}, title),
      h('div.head', {},
        h('div.row', {},
          btn('←', () => { date = L.addDays(date, -1); render(); }, '.link', { title: 'Jour précédent' }),
          btn('Aujourd’hui', () => { date = L.today(); render(); }, isToday ? '.link.on' : '.link'),
          btn('→', () => { date = L.addDays(date, 1); render(); }, '.link', { title: 'Jour suivant' }),
          isToday && blocks.length ? label(`${doneCount} / ${blocks.length} · ${pct}%`) : null,
          isToday && doneCount > 0 ? btn(hideDone ? `Voir faits (${doneCount})` : 'Masquer faits', () => { hideDone = !hideDone; render(); }, '.link') : null),
        btn('+ Bloc (B)', () => blockForm(), '.btn')),
      isToday && blocks.length ? h('div.progress', {}, h('div.progress-bar', { style: `width:${pct}%` })) : null,
      blocks.length ? (shown.length ? shown.map(b => {
        const isDone = done.has(L.normId(b.id));
        return h('div.block' + (isDone ? '.done' : ''), {},
          btn(isDone ? '✕' : '', () => act({ type: 'check', date, id: L.normId(b.id), done: !isDone }), '.cb',
            { disabled: !isToday, ariaLabel: 'Cocher ' + b.n }),
          h('span.time', {}, b.t || '—'),
          btn(b.n, () => blockForm(b), '.name'),
          b.nn ? h('span.tag', {}, 'NN') : h('span'));
      }) : btn('Tous les blocs du jour sont cochés — afficher', () => { hideDone = false; render(); }, '.empty.empty-btn'))
        : h('div.empty', {}, 'Aucun bloc ce jour-là.'),
      isToday ? closeButton(s) : null,
      isToday ? upcomingList(s) : null,
      agendaList(s, date)
    ];
  }
  function agendaList(s, k) {
    const ev = L.agenda(s, k);
    return ev.length ? h('div.agenda', {}, label('Agenda'), ev.map(e => h('div.ext', {},
      h('span.time', {}, e.t || 'Journée'), h('span', {}, e.n), h('span.cal', {}, e.cal)))) : null;
  }
  function closeButton(s) {
    const st = L.dayStatus(s), limit = L.cutoff(s);
    const text = { validated: 'Journée validée · Sommeil', late: 'Clôturée trop tard', nonn: 'Aucun NN planifié', incomplete: 'Blocs NN incomplets', ready: 'Close the day' }[st];
    const presets = ['22:00', '22:15', '22:30', '22:45', '23:00'];
    return h('div.close', {},
      h('div.row', { style: 'justify-content:space-between' },
        btn(text, () => {
          const late = new Date().toTimeString().slice(0, 5) > L.cutoff(state());
          const effet = late ? `Il est plus de ${limit} : clore maintenant remet la streak à 0.` : `Limite ${limit} : la streak avance d’un jour.`;
          if (confirm(`Clore la journée ?\n\n${effet} Le téléphone passe en mode sommeil jusqu’à 5 h.`)) act({ type: 'closeDay', at: Date.now() });
        }, '.btn.solid', { disabled: st !== 'ready' }),
        h('span.status-pill' + (st === 'validated' ? '.ok' : st === 'ready' ? '.ready' : ''), {},
          st === 'validated' ? '● Validée' : st === 'late' ? '○ Hors délai' : st === 'ready' ? '● Prête' : '○ En cours')),
      h('div.row.cutoff-row', {},
        label('Limite sommeil'),
        h('div.row.cutoff-chips', {},
          presets.map(p => btn(p, () => act({ type: 'cutoff', value: p }), limit === p ? '.chip-btn.on' : '.chip-btn')),
          h('input', { type: 'time', value: limit, className: 'cutoff-input', onchange: e => e.target.value && act({ type: 'cutoff', value: e.target.value }) }))));
  }

  /* ---------- Semaine ---------- */
  function weekView(s) {
    const start = L.monday(date);
    return [
      label('Semaine du ' + fmt(start, { day: 'numeric', month: 'long' })), h('h1', {}, 'Semaine'),
      h('div.head', {}, h('div.row', {},
        btn('← Précédente', () => { date = L.addDays(date, -7); render(); }, '.link'),
        btn('Cette semaine', () => { date = L.today(); render(); }, '.link'),
        btn('Suivante →', () => { date = L.addDays(date, 7); render(); }, '.link'))),
      h('div.week', {}, [0, 1, 2, 3, 4, 5, 6].map(i => {
        const k = L.addDays(start, i);
        const dayBlocks = L.blocksOn(s, k);
        const dayDone = L.checks(s, k);
        const dayDoneCount = dayBlocks.filter(b => dayDone.has(L.normId(b.id))).length;
        return btn([
          h('div.day-head', {},
            label(fmt(k, { weekday: 'short', day: 'numeric' })),
            dayBlocks.length ? h('span.day-count', {}, `${dayDoneCount}/${dayBlocks.length}`) : null),
          ...dayBlocks.map(b => h('div.chip' + (b.nn ? '.nn' : '') + (dayDone.has(L.normId(b.id)) ? '.done' : ''), {}, h('span', {}, b.t || ''), b.n)),
          ...L.agenda(s, k).map(e => h('div.chip.ext-chip', {}, h('span', {}, e.t || 'Journée'), e.n))].reduce((f, n) => (n && f.append(n), f), document.createDocumentFragment()),
          () => { date = k; view = 'day'; render(); }, k === L.today() ? '.day.today' : '.day');
      }))
    ];
  }

  /* ---------- Formulaire de bloc ---------- */
  function closeLayer() {
    if (editor) flushNote(true);
    editor = null; layer.replaceChildren(); render();
  }
  const sheet = (...kids) => layer.replaceChildren(h('div.sheet', { role: 'dialog' }, h('div', {}, kids)));

  function blockForm(b) {
    const day = date;
    const f = {
      n: h('input', { value: b ? b.n : '', placeholder: 'Nom du bloc', className: 'title' }),
      d: h('input', { type: 'date', value: b && (b.rec || 'none') === 'none' ? b.d : day }),
      t: h('input', { value: b ? b.t || '' : '', placeholder: '18h00 ou 18h00–19h30' }),
      nn: h('input', { type: 'checkbox', checked: !!(b && b.nn) }),
      rec: h('select', {}, [['none', 'Une fois'], ['daily', 'Chaque jour'], ['weekly', 'Chaque semaine'], ['monthly', 'Chaque mois']].map(([v, t]) => h('option', { value: v }, t))),
      ri: h('input', { type: 'number', min: 1, value: b ? b.ri || 1 : 1 }),
      rd: ['L', 'Ma', 'Me', 'J', 'V', 'S', 'D'].map((t, i) => {
        const c = h('input', { type: 'checkbox', value: i, checked: String(b && b.rd || '').split(',').includes(String(i)) });
        return { c, el: h('label', {}, c, t) };
      })
    };
    f.rec.value = b ? b.rec || 'none' : 'none';
    const every = h('label', {}, label('Tous les'), f.ri), days = h('div.row.days', {}, f.rd.map(x => x.el));
    const toggle = () => { every.hidden = f.rec.value === 'none'; days.style.display = f.rec.value === 'weekly' ? '' : 'none'; };
    f.rec.onchange = toggle; toggle();
    const read = () => ({ d: f.d.value, t: f.t.value.trim(), n: f.n.value.trim(), nn: f.nn.checked, rec: f.rec.value,
      ri: Math.max(1, parseInt(f.ri.value, 10) || 1), rd: f.rec.value === 'weekly' ? f.rd.filter(x => x.c.checked).map(x => x.c.value).join(',') : '' });
    const done = () => { layer.replaceChildren(); render(); };
    const recurring = b && (b.rec || 'none') !== 'none';

    function save(all) {
      const v = read();
      if (!v.n || !v.d) return f.n.focus();
      if (!b) act({ type: 'addEvent', ev: { id: nextId(), ...v } });
      else if (!recurring) act({ type: 'editEvent', id: b.id, patch: v });
      else if (all) act({ type: 'editEvent', id: b.id, patch: { ...v, d: b.d } });
      else act({ type: 'editOccurrence', id: b.id, date: day, ev: { id: nextId(), d: day, t: v.t, n: v.n, nn: v.nn, rec: 'none' } });
      done();
    }
    function remove(all) {
      if (!confirm(all && recurring ? 'Supprimer toute la série ?' : 'Supprimer ce bloc ?')) return;
      act(recurring && !all ? { type: 'editOccurrence', id: b.id, date: day } : { type: 'deleteEvent', id: b.id });
      done();
    }
    function postpone() {
      if (b.nn && !confirm(`Bloc non négociable : le reporter remet la streak à ZÉRO (${L.streakNow(state())} → 0). Continuer ?`)) return;
      act({ type: 'postpone', id: b.id, date: day, newId: nextId() });
      done();
    }
    sheet(
      h('div.row', {}, btn('← Retour', done, '.link')),
      label(b ? 'Modifier le bloc' : 'Nouveau bloc'), f.n,
      h('label', {}, label('Date'), f.d), h('label', {}, label('Heure'), f.t),
      h('label.row', {}, f.nn, label('Non négociable')),
      h('label', {}, label('Répétition'), f.rec), every, days,
      h('div.row', {},
        recurring ? [btn('Ce jour seulement', () => save(false), '.btn.solid'), btn('Toute la série', () => save(true), '.btn')]
          : btn('Enregistrer', () => save(), '.btn.solid'),
        b && date === L.today() && !L.checks(state(), day).has(L.normId(b.id)) ? btn('Reporter à demain', postpone, '.btn.quiet') : null),
      b ? h('div.row', {}, btn(recurring ? 'Supprimer ce jour' : 'Supprimer', () => remove(false), '.link'),
        recurring ? btn('Supprimer la série', () => remove(true), '.link') : null) : null
    );
    f.n.focus();
  }

  /* ---------- Notes ---------- */
  function notesPanel(s, big) {
    const search = h('input', { id: 'q', placeholder: 'Rechercher', value: query, oninput: e => { query = e.target.value; fill(); } });
    const cards = h('div.cards');
    function fill() {
      const q = query.trim().toLowerCase();
      const all = L.list(state(), box)
        .filter(n => !q || [n.title, n.body, ...(n.items || []).map(i => i.x)].join('\n').toLowerCase().includes(q))
        .sort((a, b) => ((b.pin ? 1 : 0) - (a.pin ? 1 : 0)) || ((b.del || b.ts || 0) - (a.del || a.ts || 0)));
      cards.replaceChildren(...(all.length ? all.map(n => {
        const its = n.items || [];
        const checked = its.filter(i => i.c).length;
        return btn([
          h('div.card-head', {},
            h('h3', {}, (n.pin ? '▪ ' : '') + (n.title || '(Sans titre)')),
            its.length ? h('span.day-count', {}, `${checked}/${its.length}`) : null),
          h('p', {}, its.length ? its.map(i => (i.c ? '■ ' : '□ ') + i.x).join('\n') : n.body || ''),
          (n.att || []).length ? label(n.att.length + ' pièce(s) jointe(s)') : ''
        ].reduce((f, x) => (x && f.append(x), f), document.createDocumentFragment()), () => openNote(n), '.card');
      }) : [h('div.empty', {}, q ? 'Rien trouvé.' : 'Vide.')]));
    }
    fill();
    return [
      h('div.row', { style: 'justify-content:space-between' },
        big ? h('h1', {}, 'Notes') : btn('Notes ↗', () => { view = 'notes'; render(); }, '.link'),
        btn('+ Note (N)', () => openNote(), '.btn')),
      h('div.row', {}, [['notes', 'Actives'], ['notes_arch', 'Archive'], ['notes_trash', 'Corbeille']]
        .map(([k, t]) => btn(t, () => { box = k; render(); }, box === k ? '.link.on' : '.link'))),
      search, cards
    ];
  }

  function openNote(n) {
    const note = n ? JSON.parse(JSON.stringify(n)) : { id: nextId(), title: '', body: '', items: [], att: [], pin: false };
    editor = { note, dirty: false, isNew: !n };
    drawNote();
  }
  function flushNote(closing) {
    if (!editor || !editor.dirty) return;
    clearTimeout(editor.timer);
    const { id, title, body, items, pin } = editor.note;
    if (editor.isNew && !(title || '').trim() && !(body || '').trim() && !(items || []).some(i => (i.x || '').trim())) return;
    editor.dirty = false; editor.isNew = false;
    act({ type: 'saveNote', note: { id, title, body, items: closing ? (items || []).filter(i => (i.x || '').trim()) : (items || []), pin, ts: Date.now() } });
  }
  function touched() {
    editor.dirty = true;
    clearTimeout(editor.timer);
    editor.timer = setTimeout(() => flushNote(), 500);
  }
  function move(type) {
    if (!editor) return;
    flushNote(true);
    const id = editor.note.id;
    editor = null;
    act({ type, id });
    closeLayer();
  }

  function drawNote() {
    const n = editor.note, found = L.findNote(state(), n.id), where = found ? found.k : 'notes';
    const trashed = where === 'notes_trash';
    const title = h('input.title', { value: n.title || '', placeholder: 'Titre', readOnly: trashed, oninput: e => { n.title = e.target.value; touched(); } });
    const body = h('textarea.body', { value: n.body || '', placeholder: 'Ta note…', readOnly: trashed, oninput: e => { n.body = e.target.value; touched(); } });
    n.items = n.items || [];
    const items = n.items.map((it, i) => h('div.item', {},
      h('input', { type: 'checkbox', checked: it.c, disabled: trashed, onchange: e => { it.c = e.target.checked; touched(); drawNote(); } }),
      h('input', { type: 'text', value: it.x, className: it.c ? 'done' : '', readOnly: trashed, oninput: e => { it.x = e.target.value; touched(); },
        onkeydown: e => { if (e.key === 'Enter') { e.preventDefault(); addItem(i + 1); } } }),
      trashed ? null : btn('×', () => { n.items.splice(i, 1); touched(); drawNote(); }, '.link', { title: 'Retirer la ligne' })));
    function addItem(at) {
      n.items.splice(at, 0, { x: '', c: false }); touched(); drawNote();
      layer.querySelectorAll('.item input[type=text]')[at]?.focus();
    }
    const media = h('div.media');
    for (const a of n.att || []) {
      if (!a.k) { media.append(label('Pièce jointe encore sur le téléphone')); continue; }
      const el = h(a.t === 'vid' ? 'video' : a.t === 'aud' ? 'audio' : 'img', { controls: a.t === 'vid' || a.t === 'aud' });
      media.append(el);
      sb.storage.from('media').createSignedUrl(a.k, 3600).then(({ data }) => { if (data) el.src = data.signedUrl; else el.replaceWith(label('Média indisponible')); });
    }
    sheet(
      h('div.row', { style: 'justify-content:space-between' },
        btn('← Retour (Échap)', closeLayer, '.link'),
        h('div.row', {}, trashed
          ? [btn('Restaurer', () => move('restoreNote'), '.link'),
             btn('Supprimer définitivement', () => confirm('Supprimer définitivement ?') && move('destroyNote'), '.link')]
          : [btn(n.pin ? 'Désépingler' : 'Épingler', () => { n.pin = !n.pin; touched(); drawNote(); }, '.link'),
             btn(where === 'notes_arch' ? 'Désarchiver' : 'Archiver', () => move(where === 'notes_arch' ? 'unarchiveNote' : 'archiveNote'), '.link'),
             btn('Corbeille', () => move('trashNote'), '.link')])),
      title, h('div', {}, items), trashed ? null : h('div', {}, btn('+ Ligne à cocher', () => addItem(n.items.length), '.link')), body, media);
    if (editor.isNew && !n.title && !n.items.length) title.focus();
  }

  /* ---------- Pourquoi + réglages ---------- */
  function whyView(s) {
    const input = h('textarea', { id: 'why', rows: 3, placeholder: 'Pourquoi tu te lèves le matin' });
    const all = L.list(s, 'why'), texts = all.filter(w => w.type === 'txt');
    return [
      h('h1', {}, 'Pourquoi'),
      texts.map(w => h('div.card', {}, h('div', { style: 'white-space:pre-wrap;font-size:17px' }, w.text),
        btn('Retirer', () => confirm('Retirer ce texte ?') && act({ type: 'delWhy', text: w.text }), '.link'))),
      all.length > texts.length ? label(`${all.length - texts.length} image(s) ou vidéo(s) visibles sur le téléphone`) : null,
      input, btn('Ajouter', () => { const t = input.value.trim(); if (t) { input.value = ''; act({ type: 'addWhy', text: t }); } }, '.btn'),
      h('div.head', {}, h('div.row', {}, btn('Se déconnecter', logout, '.link'), btn('Supprimer mon compte', deleteAccount, '.link')))
    ];
  }

  /* ---------- Assemblage ---------- */
  const STATUS = { synced: '● Synchronisé', syncing: '◌ Envoi…', offline: '○ Hors ligne', pending: '○ En attente d’envoi' };
  function paintStatus(st) {
    status = st;
    const el = document.getElementById('sync');
    if (el) el.textContent = STATUS[st];
  }
  function render() {
    if (!engine) return;
    const s = state(), focus = document.activeElement, keep = focus && root.contains(focus) && focus.id ? { id: focus.id, at: focus.selectionStart, v: focus.value } : null;
    const wide = view !== 'day';
    const main = view === 'day' ? dayView(s) : view === 'week' ? weekView(s) : view === 'notes' ? notesPanel(s, true) : whyView(s);
    root.replaceChildren(h('div.app' + (wide ? '.wide' : ''), {},
      h('div.side', {},
        h('div.logo', {}, 'LIFEOS'),
        h('nav', {}, [['day', 'Jour'], ['week', 'Semaine'], ['notes', 'Notes'], ['why', 'Pourquoi']]
          .map(([v, t]) => btn(t, () => { view = v; render(); }, view === v ? '.link.on' : '.link'))),
        h('div.streak', {}, h('b', {}, String(L.streakNow(s))), label('jours de streak')),
        btn(STATUS[status], () => engine.sync(), '.sync', { id: 'sync', title: 'Synchroniser maintenant' })),
      h('main', {}, main),
      wide ? null : h('aside', {}, notesPanel(s, false))));
    if (keep) {
      const el = document.getElementById(keep.id);
      if (el) {
        el.value = keep.v;
        el.focus();
        if (keep.at != null && typeof el.setSelectionRange === 'function') {
          try { el.setSelectionRange(keep.at, keep.at); } catch (e) {}
        }
      }
    }
    // note ouverte, sans frappe en cours : reprendre ce qui vient du téléphone
    const active = document.activeElement;
    if (editor && !editor.dirty && !editor.isNew && (!active || !layer.contains(active))) {
      const f = L.findNote(s, editor.note.id);
      if (f && JSON.stringify(f.note) !== JSON.stringify(editor.note)) { editor.note = JSON.parse(JSON.stringify(f.note)); drawNote(); }
    }
  }

  document.addEventListener('keydown', e => {
    if (e.key === 'Escape' && layer.firstChild) return closeLayer();
    if (!engine || layer.firstChild || e.metaKey || e.ctrlKey || e.altKey || /INPUT|TEXTAREA|SELECT/.test(e.target?.tagName || '')) return;
    const k = e.key.toLowerCase();
    if (k === 'n') { e.preventDefault(); openNote(); }
    else if (k === 'b') { e.preventDefault(); blockForm(); }
    else if (k === 'j') { view = 'day'; render(); }
    else if (k === 's') { view = 'week'; render(); }
    else if (k === '/') { e.preventDefault(); document.getElementById('q')?.focus(); }
  });

  /* ---------- Compte ---------- */
  const store = {
    get: k => { try { return JSON.parse(localStorage.getItem(k)); } catch (e) { return null; } },
    set: (k, v) => { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) { console.warn(e); } }
  };
  const backend = {
    async stamp() {
      const { data, error } = await sb.from('user_state').select('updated_at').eq('user_id', user.id).maybeSingle();
      if (error) throw error;
      return data && data.updated_at;
    },
    async read() {
      const { data, error } = await sb.from('user_state').select('data,updated_at').eq('user_id', user.id).maybeSingle();
      if (error) throw error;
      return data;
    },
    async write(data, expected) {
      // n'écrit que si personne n'a écrit depuis la lecture
      const q = expected
        ? sb.from('user_state').update({ data }).eq('user_id', user.id).eq('updated_at', expected)
        : sb.from('user_state').insert({ user_id: user.id, data });
      const { data: rows, error } = await q.select('updated_at');
      if (error) throw error;
      return rows.length ? rows[0].updated_at : null;
    }
  };

  function teardown() {
    clearInterval(syncTimer); syncTimer = null;
    clearInterval(renderTimer); renderTimer = null;
    if (channel) { try { sb.removeChannel(channel); } catch (e) {} channel = null; }
  }
  function start(u) {
    if (engine) return;
    user = u; store.set('lifeos_user', { id: u.id });
    const key = 'lifeos_v2_' + u.id;
    engine = L.createSync({ backend, load: () => store.get(key), save: v => store.set(key, v), onChange: render, onStatus: paintStatus });
    render(); engine.sync();
    channel = sb.channel('user_state:' + u.id)
      .on('postgres_changes', { event: '*', schema: 'public', table: 'user_state', filter: `user_id=eq.${u.id}` }, () => engine.sync())
      .subscribe(st => { if (st === 'SUBSCRIBED') engine.sync(); });
    // filet de sécurité si le temps réel décroche
    syncTimer = setInterval(() => { if (!document.hidden) engine.sync(); }, 10000);
    renderTimer = setInterval(() => { if (!document.hidden && !layer.firstChild && !/INPUT|TEXTAREA|SELECT/.test(document.activeElement?.tagName || '')) render(); }, 60000);
    for (const ev of ['online', 'focus']) window.addEventListener(ev, () => engine.sync());
    document.addEventListener('visibilitychange', () => { if (document.hidden) flushNote(); else engine.sync(); });
  }
  window.addEventListener('pagehide', () => flushNote());

  async function logout() {
    if (engine.pending() && !confirm('Des modifications ne sont pas encore envoyées. Se déconnecter quand même ?')) return;
    teardown();
    try { localStorage.removeItem('lifeos_user'); localStorage.removeItem('lifeos_v2_' + user.id); } catch (e) {}
    await sb.auth.signOut(); location.reload();
  }
  async function deleteAccount() {
    if (!confirm('Supprimer définitivement ton compte ? Blocs, notes et pièces jointes seront effacés.')) return;
    if (prompt('Pour confirmer, écris SUPPRIMER en majuscules.') !== 'SUPPRIMER') return;
    const { error } = await sb.rpc('delete_own_account');
    if (error) return alert('La suppression a échoué : ' + error.message);
    teardown();
    try { localStorage.clear(); } catch (e) {}
    await sb.auth.signOut(); location.reload();
  }

  function authScreen(reset) {
    const email = h('input', { type: 'email', placeholder: 'Email', autocomplete: 'email' });
    const pass = h('input', { type: 'password', placeholder: reset ? 'Nouveau mot de passe' : 'Mot de passe', autocomplete: reset ? 'new-password' : 'current-password' });
    const err = h('div.err');
    async function go(signup) {
      err.textContent = '';
      if (reset) {
        const { error } = await sb.auth.updateUser({ password: pass.value });
        if (error) return (err.textContent = error.message);
        return location.replace(location.pathname);
      }
      const creds = { email: email.value.trim(), password: pass.value };
      const { data, error } = signup ? await sb.auth.signUp(creds) : await sb.auth.signInWithPassword(creds);
      if (error) return (err.textContent = error.message);
      if (!data.session) return (err.textContent = 'Compte créé : confirme ton email puis connecte-toi.');
      start(data.session.user);
    }
    async function forgot() {
      if (!email.value.trim()) return (err.textContent = 'Écris ton email ci-dessus, puis reclique.');
      const { error } = await sb.auth.resetPasswordForEmail(email.value.trim(), { redirectTo: location.origin + location.pathname });
      err.textContent = error ? error.message : 'Email envoyé.';
    }
    root.replaceChildren(h('form.auth', { onsubmit: e => { e.preventDefault(); go(false); } },
      h('div.logo', {}, 'LIFEOS'), label(reset ? 'Choisis un nouveau mot de passe' : 'Ton système. Partout.'),
      reset ? null : email, pass, err,
      h('button.btn.solid', {}, reset ? 'Enregistrer' : 'Se connecter'),
      reset ? null : btn('Créer un compte', () => go(true), '.btn'),
      reset ? null : btn('Mot de passe oublié', forgot, '.link')));
  }

  let recovering = location.hash.includes('type=recovery');
  sb.auth.onAuthStateChange(ev => { if (ev === 'PASSWORD_RECOVERY') { recovering = true; authScreen(true); } });
  (async () => {
    const { data } = await sb.auth.getSession().catch(() => ({ data: {} }));
    if (recovering) return authScreen(true);
    const u = data && data.session ? data.session.user : (!navigator.onLine ? store.get('lifeos_user') : null);
    u ? start(u) : authScreen(false);
  })();

  if ('serviceWorker' in navigator) navigator.serviceWorker.register('./sw.js').catch(() => {});
})();
