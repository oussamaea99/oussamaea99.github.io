// قلبين — a private two-person chat. Messages are encrypted on the phone with a key made from the
// shared secret code, so the database only ever stores scrambled text.
import { FIREBASE_CONFIG, PUSH_URL, VAPID_PUBLIC } from './config.js';

const FB = 'https://www.gstatic.com/firebasejs/10.12.2/';
const $ = id => document.getElementById(id);
const enc = new TextEncoder(), dec = new TextDecoder();
const show = id => document.querySelectorAll('.page').forEach(p => p.classList.toggle('on', p.id === id));

let fs, auth, db, uid, rid, key, roomRef, room = {}, msgs = [];
// Phones' clocks can be wrong (an hour off is common). Every shared time uses the server's clock:
// we measure how far this phone is off and correct for it, so messages from both phones line up.
let clockOff = +localStorage.clockOff || 0;
const srvNow = () => Date.now() + clockOff;
let lastNotified = srvNow();

// Updates arrive by themselves: the app checks for a new version whenever it comes back on screen
// (and every minute). On the calculator it switches at once; inside the chat it waits until you
// leave the chat, then the next opening already has the new version.
let updateReady = false;
if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('sw.js').then(reg => {
    const check = () => reg.update().catch(() => {});
    document.addEventListener('visibilitychange', () => { if (!document.hidden) check(); });
    setInterval(check, 60000);
  }).catch(() => {});
  const had = !!navigator.serviceWorker.controller;
  navigator.serviceWorker.addEventListener('controllerchange', () => {
    if (!had) return;
    if (!roomRef) location.reload(); else updateReady = true;
  });
  document.addEventListener('visibilitychange', () => { if (document.hidden && updateReady) location.reload(); });
}

// ---------------- encryption ----------------
const b64 = u8 => { let s = ''; for (let i = 0; i < u8.length; i += 0x8000) s += String.fromCharCode(...u8.subarray(i, i + 0x8000)); return btoa(s); };
const unb64 = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
async function sha(s) {
  const h = await crypto.subtle.digest('SHA-256', enc.encode(s));
  return [...new Uint8Array(h)].map(b => b.toString(16).padStart(2, '0')).join('');
}
async function makeKey(code, room) {
  const base = await crypto.subtle.importKey('raw', enc.encode(code), 'PBKDF2', false, ['deriveKey']);
  return crypto.subtle.deriveKey({ name: 'PBKDF2', salt: enc.encode('qalbayn:' + room), iterations: 200000, hash: 'SHA-256' },
    base, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
}
async function seal(obj) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, enc.encode(JSON.stringify(obj)));
  return { iv: b64(iv), ct: b64(new Uint8Array(ct)) };
}
async function unseal(box) {
  try {
    const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: unb64(box.iv) }, key, unb64(box.ct));
    return JSON.parse(dec.decode(pt));
  } catch (e) { return { text: '🔒 ما قدرتش نفتح هاد الرسالة' }; }
}

// ---------------- start ----------------
// The app opens as a plain calculator. Typing the shared code (8+ digits) and "=" opens the chat;
// holding "=" on a new code creates the room. Nothing about the code is kept on the phone.
localStorage.removeItem('code');
let ready;
async function boot() {
  if (!FIREBASE_CONFIG) return;
  const [{ initializeApp }, A, F] = await Promise.all([
    import(FB + 'firebase-app.js'), import(FB + 'firebase-auth.js'), import(FB + 'firebase-firestore.js')
  ]);
  fs = F;
  const app = initializeApp(FIREBASE_CONFIG);
  auth = A.getAuth(app);
  try { db = F.initializeFirestore(app, { localCache: F.persistentLocalCache() }); } catch (e) { db = F.getFirestore(app); }
  await new Promise(res => A.onAuthStateChanged(auth, u => {
    if (!u) { A.signInAnonymously(auth).catch(() => {}); return; }
    uid = u.uid; res();
  }));
}

async function enter(code, create) {
  await ready;
  if (!uid) return false;
  const F = fs, r = await sha('room:' + code), ref = F.doc(db, 'rooms', r);
  let snap;
  try { snap = await F.getDoc(ref); } catch (e) { return false; }
  const name = localStorage.name || '';
  if (!snap.exists()) {
    if (!create) return false;
    // a wrong digit + holding "=" would quietly open a brand-new empty chat: ask first
    if (!confirm('ما كاين حتى شات بهاد الرقم.\nواش بغيتي تخلق شات جديد خاوي؟\n\n(إلا كنتي باغي تدخل للشات ديالكم، راه غلطتي فشي رقم)')) return false;
    await F.setDoc(ref, { members: [uid], names: { [uid]: name }, created: srvNow() });
  } else {
    const d = snap.data();
    if (!d.members.includes(uid)) {
      if (d.members.length >= 2) return false;
      await F.updateDoc(ref, { members: [...d.members, uid], ['names.' + uid]: name });
    }
  }
  rid = r; roomRef = ref; key = await makeKey(code, rid);
  show('chat');
  await syncClock();
  listen();
  subscribePush();
  if (!name) setTimeout(() => $('menuBtn').click(), 600);
  return true;
}

async function syncClock() {
  try {
    const ref = fs.doc(roomRef, 'clock', uid), t0 = Date.now();
    await fs.setDoc(ref, { s: fs.serverTimestamp() });
    const t1 = Date.now(), snap = await fs.getDocFromServer(ref);
    const s = snap.data()?.s?.toMillis?.();
    if (s) { clockOff = Math.round(s - (t0 + t1) / 2); localStorage.clockOff = clockOff; lastNotified = srvNow(); }
  } catch (e) { /* offline: keep the last known correction */ }
}
// Messages this phone sent before the correction existed carry its wrong clock: move them once.
let fixedOld = false;
function fixOldTimes(docs) {
  if (fixedOld || Math.abs(clockOff) < 120000) return;
  fixedOld = true;
  const since = srvNow() - 30 * 86400000;
  for (const d of docs) if (d.from === uid && !d.tf && d.t > since)
    fs.updateDoc(fs.doc(roomRef, 'msgs', d.id), { t: d.t + clockOff, tf: true }).catch(() => {});
}

