/* LifeOS — règles et synchro. Aucun accès à l'écran ici : ce fichier se teste seul.
   Les règles recopient Store.kt / Schedule.kt du téléphone. Si tu changes l'un, change l'autre. */
(function (root) {
  'use strict';
  const TS = '_ts';
  const pad = n => String(n).padStart(2, '0');
  const keyOf = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
  const dateOf = k => new Date(k + 'T12:00:00');
  const addDays = (k, n) => { const d = dateOf(k); d.setDate(d.getDate() + n); return keyOf(d); };
  const today = (now = Date.now()) => keyOf(new Date(now));
  const clone = o => JSON.parse(JSON.stringify(o));
  const list = (s, k) => { try { return JSON.parse(s[k] || '[]'); } catch (e) { return []; } };
  const put = (s, k, v) => { s[k] = JSON.stringify(v); };

  /* ---------- Calendrier ---------- */
  const monIdx = d => (d.getDay() + 6) % 7;
  const between = (a, b) => Math.round((b - a) / 86400000);
  const monday = k => addDays(k, -monIdx(dateOf(k)));
  // agenda du téléphone (lecture seule, publié par CalPublish.kt)
  const agenda = (s, k) => list(s, 'ext_events').filter(e => e.day === k);

  function occursOn(e, k) {
    if ((e.exd || []).includes(k)) return false;
    if (e.d === k) return true;
    const rec = e.rec || 'none';
    if (rec === 'none' || e.d > k) return false;
    const a = dateOf(e.d), b = dateOf(k);
    const every = Math.max(1, parseInt(e.ri, 10) || 1);
    const picked = String(e.rd || '').split(',').filter(x => x.trim() !== '').map(Number);
    if (rec === 'daily') return between(a, b) % every === 0;
    if (rec === 'weekly') {
      const same = picked.length ? picked.includes(monIdx(b)) : a.getDay() === b.getDay();
      return same && (between(dateOf(monday(e.d)), dateOf(monday(k))) / 7) % every === 0;
    }
    if (rec === 'monthly') {
      const m = (b.getFullYear() - a.getFullYear()) * 12 + b.getMonth() - a.getMonth();
      return a.getDate() === b.getDate() && m % every === 0;
    }
    return false;
  }
  function range(t) {
    const p = String(t || '').replace('-', '–').split('–').map(x => {
      const [h, m] = x.trim().split('h');
      return (parseInt(h, 10) || 0) * 60 + (parseInt(m, 10) || 0);
    });
    return [p[0] || 0, p[1] || 0];
  }
  const blocksOn = (s, k) => list(s, 'events').filter(e => occursOn(e, k))
    .sort((a, b) => (a.t ? range(a.t)[0] : 1e9) - (b.t ? range(b.t)[0] : 1e9));
  const checks = (s, k) => new Set((s['checks-' + k] || []).map(Number));
  function current(blocks, minutes) {
    const hasEnd = b => { const [a, z] = range(b.t); return z > a; };
    let i = blocks.findIndex(b => hasEnd(b) && minutes >= range(b.t)[0] && minutes < range(b.t)[1]);
    if (i >= 0) return { i, mode: 'now' };
    let c = -1;
    blocks.forEach((b, j) => { if (b.t && range(b.t)[0] <= minutes) c = j; });
    if (c >= 0 && !(hasEnd(blocks[c]) && minutes >= range(blocks[c].t)[1])) return { i: c, mode: 'now' };
    i = blocks.findIndex(b => b.t && range(b.t)[0] > minutes);
    return i >= 0 ? { i, mode: 'next' } : { i: -1, mode: 'done' };
  }

  /* ---------- Streak ---------- */
  const cutoff = s => s.sleep_cutoff_time || '23:00';
  /* Comme auditStreak() du téléphone, mais SANS rien écrire : le Mac affiche,
     le téléphone reste seul juge des jours ratés. */
  function streakNow(s, now = Date.now()) {
    let n = s.streak || 0;
    const t = today(now);
    if (s.streak_audit === t || n === 0) return n;
    for (let k = s.streak_audit || addDays(t, -1); k < t; k = addDays(k, 1)) {
      if (s['valid-' + k] !== true) return 0;
    }
    return n;
  }
  function dayStatus(s, now = Date.now()) {
    const k = today(now);
    const nn = blocksOn(s, k).filter(b => b.nn);
    const done = checks(s, k);
    if (s.closed_day_date === k || s['valid-' + k] !== undefined) return s['valid-' + k] ? 'validated' : 'late';
    if (!nn.length) return 'nonn';
    return nn.every(b => done.has(Number(b.id))) ? 'ready' : 'incomplete';
  }
  function onTime(s, at) {
    const d = new Date(at);
    const [h, m] = cutoff(s).split(':').map(Number);
    return d.getHours() * 60 + d.getMinutes() <= h * 60 + m;
  }

  /* ---------- Actions ----------
     Chaque action est rejouable : appliquée deux fois, elle donne le même résultat.
     C'est ce qui permet de la rejouer sur l'état le plus frais, ou après une coupure. */
  const findNote = (s, id) => {
    for (const k of ['notes', 'notes_arch', 'notes_trash']) {
      const l = list(s, k), i = l.findIndex(n => n.id === id);
      if (i >= 0) return { k, l, i, note: l[i] };
    }
    return null;
  };
  function moveNote(s, id, to, patch) {
    const f = findNote(s, id);
    if (!f || f.k === to) return;
    f.l.splice(f.i, 1); put(s, f.k, f.l);
    const n = { ...f.note, ...patch };
    if (to !== 'notes_trash') delete n.del;
    put(s, to, [...list(s, to), n]);
  }
  const dropCheck = (s, k, id) => {
    if (s['checks-' + k]) s['checks-' + k] = s['checks-' + k].filter(v => Number(v) !== id);
  };
  const exclude = (s, id, date) => put(s, 'events', list(s, 'events').map(e =>
    e.id === id ? { ...e, exd: [...new Set([...(e.exd || []), date])] } : e));
  const addEvent = (s, ev) => {
    const l = list(s, 'events');
    if (!l.some(e => e.id === ev.id)) put(s, 'events', [...l, ev]);
  };

  const OPS = {
    check(s, o) {
      const c = checks(s, o.date);
      o.done ? c.add(o.id) : c.delete(o.id);
      s['checks-' + o.date] = [...c].map(String);
    },
    addEvent(s, o) { addEvent(s, o.ev); },
    editEvent(s, o) {
      put(s, 'events', list(s, 'events').map(e => e.id === o.id ? { ...e, ...o.patch } : e));
    },
    deleteEvent(s, o) { put(s, 'events', list(s, 'events').filter(e => e.id !== o.id)); },
    editOccurrence(s, o) {
      exclude(s, o.id, o.date); dropCheck(s, o.date, o.id);
      if (o.ev) addEvent(s, o.ev);
    },
    postpone(s, o) {
      const e = list(s, 'events').find(x => x.id === o.id);
      if (!e || !occursOn(e, o.date)) return;
      const next = addDays(o.date, 1);
      if (e.nn) s.streak = 0;
      if ((e.rec || 'none') === 'none') OPS.editEvent(s, { id: o.id, patch: { d: next } });
      else {
        exclude(s, o.id, o.date);
        addEvent(s, { id: o.newId, d: next, t: e.t, n: e.n, nn: !!e.nn, rec: 'none' });
      }
      dropCheck(s, o.date, o.id);
    },
    closeDay(s, o) {
      if (dayStatus(s, o.at) !== 'ready') return;
      const k = today(o.at), ok = onTime(s, o.at);
      s.streak = ok ? streakNow(s, o.at) + 1 : 0;
      s.streak_audit = k;
      s['valid-' + k] = ok;
      s.closed_day_date = k;
      s.closed_day_time = o.at;
      const u = new Date(o.at);
      if (u.getHours() >= 5) u.setDate(u.getDate() + 1);
      u.setHours(5, 0, 0, 0);
      s.sleep_unlock_time = u.getTime(); // met le téléphone en mode sommeil, comme chez lui
    },
    cutoff(s, o) { s.sleep_cutoff_time = o.value; },
    saveNote(s, o) {
      const f = findNote(s, o.note.id);
      if (f) { f.l[f.i] = { ...f.note, ...o.note }; put(s, f.k, f.l); }
      else put(s, 'notes', [...list(s, 'notes'), { pin: false, att: [], items: [], ...o.note }]);
    },
    archiveNote(s, o) { moveNote(s, o.id, 'notes_arch', { pin: false }); },
    unarchiveNote(s, o) { moveNote(s, o.id, 'notes', { ts: o.at }); },
    trashNote(s, o) { moveNote(s, o.id, 'notes_trash', { del: o.at }); },
    restoreNote(s, o) { moveNote(s, o.id, 'notes', { ts: o.at }); },
    destroyNote(s, o) { put(s, 'notes_trash', list(s, 'notes_trash').filter(n => n.id !== o.id)); },
    addWhy(s, o) {
      const l = list(s, 'why');
      if (!l.some(w => w.type === 'txt' && w.text === o.text)) put(s, 'why', [...l, { type: 'txt', text: o.text }]);
    },
    delWhy(s, o) { put(s, 'why', list(s, 'why').filter(w => !(w.type === 'txt' && w.text === o.text))); }
  };

  /* Applique des actions et horodate uniquement les clés réellement modifiées. */
  function apply(state, ops, stamp = Date.now()) {
    const s = clone(state);
    const before = {};
    for (const k in s) if (k !== TS) before[k] = JSON.stringify(s[k]);
    for (const o of ops) OPS[o.type](s, o);
    s[TS] = s[TS] || {};
    for (const k in s) {
      if (k !== TS && before[k] !== JSON.stringify(s[k])) s[TS][k] = Math.max(stamp, (s[TS][k] || 0) + 1);
    }
    return s;
  }

  /* Fusion clé par clé, la plus récente gagne (même protocole que importState).
     heal = le serveur est en retard sur nous pour au moins une clé : il faut repousser. */
  function merge(local, remote) {
    if (!remote || !remote[TS]) return { state: clone(remote || local), heal: false };
    const s = clone(local), lts = s[TS] || (s[TS] = {}), rts = remote[TS];
    for (const k of new Set([...Object.keys(remote), ...Object.keys(rts)])) {
      if (k === TS) continue;
      if ((rts[k] || 0) > (lts[k] || 0) || !(k in s) && !(k in lts)) {
        if (k in remote) s[k] = clone(remote[k]); else delete s[k];
        lts[k] = rts[k] || 0;
      }
    }
    const heal = Object.keys(lts).some(k => k in s && lts[k] > (rts[k] || 0));
    return { state: s, heal };
  }

  /* ---------- Moteur de synchro ----------
     backend : stamp() -> updated_at | null ; read() -> {data, updated_at} | null ;
               write(data, expectedStamp) -> nouveau stamp, ou null si quelqu'un a écrit entre-temps. */
  function createSync({ backend, load, save, onChange, onStatus }) {
    let { base = {}, queue = [], stamp = null } = load() || {};
    let running = null, again = false;
    const persist = () => save({ base, queue, stamp });
    const view = () => queue.length ? apply(base, queue) : base;

    async function cycle() {
      const remoteStamp = await backend.stamp();
      if (!queue.length && remoteStamp && remoteStamp === stamp) return;
      for (let attempt = 0; attempt < 5; attempt++) {
        const row = await backend.read();
        const m = merge(base, row && row.data);
        base = m.state;
        const sent = queue.slice();
        const next = apply(base, sent);
        const changed = JSON.stringify(next) !== JSON.stringify(base);
        let newStamp = row && row.updated_at;
        if (changed || m.heal) {
          onStatus('syncing');
          newStamp = await backend.write(next, row ? row.updated_at : null);
          if (!newStamp) continue; // le téléphone vient d'écrire : on relit et on rejoue
        }
        base = next; stamp = newStamp; queue = queue.slice(sent.length);
        persist(); onChange();
        return;
      }
      throw new Error('écritures concurrentes, nouvel essai plus tard');
    }
    function sync() {
      if (running) { again = true; return running; }
      running = (async () => {
        try {
          do { again = false; await cycle(); } while (again || queue.length);
          onStatus('synced');
        } catch (e) {
          console.warn('sync', e);
          persist(); onStatus(queue.length ? 'pending' : 'offline');
        } finally { running = null; }
      })();
      return running;
    }
    function dispatch(op) {
      queue.push({ at: Date.now(), ...op });
      persist(); onChange();
      return sync();
    }
    return { view, sync, dispatch, pending: () => queue.length };
  }

  const api = { keyOf, dateOf, addDays, today, monday, list, occursOn, range, agenda, blocksOn, checks, current,
    cutoff, streakNow, dayStatus, findNote, apply, merge, createSync };
  if (typeof module !== 'undefined') module.exports = api; else root.LifeOS = api;
})(this);
