const RING_SECONDS = 30;           // matches the phone's auto-stop
const REFRESH_MS = 5000;

const $ = (s, el = document) => el.querySelector(s);
const list = $('#list');
const cards = new Map();           // name -> {el, phone, ringUntil, timer}

// ---------- api ----------

async function api(path, body) {
  const res = await fetch(path, body ? { method: 'POST', body: JSON.stringify(body) } : undefined);
  return res.json();
}
// Phones are called straight from the browser: the browser is often allowed
// onto the local network when other processes on the Mac are not.
async function send(name, action, timeoutMs = 3000) {
  const phone = cards.get(name)?.phone;
  if (!phone) return { ok: false, reply: 'Unknown phone' };
  try {
    const res = await fetch(`http://${phone.host}:${phone.port}/${action}`,
      { signal: AbortSignal.timeout(timeoutMs), cache: 'no-store' });
    return { ok: res.ok, reply: await res.text() };
  } catch (e) {
    return { ok: false, reply: e.name === 'TimeoutError' ? 'timed out' : e.message };
  }
}

// ---------- toast ----------

let toastTimer;
function toast(msg, bad = false) {
  const t = $('#toast');
  t.textContent = msg;
  t.className = 'show' + (bad ? ' bad' : '');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => (t.className = ''), 2600);
}

// ---------- cards ----------

function createCard(phone) {
  const el = $('#card-tpl').content.firstElementChild.cloneNode(true);
  const c = { el, phone, ringUntil: 0, timer: null };
  $('.ring', el).onclick = () => (isRinging(c) ? stop(c) : ring(c));
  $('.remove', el).onclick = () => remove(c);
  cards.set(phone.name, c);
  return c;
}

function updateCard(c, phone) {
  c.phone = phone;
  $('.name', c.el).textContent = phone.name;
  $('.meta', c.el).textContent = `${phone.host} · ${phone.source === 'auto' ? 'found on Wi-Fi' : 'added manually'}`;
  $('.remove', c.el).hidden = phone.source !== 'manual';
}

function setOnline(c, online) {
  c.el.classList.toggle('online', online);
  c.el.classList.toggle('offline', !online);
  $('.status', c.el).title = online ? 'Online' : 'Not reachable';
  $('.ring', c.el).disabled = !online && !isRinging(c);
}

const isRinging = c => Date.now() < c.ringUntil;

function setRinging(c, on) {
  clearInterval(c.timer);
  c.el.classList.remove('ringing');
  void c.el.offsetWidth;           // restart the progress animation
  c.ringUntil = on ? Date.now() + RING_SECONDS * 1000 : 0;
  c.el.classList.toggle('ringing', on);
  c.el.style.setProperty('--dur', `${RING_SECONDS}s`);
  const tick = () => {
    const left = Math.ceil((c.ringUntil - Date.now()) / 1000);
    if (left <= 0) return setRinging(c, false);
    $('.label', c.el).textContent = 'Stop';
    $('.count', c.el).textContent = `${left}s`;
  };
  if (on) { tick(); c.timer = setInterval(tick, 250); }
  else { $('.label', c.el).textContent = 'Ring'; $('.count', c.el).textContent = ''; }
}

// ---------- actions ----------

async function ring(c) {
  setRinging(c, true);
  const r = await send(c.phone.name, 'ring');
  if (r.ok) toast(`Ringing ${c.phone.name}`);
  else { setRinging(c, false); setOnline(c, false); toast(`Couldn't reach ${c.phone.name}`, true); }
}

async function stop(c) {
  setRinging(c, false);
  const r = await send(c.phone.name, 'stop');
  toast(r.ok ? `Stopped ${c.phone.name}` : `Couldn't reach ${c.phone.name}`, !r.ok);
}

async function remove(c) {
  if (!confirm(`Remove ${c.phone.name}?`)) return;
  await api('/api/remove', { name: c.phone.name });
  refresh();
}

// ---------- refresh ----------

async function refresh() {
  let phones;
  try { phones = await api('/api/phones'); }
  catch { $('#summary').textContent = 'Controller not running'; return; }

  const names = new Set(phones.map(p => p.name));
  for (const [name, c] of cards) if (!names.has(name)) { clearInterval(c.timer); c.el.remove(); cards.delete(name); }

  if (!phones.length) {
    list.replaceChildren($('#empty-tpl').content.cloneNode(true));
  } else {
    $('.empty', list)?.remove();
    for (const p of phones) {
      const c = cards.get(p.name) || createCard(p);
      updateCard(c, p);
      list.appendChild(c.el);   // keeps sorted order
      send(p.name, 'status').then(r => setOnline(c, r.ok)).finally(updateSummary);
    }
  }
  updateSummary();
}

function updateSummary() {
  const total = cards.size;
  const online = [...cards.values()].filter(c => c.el.classList.contains('online')).length;
  $('#summary').textContent = total
    ? `${online} of ${total} phone${total === 1 ? '' : 's'} online`
    : 'Looking for phones…';
}

// ---------- add dialog ----------

const dialog = $('#add-dialog');
const form = $('#add-form');
$('#open-add').onclick = () => { form.reset(); $('#add-error').textContent = ''; dialog.showModal(); };
$('#cancel-add').onclick = () => dialog.close();
form.onsubmit = async e => {
  e.preventDefault();
  const data = Object.fromEntries(new FormData(form));
  const r = await api('/api/add', data);
  if (!r.ok) { $('#add-error').textContent = r.reply || 'Could not add phone'; return; }
  dialog.close();
  toast(`Added ${data.name || data.host}`);
  refresh();
};

refresh();
setInterval(refresh, REFRESH_MS);