// ---------------- calculator ----------------
let expr = '', justDone = false;
const sym = { '/': '÷', '*': '×', '-': '−' };
function calcShow(out) {
  $('cExpr').textContent = expr.replace(/[\/*-]/g, c => sym[c]);
  $('cOut').textContent = out ?? (expr.match(/[\d.]+%?$/)?.[0] || (expr ? '' : '0')) ?? '0';
}
function evaluate(e) {
  if (!/^[\d+\-*/.%]+$/.test(e)) return 'خطأ';
  try {
    const v = Function('"use strict";return (' + e.replace(/(\d+(?:\.\d+)?)%/g, '($1/100)') + ')')();
    return Number.isFinite(v) ? String(+v.toPrecision(12)) : 'خطأ';
  } catch { return 'خطأ'; }
}
async function equals(create) {
  const e = expr;
  if (/^\d{8,}$/.test(e) && await enter(e, create).catch(() => false)) { expr = ''; calcShow('0'); return; }
  const v = evaluate(e || '0');
  expr = v === 'خطأ' ? '' : v; justDone = true;
  $('cExpr').textContent = e.replace(/[\/*-]/g, c => sym[c]) + ' =';
  $('cOut').textContent = v;
}
function press(k) {
  if (k === 'C') { expr = ''; return calcShow(); }
  if (k === 'back') { expr = expr.slice(0, -1); return calcShow(); }
  if (k === '=') return equals(false);
  if (justDone && /[\d.]/.test(k)) expr = '';
  justDone = false;
  if (/[+\-*/%]/.test(k) && /[+\-*/.]$/.test(expr)) expr = expr.slice(0, -1);
  if (/[+\-*/]/.test(k) && !expr) return;
  if (expr.length < 40) expr += k;
  calcShow();
}
let holdT, held;
document.querySelectorAll('.c-keys button').forEach(b => {
  const k = b.dataset.k;
  if (k !== '=') { b.onclick = () => press(k); return; }
  b.addEventListener('pointerdown', () => { held = false; holdT = setTimeout(() => { held = true; navigator.vibrate?.(30); equals(true); }, 900); });
  b.addEventListener('pointerup', () => { clearTimeout(holdT); if (!held) press('='); });
  b.addEventListener('pointerleave', () => clearTimeout(holdT));
  b.addEventListener('contextmenu', e => e.preventDefault());
});

// back to the calculator after a minute away
let hiddenAt = 0;
document.addEventListener('visibilitychange', () => {
  if (document.hidden) hiddenAt = Date.now();
  else if (roomRef && Date.now() - hiddenAt > 60000) location.reload();
});

// ---------------- live updates ----------------
let unsubRoom, unsubMsgs;
function listen() {
  const F = fs;
  unsubRoom?.(); unsubMsgs?.();
  unsubRoom = F.onSnapshot(roomRef, s => { room = s.data() || {}; header(); renderTicks(); });
  // shared profile picture, encrypted like everything else
  F.onSnapshot(F.doc(roomRef, 'meta', 'avatar'), async s => {
    const v = s.exists() ? await unseal(s.data().box) : null, a = $('avatar');
    a.textContent = '';
    if (v?.data) { const i = new Image(); i.src = v.data; a.appendChild(i); a.onclick = () => { $('viewImg').src = v.data; $('viewer').classList.add('on'); }; }
    else { a.textContent = '💗'; a.onclick = null; }
  });
  const q = F.query(F.collection(roomRef, 'msgs'), F.orderBy('t'), F.limitToLast(400));
  // A message's encrypted box never changes, so each one is decrypted once and remembered; only new
  // ones are decrypted, all at the same time. A newer update always wins over a slower older one.
  let seq = 0;
  $('list').innerHTML = '<div class="day">⏳ كنجيب الميساجات…</div>';
  unsubMsgs = F.onSnapshot(q, { includeMetadataChanges: true }, async s => {
    // the phone's saved copy can be empty for a moment: wait for the server before showing "nothing"
    if (s.empty && s.metadata?.fromCache) return;
    const my = ++seq;
    // order and show by the time the server received each message (st); a message still on its way
    // gets the server's estimate. Old messages without st keep their phone time.
    const docs = s.docs.map(d => { const v = d.data({ serverTimestamps: 'estimate' }); return { id: d.id, ...v, at: v.st?.toMillis?.() ?? v.t }; })
      .sort((a, b) => a.at - b.at);
    if (!s.metadata?.fromCache) fixOldTimes(docs);
    await Promise.all(docs.filter(d => !plain.has(d.id)).map(async d => plain.set(d.id, await unseal(d.box))));
    if (my !== seq) return;
    const out = docs.map(d => ({ id: d.id, from: d.from, t: d.at, react: d.react || {}, ...plain.get(d.id) }));
    const fresh = out.filter(m => m.from !== uid && m.t > lastNotified);
    msgs = out;
    render();
    if (fresh.length) {
      lastNotified = Math.max(...fresh.map(m => m.t));
      if (fresh.some(m => m.kind === 'heart')) hearts();
      if (document.hidden) notify(fresh[fresh.length - 1]);
    }
    markRead();
  });
  clearInterval(pingTimer); pingTimer = setInterval(ping, 30000); ping();
}
const plain = new Map();
let pingTimer;

const other = () => (room.members || []).find(m => m !== uid);
const otherName = () => room.names?.[other()] || 'حبيبي';

function header() {
  $('otherName').textContent = other() ? otherName() : 'كنتسناو الطرف الآخر…';
  const o = other(), seen = room.seen?.[o] || 0, typing = room.typing?.[o] || 0;
  $('typing').classList.toggle('on', srvNow() - typing < 6000);
  $('status').textContent = !o ? 'صيفط ليها الرابط والرمز' : srvNow() - typing < 6000 ? 'كتكتب…'
    : srvNow() - seen < 70000 ? 'متصل(ة) دابا' : seen ? 'آخر ظهور ' + when(seen) : '';
  const start = room.start;
  if (start) {
    const days = Math.round((Date.parse(dayKey(srvNow())) - Date.parse(start)) / 86400000);
    $('days').textContent = `💕 ${days} يوم مع بعض`;
  } else $('days').textContent = '';
}
setInterval(() => roomRef && header(), 5000);

// All times are shown in Morocco time, whatever time zone or clock each phone has. Morocco went
// back to GMT (UTC+0) for good on 20 Sept 2026; many phones still carry the old +1 rule, so we do
// not trust the phone's time-zone data and compute Morocco time ourselves.
const GMT_SINCE = Date.UTC(2026, 8, 20, 2, 0);
const ma = t => new Date(t + (t >= GMT_SINCE ? 0 : 3600000));
const TZ = 'UTC';
const hm = t => ma(t).toLocaleTimeString('ar-MA', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23', timeZone: TZ });
const dayKey = t => ma(t).toISOString().slice(0, 10);  // 2026-12-09
function when(t) {
  const now = srvNow(), k = dayKey(t), h = hm(t);
  if (k === dayKey(now)) return 'اليوم ' + h;
  if (k === dayKey(now - 86400000)) return 'البارح ' + h;
  return ma(t).toLocaleDateString('ar-MA', { day: 'numeric', month: 'long', timeZone: TZ }) + ' ' + h;
}

function ping() { if (!document.hidden && roomRef) fs.updateDoc(roomRef, { ['seen.' + uid]: srvNow(), ['away.' + uid]: false }).catch(() => {}); }
document.addEventListener('visibilitychange', () => {
  if (!document.hidden) { ping(); markRead(); }
  else if (roomRef) fs.updateDoc(roomRef, { ['away.' + uid]: true }).catch(() => {});
});
addEventListener('pagehide', () => { if (roomRef) fs.updateDoc(roomRef, { ['away.' + uid]: true }).catch(() => {}); });

let readTimer;
function markRead() {
  if (document.hidden || !msgs.length) return;
  const last = Math.max(0, ...msgs.filter(m => m.from !== uid).map(m => m.t));
  if (last > (room.read?.[uid] || 0)) {
    clearTimeout(readTimer);
    readTimer = setTimeout(() => fs.updateDoc(roomRef, { ['read.' + uid]: last }).catch(() => {}), 400);
  }
}

// ---------------- showing messages ----------------
let bubbles = new Map();
function render() {
  const list = $('list');
  const atBottom = list.scrollHeight - list.scrollTop - list.clientHeight < 120;
  // reuse bubbles that did not change, so photos and voice notes are not rebuilt every time
  const frag = document.createDocumentFragment(), keep = new Map();
  let lastDay = '', prev = null;
  for (const m of msgs) {
    const day = dayKey(m.t);
    const cont = prev && prev.from === m.from && day === lastDay && m.t - prev.t < 5 * 60000;
    prev = m;
    if (day !== lastDay) {
      lastDay = day;
      const d = document.createElement('div'); d.className = 'day';
      d.textContent = when(m.t).replace(/ \S+$/, '');
      frag.appendChild(d);
    }
    const sig = m.id + JSON.stringify(m.react);
    let el = bubbles.get(sig);
    if (!el) el = bubble(m);
    el.classList.toggle('cont', !!cont);
    keep.set(sig, el);
    frag.appendChild(el);
  }
  bubbles = keep;
  list.replaceChildren(frag);
  if (!msgs.length) list.innerHTML = '<div class="day">مازال ما كاين حتى ميساج. كتب أول واحد 💌</div>';
  renderTicks();
  if (atBottom || msgs.length && msgs[msgs.length - 1].from === uid) list.scrollTop = list.scrollHeight;
}

function bubble(m) {
  const el = document.createElement('div');
  el.className = 'm new ' + (m.from === uid ? 'me' : 'them') + (m.kind === 'heart' ? ' heart' : m.kind === 'sticker' ? ' sticker' : m.kind === 'img' ? ' photo' : '');
  el.addEventListener('animationend', () => el.classList.remove('new'), { once: true });
  el.dataset.id = m.id; el.dataset.t = m.t;
  if (m.kind === 'img') {
    const img = new Image(); img.src = m.data; img.onclick = () => { if (pressed) return; $('viewImg').src = m.data; $('viewer').classList.add('on'); };
    img.onload = () => { const l = $('list'); if (l.scrollHeight - l.scrollTop - l.clientHeight < 400) l.scrollTop = l.scrollHeight; };
    el.appendChild(img);
  } else if (m.kind === 'voice') {
    el.appendChild(voice(m.data, m.dur));
  } else if (m.kind === 'sticker') {
    el.appendChild(stickerArt(m));
    if (m.data) setTimeout(() => { const l = $('list'); if (l.scrollHeight - l.scrollTop - l.clientHeight < 400) l.scrollTop = l.scrollHeight; }, 50);
  } else if (m.kind === 'heart') {
    el.textContent = '💗';
  } else el.appendChild(document.createTextNode(m.text || ''));
  if (m.reply) {
    const q = document.createElement('div'); q.className = 'quote';
    const b = document.createElement('b'); b.textContent = m.reply.from === uid ? 'أنت' : otherName();
    q.append(b, document.createTextNode(m.reply.p || ''));
    q.onclick = e => { e.stopPropagation(); jump(m.reply.id); };
    el.prepend(q);
  }
  if (m.kind !== 'heart') {
    const meta = document.createElement('div'); meta.className = 'meta';
    meta.innerHTML = `<span>${hm(m.t)}</span>`
      + (m.from === uid ? '<span class="tick">✓</span>' : '');
    el.appendChild(meta);
  }
  const r = Object.values(m.react || {}).filter(Boolean);
  if (r.length) { el.classList.add('has-react'); const s = document.createElement('span'); s.className = 'react'; s.textContent = r.join(''); el.appendChild(s); }
  // double tap: ❤️ on the message
  let lastTap = 0;
  el.addEventListener('click', () => {
    if (pressed) return;
    const now = Date.now();
    if (now - lastTap < 320) toggleReact(m);
    lastTap = now;
  });
  gestures(el, m);
  return el;
}

// ---------------- reply, long-press menu, delete ----------------
let replyTo = null, pressed = false, actMsg = null;
const preview = m => m.kind === 'img' ? '📷 صورة' : m.kind === 'voice' ? '🎙 رسالة صوتية' : m.kind === 'sticker' ? (m.e ? m.e + ' ' + (m.l || '') : '🎨 ستيكر')
  : m.kind === 'heart' ? '💗' : (m.text || '').slice(0, 90);
function setReply(m) {
  replyTo = m ? { id: m.id, from: m.from, p: preview(m) } : null;
  $('replyBar').classList.toggle('on', !!m);
  if (m) { $('rbWho').textContent = m.from === uid ? 'أنت' : otherName(); $('rbText').textContent = preview(m); msg.focus(); }
}
$('rbX').onclick = () => setReply(null);
// swipe right on a message to answer it; hold it for the menu
function gestures(el, m) {
  let x0, y0, dx = 0, dragging = false, holdT;
  el.addEventListener('pointerdown', e => {
    x0 = e.clientX; y0 = e.clientY; dx = 0; dragging = false; pressed = false;
    holdT = setTimeout(() => { pressed = true; navigator.vibrate?.(25); openAct(m); }, 520);
  });
  el.addEventListener('pointermove', e => {
    if (x0 == null) return;
    const ddx = e.clientX - x0, ddy = e.clientY - y0;
    if (Math.abs(ddx) > 8 || Math.abs(ddy) > 8) clearTimeout(holdT);
    if (!dragging && ddx > 12 && Math.abs(ddx) > Math.abs(ddy) * 1.5) { dragging = true; el.classList.add('swiping'); el.setPointerCapture?.(e.pointerId); }
    if (dragging) { dx = Math.max(0, Math.min(ddx, 80)); el.style.transform = `translateX(${dx}px)`; }
  });
  const end = () => {
    clearTimeout(holdT);
    if (dragging) {
      el.classList.remove('swiping'); el.classList.add('back'); el.style.transform = '';
      setTimeout(() => el.classList.remove('back'), 220);
      if (dx > 55) { navigator.vibrate?.(15); setReply(m); }
    }
    x0 = null; dragging = false;
    setTimeout(() => { pressed = false; }, 50);
  };
  el.addEventListener('pointerup', end); el.addEventListener('pointercancel', end);
  el.addEventListener('contextmenu', e => e.preventDefault());
}
function openAct(m) {
  actMsg = m;
  $('act').querySelector('[data-a="copy"]').style.display = m.kind === 'text' || !m.kind ? '' : 'none';
  $('act').querySelector('[data-a="del"]').style.display = m.from === uid ? '' : 'none';
  $('actReact').querySelectorAll('button').forEach(b => b.classList.toggle('on', m.react?.[uid] === b.dataset.r));
  $('act').classList.add('on');
}
$('act').onclick = async e => {
  const btn = e.target.closest('button'), a = btn?.dataset.a, m = actMsg;
  if (btn?.dataset.r && m) { $('act').classList.remove('on'); return toggleReact(m, btn.dataset.r); }
  $('act').classList.remove('on');
  if (!a || !m) return;
  if (a === 'reply') setReply(m);
  if (a === 'copy') navigator.clipboard?.writeText(m.text || '').catch(() => {});
  if (a === 'del' && confirm('نمسح هاد الميساج عند بجوج؟')) {
    await fs.deleteDoc(fs.doc(roomRef, 'msgs', m.id)).catch(err => alert('ما تمسحش: ' + err.code));
    plain.delete(m.id);
  }
};
function jump(id) {
  const el = document.querySelector(`#list .m[data-id="${id}"]`);
  if (!el) return alert('هاد الميساج قديم بزاف ولا تمسح');
  el.scrollIntoView({ block: 'center', behavior: 'smooth' });
  el.classList.remove('flash'); void el.offsetWidth; el.classList.add('flash');
}

// ---------------- search ----------------
let hits = [], hitI = -1;
$('searchBtn').onclick = () => { $('searchBar').classList.add('on'); $('searchIn').focus(); };
$('searchX').onclick = () => { $('searchBar').classList.remove('on'); $('searchIn').value = ''; hits = []; $('searchCount').textContent = ''; clearMarks(); };
$('searchIn').oninput = () => {
  const q = $('searchIn').value.trim().toLowerCase();
  hits = q.length < 2 ? [] : msgs.filter(m => (m.text || m.l || '').toLowerCase().includes(q)).map(m => m.id);
  hitI = hits.length - 1;
  showHit();
};
$('searchIn').onkeydown = e => { if (e.key === 'Enter') { e.preventDefault(); $('searchUp').click(); } };
$('searchUp').onclick = () => { if (hits.length) { hitI = (hitI - 1 + hits.length) % hits.length; showHit(); } };
$('searchDown').onclick = () => { if (hits.length) { hitI = (hitI + 1) % hits.length; showHit(); } };
function clearMarks() { document.querySelectorAll('#list mark').forEach(k => k.replaceWith(k.textContent)); }
function showHit() {
  clearMarks();
  const q = $('searchIn').value.trim();
  $('searchCount').textContent = q.length < 2 ? '' : hits.length ? `${hitI + 1}/${hits.length}` : '0';
  if (!hits.length) return;
  const el = document.querySelector(`#list .m[data-id="${hits[hitI]}"]`);
  if (!el) return;
  // highlight the words inside the text of that message
  for (const n of [...el.childNodes]) {
    if (n.nodeType !== 3) continue;
    const i = n.textContent.toLowerCase().indexOf(q.toLowerCase());
    if (i < 0) continue;
    const mk = document.createElement('mark'); const mid = n.splitText(i); mid.splitText(q.length);
    mk.textContent = mid.textContent; mid.replaceWith(mk);
  }
  jump(hits[hitI]);
}

// ---------------- shake to hide ----------------
// A quick shake (3 strong jolts in under a second) jumps straight back to the calculator.
// iPhone asks once for motion access; that question can only come after a tap, so we ask on the
// first tap inside the chat.
const shakeOn = () => localStorage.shake !== 'off';
function lockNow() {
  if (!roomRef) return;
  $('list').innerHTML = ''; show('calc');
  location.reload();
}
let jolts = [], lastSign = 0;
addEventListener('devicemotion', e => {
  if (!shakeOn() || !roomRef) return;
  const a = e.acceleration;
  let x = a?.x, y = a?.y, z = a?.z;
  if (x == null) { const g = e.accelerationIncludingGravity; if (!g) return; x = g.x; y = g.y; z = (g.z || 0) - 9.8; }
  const big = Math.max(Math.abs(x || 0), Math.abs(y || 0), Math.abs(z || 0));
  if (big < 15) return;
  const axis = [x, y, z].reduce((m, v) => Math.abs(v || 0) > Math.abs(m) ? v : m, 0), sign = Math.sign(axis);
  if (sign === lastSign) return;  // count changes of direction, not one long push
  lastSign = sign;
  const now = Date.now();
  jolts = jolts.filter(t => now - t < 900); jolts.push(now);
  if (jolts.length >= 3) { jolts = []; navigator.vibrate?.(40); lockNow(); }
});
let motionAsked = false;
function askMotion() {
  if (motionAsked || !shakeOn()) return;
  motionAsked = true;
  if (typeof DeviceMotionEvent?.requestPermission === 'function') DeviceMotionEvent.requestPermission().catch(() => {});
}
$('chat').addEventListener('pointerdown', askMotion);
function shakeLabel() { $('shakeBtn').textContent = '📳 هز التيليفون = قفل: ' + (shakeOn() ? 'مشعول' : 'مطفي'); }
$('shakeBtn').onclick = () => { localStorage.shake = shakeOn() ? 'off' : 'on'; motionAsked = false; askMotion(); shakeLabel(); };
shakeLabel();

// ---------------- theme ----------------
const THEMES = { auto: 'تلقائي', light: 'فاتح', dark: 'غامق' };
const darkMQ = matchMedia('(prefers-color-scheme: dark)');
function applyTheme() {
  const t = localStorage.theme || 'auto';
  document.body.classList.toggle('dark', t === 'dark' || (t === 'auto' && darkMQ.matches));
  $('themeBtn').textContent = '🌓 الثيم: ' + THEMES[t];
}
darkMQ.addEventListener?.('change', applyTheme);
$('themeBtn').onclick = () => {
  const order = ['auto', 'light', 'dark'];
  localStorage.theme = order[(order.indexOf(localStorage.theme || 'auto') + 1) % 3];
  applyTheme();
};
applyTheme();

function renderTicks() {
  const theirRead = room.read?.[other()] || 0;
  document.querySelectorAll('.m.me .tick').forEach(t => {
    const read = +t.closest('.m').dataset.t <= theirRead;
    t.textContent = read ? '✓✓' : '✓'; t.classList.toggle('read', read);
  });
}

// one reaction per person per message; choosing the same one again removes it
function toggleReact(m, e = '❤️') {
  const has = m.react?.[uid];
  fs.updateDoc(fs.doc(roomRef, 'msgs', m.id), { ['react.' + uid]: has === e ? null : e }).catch(() => {});
}

function voice(src, dur) {
  const w = document.createElement('div'); w.className = 'voice';
  const b = document.createElement('button'); b.textContent = '▶';
  const bar = document.createElement('div'); bar.className = 'bar'; const fill = document.createElement('i'); bar.appendChild(fill);
  const t = document.createElement('span'); t.textContent = fmt(dur || 0);
  const a = new Audio(src);
  b.onclick = e => { e.stopPropagation(); if (a.paused) { document.querySelectorAll('audio').forEach(x => x.pause()); a.play().catch(() => alert('ما قدرتش نشغّل هاد الصوت فهاد الجوال')); } else a.pause(); };
  a.onplay = () => b.textContent = '⏸'; a.onpause = a.onended = () => { b.textContent = '▶'; };
  a.ontimeupdate = () => { fill.style.width = (a.currentTime / (a.duration || dur || 1) * 100) + '%'; t.textContent = fmt(a.currentTime); };
  w.append(b, bar, t);
  return w;
}
const fmt = s => Math.floor(s / 60) + ':' + String(Math.floor(s % 60)).padStart(2, '0');

// ---------------- sending ----------------
async function send(obj) {
  const t = srvNow();
  if (replyTo) { obj.reply = replyTo; setReply(null); }
  try { await fs.addDoc(fs.collection(roomRef, 'msgs'), { from: uid, t, st: fs.serverTimestamp(), tf: true, box: await seal(obj) }); }
  catch (e) { return alert('ما تصيفطاتش: ' + (e.code || e.message)); }
  pushOther();
}

// ---------------- push (notifications while the app is closed) ----------------
// Each phone saves its push address in the room (members only). After sending, we ask our small
// Cloudflare relay to wake the other phone. The push carries no text at all.
async function subscribePush() {
  if (!PUSH_URL || !VAPID_PUBLIC || window.Notification?.permission !== 'granted' || !('PushManager' in window)) return false;
  try {
    const reg = await navigator.serviceWorker.ready;
    const sub = await reg.pushManager.getSubscription() || await reg.pushManager.subscribe({
      userVisibleOnly: true, applicationServerKey: Uint8Array.from(atob(VAPID_PUBLIC.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0))
    });
    await fs.setDoc(fs.doc(roomRef, 'push', uid), { endpoint: sub.endpoint, t: srvNow() });
    return true;
  } catch (e) { console.warn('push', e); return false; }
}
let pushTimer = 0;
async function pushOther() {
  const o = other();
  if (!PUSH_URL || !o) return;
  // she has the chat open right now: no need to buzz her phone
  if (room.away?.[o] === false && srvNow() - (room.seen?.[o] || 0) < 70000) return;
  if (Date.now() - pushTimer < 3000) return;  // one buzz for a burst of messages
  pushTimer = Date.now();
  try {
    const d = await fs.getDoc(fs.doc(roomRef, 'push', o));
    if (!d.exists()) return;
    const r = await fetch(PUSH_URL, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ endpoint: d.data().endpoint }) });
    const code = await r.text();
    if (code === '404' || code === '410') fs.deleteDoc(d.ref).catch(() => {});
  } catch (e) { console.warn('push', e); }
}

const msg = $('msg');
msg.addEventListener('input', () => {
  msg.style.height = 'auto'; msg.style.height = Math.min(msg.scrollHeight, 120) + 'px';
  $('sendBtn').textContent = msg.value.trim() ? '➤' : '🎙';
  typingPing();
});
let lastTyping = 0;
function typingPing() {
  if (srvNow() - lastTyping < 3000) return;
  lastTyping = srvNow();
  fs.updateDoc(roomRef, { ['typing.' + uid]: lastTyping }).catch(() => {});
}
$('sendBtn').onclick = () => {
  const text = msg.value.trim();
  if (!text) return startRec();
  msg.value = ''; msg.dispatchEvent(new Event('input')); msg.focus();
  fs.updateDoc(roomRef, { ['typing.' + uid]: 0 }).catch(() => {});
  lastTyping = 0;
  send({ kind: 'text', text });
};
msg.addEventListener('keydown', e => { if (e.key === 'Enter' && !e.shiftKey && matchMedia('(pointer:fine)').matches) { e.preventDefault(); $('sendBtn').click(); } });

$('missBtn').onclick = () => { hearts(); send({ kind: 'heart' }); };

// ---------------- stickers ----------------
// Built-in ones are big animated emoji with a word; "ديالنا" are your own, made from photos and
// shared between both phones (encrypted like the messages).
const STICKERS = {
  love: [['💗', 'توحشتك', 'beat'], ['🥰', 'كنبغيك', 'wob'], ['😘', 'بوسة', 'beat'], ['🤗', 'عناق', 'wob'], ['💞', 'حياتي', 'spin'],
    ['🫶', 'قلبي', 'beat'], ['😍', 'عجبني', 'wob'], ['💋', 'مواه', 'beat'], ['🌹', 'وردة ليك', 'float'], ['💍', 'ديالي', 'float'],
    ['🥺', 'سمح ليا', 'wob'], ['❤️‍🔥', 'كنموت عليك', 'beat'], ['🧸', 'دبدوب', 'wob'], ['💌', 'رسالة حب', 'float'], ['🫂', 'حضن', 'beat'], ['💘', 'صابني', 'shake']],
  fun: [['😂', 'هههههه', 'shake'], ['🤣', 'موتّيني', 'shake'], ['😜', 'ههه', 'wob'], ['🙈', 'حشمت', 'wob'], ['😤', 'مقلّق', 'shake'],
    ['🙄', 'ياك', 'wob'], ['😴', 'نعسان', 'float'], ['🤔', 'همم', 'wob'], ['😎', 'واعر', 'float'], ['🥳', 'مبروك', 'spin'],
    ['😱', 'واش بصح', 'shake'], ['🤭', 'هيهي', 'wob'], ['😒', 'مالك', 'wob'], ['🤤', 'ممم', 'float'], ['🤯', 'طار ليا', 'shake'], ['👀', 'شفتك', 'wob']],
  day: [['☀️', 'صباح الخير', 'spin'], ['🌙', 'ليلة سعيدة', 'float'], ['☕', 'قهوة؟', 'float'], ['🍕', 'جيعان', 'wob'], ['📞', 'عيّط ليا', 'shake'],
    ['🚗', 'جاي', 'float'], ['🏠', 'وصلت', 'beat'], ['📚', 'كنقرا', 'wob'], ['💼', 'فالخدمة', 'wob'], ['🙏', 'الله يحفظك', 'beat'],
    ['👍', 'واخا', 'beat'], ['✋', 'تسنى', 'shake'], ['🌧️', 'الشتا', 'float'], ['🎁', 'مفاجأة', 'beat'], ['🍰', 'حلوة', 'float'], ['💤', 'غادي ننعس', 'float']]
};
let stkTab = 'love', ours = [], unsubStk;
function stickerArt(s) {
  if (s.data) { const i = new Image(); i.className = 'st-img'; i.src = s.data; i.alt = ''; return i; }
  const d = document.createElement('div'); d.className = 'st';
  const e = document.createElement('div'); e.className = 'e a-' + (s.a || 'beat'); e.textContent = s.e || '💗';
  const l = document.createElement('div'); l.className = 'l'; l.textContent = s.l || '';
  d.append(e); if (s.l) d.append(l);
  return d;
}
function drawStickers() {
  const g = $('stkGrid'); g.innerHTML = '';
  document.querySelectorAll('.stk-tabs button').forEach(b => b.classList.toggle('on', b.dataset.tab === stkTab));
  if (stkTab === 'ours') {
    const add = document.createElement('button'); add.className = 'add'; add.innerHTML = '<b>+</b>من صورة';
    add.onclick = () => $('stkIn').click(); g.appendChild(add);
    for (const s of ours) {
      const b = document.createElement('button'); b.appendChild(stickerArt(s));
      b.onclick = () => send({ kind: 'sticker', data: s.data });
      holdToDelete(b, s);
      g.appendChild(b);
    }
    const h = document.createElement('div'); h.className = 'hint';
    h.textContent = ours.length ? 'كيبانو عندكم بجوج. خلي صبعك على شي واحد باش تمسحو' : 'دير ستيكر من أي صورة، ويبان عندكم بجوج';
    g.appendChild(h);
    return;
  }
  for (const [e, l, a] of STICKERS[stkTab]) {
    const b = document.createElement('button'); b.appendChild(stickerArt({ e, l, a }));
    b.onclick = () => send({ kind: 'sticker', e, l, a });
    g.appendChild(b);
  }
}
function holdToDelete(b, s) {
  let t, held = false;
  b.addEventListener('pointerdown', () => { held = false; t = setTimeout(() => { held = true; if (confirm('نمسح هاد الستيكر؟')) fs.deleteDoc(fs.doc(roomRef, 'stickers', s.id)).catch(() => {}); }, 700); });
  b.addEventListener('pointerup', e => { clearTimeout(t); if (held) e.stopImmediatePropagation(); }, true);
  b.addEventListener('pointerleave', () => clearTimeout(t));
  b.addEventListener('contextmenu', e => e.preventDefault());
  const click = b.onclick; b.onclick = e => { if (!held) click(e); };
}
function listenStickers() {
  if (unsubStk) return;
  const F = fs;
  unsubStk = F.onSnapshot(F.query(F.collection(roomRef, 'stickers'), F.orderBy('t', 'desc')), async snap => {
    const out = [];
    for (const d of snap.docs) { const v = await unseal(d.data().box); if (v.data) out.push({ id: d.id, data: v.data }); }
    ours = out;
    if (stkTab === 'ours' && $('stk').classList.contains('on')) drawStickers();
  });
}
$('stkBtn').onclick = () => {
  const on = $('stk').classList.toggle('on');
  if (on) { msg.blur(); drawStickers(); try { listenStickers(); } catch (e) {} const l = $('list'); l.scrollTop = l.scrollHeight; }
};
document.querySelectorAll('.stk-tabs button').forEach(b => b.onclick = () => { stkTab = b.dataset.tab; drawStickers(); });
$('msg').addEventListener('focus', () => $('stk').classList.remove('on'));
// a photo becomes a square sticker (centre crop, small and light)
$('stkIn').onchange = async () => {
  const f = $('stkIn').files[0]; $('stkIn').value = '';
  if (!f) return;
  const bmp = await createImageBitmap(f).catch(() => null);
  if (!bmp) return alert('ما قدرتش نفتح الصورة');
  const n = Math.min(bmp.width, bmp.height), c = document.createElement('canvas'); c.width = c.height = 320;
  c.getContext('2d').drawImage(bmp, (bmp.width - n) / 2, (bmp.height - n) / 2, n, n, 0, 0, 320, 320);
  let data = c.toDataURL('image/webp', 0.8);
  if (!data.startsWith('data:image/webp')) data = c.toDataURL('image/jpeg', 0.8);
  try { await fs.addDoc(fs.collection(roomRef, 'stickers'), { t: srvNow(), box: await seal({ data }) }); }
  catch (e) { alert('ما تزادش: ' + (e.code || e.message)); }
};

// photos: shrunk on the phone so they stay light
$('photoBtn').onclick = () => $('photoIn').click();
$('photoIn').onchange = async () => {
  const f = $('photoIn').files[0]; $('photoIn').value = '';
  if (!f) return;
  const bmp = await createImageBitmap(f).catch(() => null);
  if (!bmp) return alert('ما قدرتش نفتح الصورة');
  let max = 1280, q = 0.75, data;
  do {
    const k = Math.min(1, max / Math.max(bmp.width, bmp.height));
    const c = document.createElement('canvas'); c.width = Math.round(bmp.width * k); c.height = Math.round(bmp.height * k);
    c.getContext('2d').drawImage(bmp, 0, 0, c.width, c.height);
    data = c.toDataURL('image/jpeg', q);
    max *= 0.8; q -= 0.08;
  } while (data.length > 450000 && max > 300);
  send({ kind: 'img', data });
};

// voice messages (up to 1 minute)
let rec, chunks, recStart, recTimer;
async function startRec() {
  let stream;
  try { stream = await navigator.mediaDevices.getUserMedia({ audio: true }); }
  catch (e) { return alert('خاص تسمح بالميكروفون باش تسجّل'); }
  const type = ['audio/mp4', 'audio/aac', 'audio/webm;codecs=opus', 'audio/webm'].find(t => window.MediaRecorder?.isTypeSupported?.(t)) || '';
  rec = new MediaRecorder(stream, type ? { mimeType: type, audioBitsPerSecond: 32000 } : {});
  chunks = [];
  rec.ondataavailable = e => chunks.push(e.data);
  rec.start();
  recStart = Date.now();
  $('rec').classList.add('on'); document.querySelector('footer').style.display = 'none';
  recTimer = setInterval(() => {
    const s = (Date.now() - recStart) / 1000;
    $('recTime').textContent = fmt(s);
    if (s >= 60) stopRec(true);
  }, 250);
}
function stopRec(sendIt) {
  if (!rec) return;
  clearInterval(recTimer);
  const r = rec; rec = null;
  const dur = (Date.now() - recStart) / 1000;
  r.onstop = () => {
    r.stream.getTracks().forEach(t => t.stop());
    if (!sendIt || dur < 0.7) return;
    const blob = new Blob(chunks, { type: r.mimeType || 'audio/mp4' });
    const fr = new FileReader();
    fr.onload = () => send({ kind: 'voice', data: fr.result, dur });
    fr.readAsDataURL(blob);
  };
  r.stop();
  $('rec').classList.remove('on'); document.querySelector('footer').style.display = '';
}
$('recSend').onclick = () => stopRec(true);
$('recCancel').onclick = () => stopRec(false);

// ---------------- hearts, notifications ----------------
function hearts() {
  const box = $('hearts');
  for (let i = 0; i < 22; i++) {
    const h = document.createElement('span');
    h.textContent = ['💗', '💖', '💕', '❤️', '💘'][i % 5];
    h.style.left = Math.random() * 100 + 'vw';
    h.style.fontSize = 22 + Math.random() * 30 + 'px';
    h.style.animationDelay = Math.random() * 0.8 + 's';
    box.appendChild(h);
    setTimeout(() => h.remove(), 4200);
  }
  navigator.vibrate?.([60, 80, 60]);
}

async function notify(m) {
  if (window.Notification?.permission !== 'granted') return;
  // neutral on purpose: nothing on the lock screen gives the chat away
  const reg = await navigator.serviceWorker?.getRegistration();
  reg?.showNotification('الحاسبة', { body: '📌 عندك تذكير جديد', icon: 'icon-192.png', tag: 'msg', renotify: true });
}

// ---------------- settings ----------------
// the day you met: three simple lists (day / month / year) instead of a calendar that has to be
// scrolled back year by year
const MONTHS = ['يناير', 'فبراير', 'مارس', 'أبريل', 'ماي', 'يونيو', 'يوليوز', 'غشت', 'شتنبر', 'أكتوبر', 'نونبر', 'دجنبر'];
function fillDate(v) {
  const now = new Date(), y0 = now.getFullYear();
  const opt = (sel, items) => { sel.innerHTML = '<option value="">—</option>' + items.map(([v, t]) => `<option value="${v}">${t}</option>`).join(''); };
  opt($('sDay'), Array.from({ length: 31 }, (_, i) => [i + 1, i + 1]));
  opt($('sMonth'), MONTHS.map((m, i) => [i + 1, m]));
  opt($('sYear'), Array.from({ length: 40 }, (_, i) => [y0 - i, y0 - i]));
  const [y, m, d] = (v || '').split('-').map(Number);
  $('sDay').value = d || ''; $('sMonth').value = m || ''; $('sYear').value = y || '';
}
function readDate() {
  const d = +$('sDay').value, m = +$('sMonth').value, y = +$('sYear').value;
  if (!d || !m || !y) return '';
  const dt = new Date(y, m - 1, d);
  if (dt.getMonth() !== m - 1) { alert('هاد التاريخ ما كاينش'); return ''; }
  if (dt > new Date()) { alert('التاريخ خاصو يكون فاللي فات'); return ''; }
  return `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`;
}
$('menuBtn').onclick = () => {
  $('setName').value = localStorage.name || room.names?.[uid] || '';
  fillDate(room.start);
  $('sheet').classList.add('on');
};
$('closeSet').onclick = () => $('sheet').classList.remove('on');
$('sheet').onclick = e => { if (e.target.id === 'sheet') $('sheet').classList.remove('on'); };
$('saveSet').onclick = async () => {
  const name = $('setName').value.trim(), start = readDate();
  const up = {};
  if (name) { up['names.' + uid] = name; localStorage.name = name; }
  if (start) up.start = start;
  await fs.updateDoc(roomRef, up).catch(() => {});
  $('sheet').classList.remove('on');
};
$('avatarBtn').onclick = () => $('avatarIn').click();
$('avatarIn').onchange = async () => {
  const f = $('avatarIn').files[0]; $('avatarIn').value = '';
  if (!f) return;
  const bmp = await createImageBitmap(f).catch(() => null);
  if (!bmp) return alert('ما قدرتش نفتح الصورة');
  const n = Math.min(bmp.width, bmp.height), c = document.createElement('canvas'); c.width = c.height = 512;
  c.getContext('2d').drawImage(bmp, (bmp.width - n) / 2, (bmp.height - n) / 2, n, n, 0, 0, 512, 512);
  try { await fs.setDoc(fs.doc(roomRef, 'meta', 'avatar'), { t: srvNow(), box: await seal({ data: c.toDataURL('image/jpeg', 0.82) }) }); $('sheet').classList.remove('on'); }
  catch (e) { alert('ما تبدّلاتش: ' + (e.code || e.message)); }
};
$('notifBtn').onclick = async () => {
  if (!('Notification' in window)) return alert('فآيفون: زيد التطبيق للشاشة الرئيسية أولاً (مشاركة ← إضافة إلى الشاشة الرئيسية)، ومن بعد حلّو من تمّ');
  const p = await Notification.requestPermission();
  if (p !== 'granted') return alert('ما تفعّلاتش. خاصك تقبل الإشعارات من إعدادات التيليفون');
  alert(await subscribePush() ? 'تفعّلات 🔔 غادي يوصلوك الإشعارات حتى والتطبيق مسدود' : 'تفعّلات 🔔 (غير والتطبيق محلول)');
};
$('resetBtn').onclick = async () => {
  if (!confirm('غادي يتحيّد الجهاز الآخر، وتقدر هي تدخل من جديد بالجوال الجديد بنفس الرمز. متأكد؟')) return;
  await fs.updateDoc(roomRef, { members: [uid] }).then(() => alert('تحيّد ✔')).catch(e => alert('ما قدرتش: ' + e.code));
};
$('logoutBtn').onclick = () => {
  location.reload();
};
$('viewer').onclick = () => $('viewer').classList.remove('on');

ready = boot(); ready.catch(() => {});
