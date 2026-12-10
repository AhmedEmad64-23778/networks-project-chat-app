// Chat client for CSEN 503: UI (step 2), WebSocket (step 3), reliability (step 4).

// My username and password, set when I log in.
// They are kept only for this browser tab (sessionStorage), so the page can log in again
// by itself after a reconnect. Closing the tab forgets them; the password is never saved to disk.
let ME = null;
let myPass = null;

// crypto.randomUUID() only works on localhost/HTTPS. On a phone using http://192.168.x.x
// it is missing, so we fall back to a random id built by hand.
function newId() {
  if (crypto.randomUUID) return crypto.randomUUID();
  return Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 10);
}

// One separate log per user: { userName: [message, ...] }
// Each message follows the team schema: type, id, from, to, ts, body
// Starts empty: conversations are created by real messages or by the "New chat" button.
const chats = {};

// Extra info per chat that only the UI needs.
// "online" stays false until the server sends real presence information.
const chatInfo = {};

let currentChat = null;   // name of the open conversation
let currentFilter = 'all';

// --- Elements ---
const $ = (id) => document.getElementById(id);
const listScreen = $('listScreen'), chatScreen = $('chatScreen');
const chatList = $('chatList'), messagesDiv = $('messages');
const msgInput = $('msgInput'), searchInput = $('searchInput');

// --- Helpers ---
// Same name always gives the same gradient color
function avatarColor(name) {
  let h = 0;
  for (const c of name) h = (h * 31 + c.charCodeAt(0)) % 360;
  return `linear-gradient(135deg, hsl(${h},75%,58%), hsl(${(h + 50) % 360},75%,45%))`;
}

function makeAvatar(name, small) {
  const div = document.createElement('div');
  div.className = 'avatar' + (small ? ' small' : '') + (chatInfo[name]?.online ? ' online' : '');
  div.style.background = avatarColor(name);
  div.textContent = name[0].toUpperCase();
  return div;
}

function formatTime(ts) {
  const d = new Date(ts);
  const sameDay = d.toDateString() === new Date().toDateString();
  return sameDay ? d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
                 : d.toLocaleDateString([], { day: 'numeric', month: 'short' });
}

// --- Chat list ---
function renderChatList() {
  const search = searchInput.value.trim().toLowerCase();

  // Newest conversation first
  const users = Object.keys(chats).sort((a, b) => lastTs(b) - lastTs(a));
  chatList.innerHTML = '';

  for (const user of users) {
    const info = chatInfo[user];
    if (currentFilter === 'unread' && !info.unread) continue;
    if (currentFilter === 'groups' && !info.group) continue;
    if (currentFilter === 'favorites' && !info.favorite) continue;
    if (search && !user.toLowerCase().includes(search)) continue;

    const log = chats[user];
    const last = log[log.length - 1];

    const li = document.createElement('li');
    li.appendChild(makeAvatar(user));
    li.insertAdjacentHTML('beforeend', `
      <div class="info">
        <div class="row"><span class="name"></span><span class="time"></span></div>
        <div class="row"><span class="preview"></span></div>
      </div>`);
    // textContent = safe: a message like "<script>" shows as text, never runs
    li.querySelector('.name').textContent = user;
    li.querySelector('.time').textContent = last ? formatTime(last.ts) : '';
    li.querySelector('.preview').textContent = last
      ? (last.from === ME ? 'You: ' : info.group ? last.from + ': ' : '') + last.body
      : 'No messages yet';

    if (info.unread) {
      li.querySelector('.time').classList.add('unread');
      const badge = document.createElement('span');
      badge.className = 'badge';
      badge.textContent = info.unread;
      li.querySelectorAll('.row')[1].appendChild(badge);
    }
    li.onclick = () => openChat(user);
    chatList.appendChild(li);
  }
  if (!chatList.children.length) chatList.innerHTML = '<li class="empty">No chats here</li>';
}

function lastTs(user) {
  const log = chats[user];
  return log.length ? log[log.length - 1].ts : 0;
}

// Filter tabs
$('tabs').onclick = (e) => {
  const tab = e.target.closest('.tab');
  if (!tab) return;
  document.querySelectorAll('.tab').forEach((t) => t.classList.remove('active'));
  tab.classList.add('active');
  currentFilter = tab.dataset.filter;
  renderChatList();
};
searchInput.oninput = renderChatList;

// --- Conversation ---
function renderMessages() {
  messagesDiv.innerHTML = '';
  for (const m of chats[currentChat]) {
    const div = document.createElement('div');
    div.className = 'bubble ' + (m.from === ME ? 'mine' : 'theirs');
    // In a group, show who wrote each message (not needed for my own messages)
    if (chatInfo[currentChat].group && m.from !== ME) {
      const sender = document.createElement('div');
      sender.className = 'sender';
      sender.textContent = m.from;
      div.appendChild(sender);
    }
    div.appendChild(document.createTextNode(m.body));
    if (m.broken) div.classList.add('broken');
    const meta = document.createElement('div');
    meta.className = 'meta';
    // 🔒 = was encrypted on the wire
    meta.textContent = (m.enc ? '🔒 ' : '') + formatTime(m.ts);
    if (m.from === ME) meta.appendChild(makeTicks(m));
    div.appendChild(meta);
    messagesDiv.appendChild(div);
  }
  messagesDiv.scrollTop = messagesDiv.scrollHeight; // jump to newest message
}

// Ticks on my messages:
//   🕓 = not sent yet   ✓ = the server saved it   ✓✓ = their phone got it   green ✓✓ = they saw it
function makeTicks(m) {
  const t = document.createElement('span');
  t.className = 'ticks' + (m.read ? ' read' : '');
  t.textContent = m.read || m.delivered ? ' ✓✓' : m.saved ? ' ✓' : ' 🕓';
  return t;
}

function openChat(user) {
  currentChat = user;
  const info = chatInfo[user];
  info.unread = 0;
  saveChats();
  $('chatTitle').textContent = user;
  // Only show Online when the server has really told us so (no fake status)
  $('chatStatus').textContent = info.group ? 'Group' : info.online ? 'Online' : '';
  $('chatStatus').style.color = info.online ? '' : 'var(--muted)';
  $('chatAvatar').replaceWith(Object.assign(makeAvatar(user, true), { id: 'chatAvatar' }));
  listScreen.classList.add('hidden');
  chatScreen.classList.remove('hidden');
  renderMessages();
  sendReadReceipts();
  msgInput.focus();
}

$('backBtn').onclick = () => {
  currentChat = null;
  chatScreen.classList.add('hidden');
  listScreen.classList.remove('hidden');
  renderChatList();
};

// "New chat" (+) button: start a conversation with any username
$('newChatBtn').onclick = () => {
  const name = (prompt('Start a chat with (username):') || '').trim();
  if (!name || name === ME) return;
  if (!chats[name]) {
    chats[name] = [];
    chatInfo[name] = { unread: 0, online: false, favorite: false, group: false };
    saveChats();
  }
  openChat(name);
};

// =====================================================================
// Step 4: RELIABILITY
//   1. Offline queue  - unacked messages are kept in an "outbox" in localStorage
//   2. Auto-reconnect - with exponential backoff (1s, 2s, 4s ... max 30s)
//   3. Ack / retry    - outbox is resent on reconnect, and retried if no ack in 5s
//   4. Dedup          - a message id we've already seen is never shown twice
// =====================================================================

// location.hostname = the laptop's IP when the page is opened from a phone,
// so the phone connects to the same laptop that served the page.
const SERVER_URL = `${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.hostname || 'localhost'}:8080`;
const RETRY_AFTER_MS = 5000;   // resend a message if no ack within 5 s
const MAX_BACKOFF_MS = 30000;

let ws = null;
let backoff = 1000;            // wait time before the next reconnect attempt
let loggedIn = false;          // true once the server accepted login/register on THIS connection
                               // (before that, the server refuses msg and ack: "log in first")

// --- 1. Offline queue (outbox) ---
// Every message I send goes in here first, and only leaves when its ack arrives.
// It is saved in localStorage, so it survives a page reload or a closed tab.
let outbox = [];     // [{ msg, lastSent }]  (loaded in start(), once we know who we are)

function queueMessage(msg) {
  outbox.push({ msg, lastSent: 0 });
  save('outbox', outbox);
  flushOutbox();
}

// Send everything in the outbox that hasn't been sent recently
function flushOutbox() {
  if (!ws || ws.readyState !== WebSocket.OPEN || !loggedIn) return; // offline or not logged in yet: keep waiting
  const t = Date.now();
  for (const entry of outbox) {
    if (t - entry.lastSent >= RETRY_AFTER_MS) {
      ws.send(JSON.stringify(entry.msg));
      entry.lastSent = t;
    }
  }
  save('outbox', outbox);
}

// --- 3. Acks: update the ticks ---
// Two kinds of ack reach the sender:
//   from the server (no "from"):       the server saved my message -> remove it from the outbox, ✓
//   from the other phone (has "from"):  their phone got it -> ✓✓, or with body "read": they saw it -> green ✓✓
function handleAck(ack) {
  const fromServer = !ack.from;
  if (fromServer) {
    outbox = outbox.filter((e) => e.msg.id !== ack.ackId);
    save('outbox', outbox);
  }
  for (const log of Object.values(chats)) {
    const m = log.find((x) => x.id === ack.ackId && x.from === ME);
    if (!m) continue;
    if (fromServer) m.saved = true;
    else {
      m.saved = m.delivered = true;
      if (ack.body === 'read') m.read = true;
    }
    saveChats();
    if (currentChat) renderMessages();
    return;
  }
}

// "Seen": when a chat is open on screen, tell the senders of its messages that I saw them.
// It is a normal ack with body "read"; the server passes it on to the sender.
function sendReadReceipts() {
  if (!currentChat || document.hidden || !ws || ws.readyState !== WebSocket.OPEN || !loggedIn) return;
  let changed = false;
  for (const m of chats[currentChat]) {
    if (m.from === ME || m.readSent) continue;
    ws.send(JSON.stringify({ type: 'ack', id: newId(), from: ME, to: m.from, ts: Date.now(), ackId: m.id, body: 'read' }));
    m.readSent = true;
    changed = true;
  }
  if (changed) saveChats();
}
document.addEventListener('visibilitychange', sendReadReceipts);   // the app came back to the screen

// Retry timer: anything still unacked after 5 s gets sent again
setInterval(flushOutbox, 1000);

// --- 2. Connection with auto-reconnect ---
function connect() {
  setStatus('connecting');
  ws = new WebSocket(SERVER_URL);

  ws.onopen = () => {
    // Already logged in (this is a reconnect, or a page reload in the same tab)?
    // Then log in again, so the server knows who this new connection is.
    if (ME && myPass) {
      sendAuth('login', ME, myPass).then((r) => {
        if (r.ok) requestHistory();               // fetch anything missed while away
        else if (r.refused) logout(r.reason);     // e.g. the password is no longer valid
      });
    }
    setStatus('online');
    backoff = 1000;                                   // connected: reset the wait
    for (const e of outbox) e.lastSent = 0;           // resend ALL unacked as soon as we're logged in
  };

  ws.onmessage = (event) => {
    let data;
    try { data = JSON.parse(event.data); } catch { return; } // ignore non-JSON
    if (data.type === 'msg' && pendingPings.has(data.id)) {
      pendingPings.get(data.id)(data);   // a measurement message came back (see Measurements)
    } else if (data.type === 'msg') {
      receiveMessage(data);
    } else if (data.type === 'ack') {
      handleAck(data);
    } else if ((data.type === 'login' || data.type === 'register')
               && pendingAuth && data.ackId === pendingAuth.id) {
      loggedIn = true;
      pendingAuth.resolve({ ok: true });                          // logged in / account created
      flushOutbox();                                              // now the server accepts our messages
      sendReadReceipts();                                         // and "seen" for the chat on screen
    } else if (data.type === 'error' && pendingAuth && data.ackId === pendingAuth.id) {
      pendingAuth.resolve({ ok: false, refused: true, reason: data.body || 'Refused by the server.' });
    } else if (data.type === 'history') {
      receiveHistory(data.messages);
    } else if (data.type === 'error') {
      console.warn('server error:', data.body);
    }
  };

  ws.onclose = () => {
    loggedIn = false;                                 // a new connection must log in again
    setStatus('offline');
    // Try again later, waiting twice as long each time (but never more than 30 s)
    setTimeout(connect, backoff);
    backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
  };

  // onerror is always followed by onclose, so reconnecting is handled there
  ws.onerror = () => {};
}

// --- 4. Receiving with dedup ---
// Messages are handled one at a time (a promise chain), because decrypting is async:
// without the chain, two copies of the same message could both pass the dedup check.
let receiveChain = Promise.resolve();
function receiveMessage(m) {
  receiveChain = receiveChain.then(() => handleIncoming(m)).catch(console.error);
}

async function handleIncoming(m) {
  // Always ack, even a duplicate: the sender may have missed our first ack
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify({ type: 'ack', id: newId(), from: ME, to: m.from, ts: Date.now(), ackId: m.id }));
  }
  if (isDuplicate(m.id)) {
    console.log('duplicate ignored:', m.id);
    return;
  }
  if (m.enc) {
    try {
      m.body = await decryptText(m.body);
    } catch {
      // No passphrase, or a different one: AES-GCM refuses to decrypt.
      // Keep the ciphertext, so it can be decrypted later when the right passphrase is entered.
      m.cipher = m.body;
      m.body = LOCKED_TEXT;
      m.broken = true;
    }
  }
  addMessage(m);
}

function isDuplicate(id) {
  return Object.values(chats).some((log) => log.some((x) => x.id === id));
}

// Small banner at the top showing the connection state
function setStatus(state) {
  const el = $('connStatus');
  el.className = 'conn ' + state;
  el.textContent = {
    connecting: 'Connecting…',
    online: 'Connected',
    offline: outbox.length ? `Offline · ${outbox.length} waiting` : 'Offline',
  }[state];
}

// --- Sending ---
// The message box is a textarea, so a message can have several lines.
// It grows with the text (up to the max-height in style.css).
function growInput() {
  msgInput.style.height = 'auto';
  msgInput.style.height = msgInput.scrollHeight + 'px';
}
msgInput.addEventListener('input', growInput);
// On a computer, Enter sends and Shift+Enter makes a new line.
// On a phone, Enter makes a new line and the send button sends.
msgInput.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey && !matchMedia('(pointer: coarse)').matches) {
    e.preventDefault();
    $('sendForm').requestSubmit();
  }
});
$('sendForm').onsubmit = async (e) => {
  e.preventDefault(); // stop the form from reloading the page
  const text = msgInput.value;   // sent exactly as typed (new lines, spaces, \n, quotes...)
  if (!text.trim()) return;      // but never an empty message
  msgInput.value = '';
  growInput();
  const msg = { type: 'msg', id: newId(), from: ME, to: currentChat, ts: Date.now(), body: text };

  // On screen we keep the readable text...
  addMessage({ ...msg, enc: !!e2eKey, saved: false, delivered: false });

  // ...but what goes into the outbox (and over the network) is the ciphertext
  if (e2eKey) {
    msg.body = await encryptText(text);
    msg.enc = true;
  }
  queueMessage(msg);
  if (ws.readyState !== WebSocket.OPEN) setStatus('offline'); // update "n waiting"
};

// =====================================================================
// Step 6: END-TO-END ENCRYPTION (Web Crypto API)
//   passphrase --PBKDF2--> AES-GCM key --> encrypt body --> base64
//   The server only ever sees base64 ciphertext in "body".
// =====================================================================
let e2eKey = null;   // CryptoKey while encryption is on; null = off

// crypto.subtle only exists on localhost or HTTPS (a browser security rule)
const cryptoAvailable = !!(window.crypto && crypto.subtle);

// Same passphrase + same salt + same iterations  =>  same key on both phones
const SALT = new TextEncoder().encode('csen503-e2e-salt');
const ITERATIONS = 100000; // makes guessing the passphrase slow

async function deriveKey(passphrase) {
  const base = await crypto.subtle.importKey(
    'raw', new TextEncoder().encode(passphrase), 'PBKDF2', false, ['deriveKey']);
  return crypto.subtle.deriveKey(
    { name: 'PBKDF2', salt: SALT, iterations: ITERATIONS, hash: 'SHA-256' },
    base,
    { name: 'AES-GCM', length: 256 },
    false,                       // key can't be exported from the browser
    ['encrypt', 'decrypt']);
}

// Result = base64( iv (12 bytes) + ciphertext ). A new random iv for EVERY message.
async function encryptWith(key, text) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const data = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv }, key, new TextEncoder().encode(text));
  const out = new Uint8Array(12 + data.byteLength);
  out.set(iv, 0);
  out.set(new Uint8Array(data), 12);
  return toBase64(out);
}

async function decryptWith(key, b64) {
  if (!key) throw new Error('no key');
  const bytes = fromBase64(b64);
  const iv = bytes.slice(0, 12);
  const data = bytes.slice(12);
  // Throws if the key is wrong OR if anyone changed the ciphertext on the way
  const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv }, key, data);
  return new TextDecoder().decode(plain);
}

// The chat uses the key from the lock button
const encryptText = (text) => encryptWith(e2eKey, text);
const decryptText = (b64) => decryptWith(e2eKey, b64);

function toBase64(bytes) {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s);
}
function fromBase64(b64) {
  return Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
}

// --- Lock button and passphrase panel ---
$('lockBtn').onclick = () => $('encPanel').classList.toggle('hidden');

$('encPanel').onsubmit = async (e) => {
  e.preventDefault();
  if (e2eKey) {                                  // currently on -> turn off
    e2eKey = null;
    updateEncUI();
    return;
  }
  if (!cryptoAvailable) {
    $('encInfo').textContent = 'Encryption only works on localhost or HTTPS (a browser security rule).';
    return;
  }
  const pass = $('passInput').value;
  if (pass.length < 4) {
    $('encInfo').textContent = 'Use at least 4 characters.';
    return;
  }
  e2eKey = await deriveKey(pass);
  $('passInput').value = '';                     // don't leave it on screen
  updateEncUI();
  $('encPanel').classList.add('hidden');
  await decryptLocked();                         // messages that arrived before the passphrase
};

const LOCKED_TEXT = '🔒 Encrypted message (wrong or missing passphrase)';

// Tries the current key on every message that could not be decrypted when it arrived
async function decryptLocked() {
  if (!e2eKey) return;
  let changed = false;
  for (const log of Object.values(chats)) {
    for (const m of log) {
      if (!m.broken || !m.cipher) continue;
      try {
        m.body = await decryptText(m.cipher);
        delete m.cipher;
        m.broken = false;
        changed = true;
      } catch { /* still the wrong passphrase for this one */ }
    }
  }
  if (changed) {
    saveChats();
    if (currentChat) renderMessages();
    renderChatList();
  }
}

function updateEncUI() {
  const on = !!e2eKey;
  $('lockBtn').classList.toggle('on', on);
  $('encBtn').textContent = on ? 'Turn off' : 'Turn on';
  $('passInput').classList.toggle('hidden', on);
  $('encInfo').textContent = on
    ? 'Encryption is ON. The server only sees scrambled text.'
    : 'Both people must type the same passphrase.';
  msgInput.placeholder = on ? '🔒 Encrypted message...' : 'Type a message...';
}

// Puts a message into the right conversation's log and refreshes the screen.
// fromHistory = true: an old message from the server's history (not counted as unread).
function addMessage(m, fromHistory = false) {
  const other = m.from === ME ? m.to : (m.to !== ME ? m.to : m.from); // group msgs go to the group
  const isGroup = m.from !== ME && m.to !== ME;   // sent by someone else, but not to me: a group
  if (!chats[other]) {
    chats[other] = [];
    chatInfo[other] = { unread: 0, online: false, favorite: false, group: isGroup };
  }
  if (isGroup) chatInfo[other].group = true;     // shows under the Groups tab
  chats[other].push(m);
  if (fromHistory) {
    chats[other].sort((a, b) => a.ts - b.ts);   // history can arrive out of order
    return;                                     // receiveHistory() saves and redraws once at the end
  }
  saveChats();
  if (other === currentChat) { renderMessages(); sendReadReceipts(); }
  else { chatInfo[other].unread++; renderChatList(); }
}

// =====================================================================
// MEASUREMENTS: latency near vs far from the router, encrypted vs not
//   The phone sends test messages to ITSELF. The server sends a message
//   to yourself straight back, so the time until it returns is the
//   round trip: phone -> server -> phone.
// =====================================================================
const PING_TIMEOUT_MS = 3000;     // a test message not back after 3 s counts as lost
const pendingPings = new Map();   // id -> function to call when that message comes back
let statsResults = [];            // saved test runs (loaded in start())
let statsRunning = false;

$('statsBtn').onclick = () => {
  listScreen.classList.add('hidden');
  $('statsScreen').classList.remove('hidden');
  renderStats();
};
$('statsBackBtn').onclick = () => {
  $('statsScreen').classList.add('hidden');
  listScreen.classList.remove('hidden');
};
$('statsEnc').onchange = () => $('statsPass').classList.toggle('hidden', !$('statsEnc').checked);

// Sends one test message and waits for it to come back.
// Returns the round-trip time in ms, or null if it was lost.
async function measureOnce(i, key) {
  const id = newId();
  const start = performance.now();
  let body = 'measurement ' + i;
  if (key) body = await encryptWith(key, body);          // encrypting is part of the cost

  const reply = await new Promise((resolve) => {
    const timer = setTimeout(() => { pendingPings.delete(id); resolve(null); }, PING_TIMEOUT_MS);
    pendingPings.set(id, (m) => { clearTimeout(timer); pendingPings.delete(id); resolve(m); });
    const msg = { type: 'msg', id, from: ME, to: ME, ts: Date.now(), body };
    if (key) msg.enc = true;
    ws.send(JSON.stringify(msg));
  });

  if (!reply) return null;
  if (key) await decryptWith(key, reply.body);           // ...and so is decrypting
  return performance.now() - start;
}

$('statsForm').onsubmit = async (e) => {
  e.preventDefault();
  if (statsRunning) return;
  const progress = $('statsProgress');
  const place = $('statsPlace').value.trim() || 'Unlabeled';
  const count = Number($('statsCount').value);
  const encrypt = $('statsEnc').checked;

  if (!ws || ws.readyState !== WebSocket.OPEN || !loggedIn) {
    progress.textContent = 'Not connected to the server.';
    return;
  }

  // Encrypted tests use their own key, separate from the chat's key
  let key = null;
  if (encrypt) {
    if (!cryptoAvailable) {
      progress.textContent = 'Encryption only works on localhost or HTTPS (a browser security rule).';
      return;
    }
    const pass = $('statsPass').value;
    if (pass.length < 4) {
      progress.textContent = 'Type a test passphrase (at least 4 characters).';
      return;
    }
    key = await deriveKey(pass);
  }

  statsRunning = true;
  $('statsRun').disabled = true;
  const times = [];
  let lost = 0;
  for (let i = 1; i <= count; i++) {
    if (ws.readyState !== WebSocket.OPEN) {   // connection dropped: the rest count as lost
      lost += count - i + 1;
      break;
    }
    progress.textContent = `Sending ${i} of ${count}...`;
    const t = await measureOnce(i, key);
    if (t === null) lost++;
    else times.push(t);
    await new Promise((r) => setTimeout(r, 100));   // short pause between test messages
  }
  statsRunning = false;
  $('statsRun').disabled = false;

  if (!times.length) {
    progress.textContent = 'No test message came back. Is the server running?';
    return;
  }
  const sorted = [...times].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  const result = {
    when: Date.now(),
    place,
    enc: encrypt,
    count,
    avg: times.reduce((a, b) => a + b, 0) / times.length,
    median: sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2,
    min: sorted[0],
    max: sorted[sorted.length - 1],
    lost,
  };
  statsResults.unshift(result);   // newest first
  save('stats', statsResults);
  renderStats();
  progress.textContent = `Done: average ${round1(result.avg)} ms, ${lost} lost.`;
};

const round1 = (x) => Math.round(x * 10) / 10;

function renderStats() {
  const tbody = $('statsTable').querySelector('tbody');
  tbody.innerHTML = '';
  if (!statsResults.length) {
    const tr = tbody.insertRow();
    const td = tr.insertCell();
    td.colSpan = 8;
    td.textContent = 'No results yet.';
    return;
  }
  for (const r of statsResults) {
    const tr = tbody.insertRow();
    // textContent (not innerHTML), so a typed place name can't inject HTML
    for (const value of [formatTime(r.when), r.place, r.enc ? 'Yes' : 'No',
                         round1(r.avg), round1(r.median), round1(r.min), round1(r.max), r.lost + '/' + r.count]) {
      tr.insertCell().textContent = value;
    }
  }
}

// Download all results as a CSV file (opens in Excel), for the report
$('statsCsv').onclick = () => {
  const quote = (s) => '"' + String(s).replace(/"/g, '""') + '"';
  const lines = ['When,Where,Encrypted,Messages,Average ms,Median ms,Min ms,Max ms,Lost'];
  for (const r of statsResults) {
    lines.push([new Date(r.when).toISOString(), quote(r.place), r.enc ? 'yes' : 'no', r.count,
                round1(r.avg), round1(r.median), round1(r.min), round1(r.max), r.lost].join(','));
  }
  const blob = new Blob([lines.join('\n')], { type: 'text/csv' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `latency-${ME}.csv`;
  a.click();
  URL.revokeObjectURL(a.href);
};

$('statsClear').onclick = () => {
  if (!confirm('Delete all saved results?')) return;
  statsResults = [];
  save('stats', statsResults);
  renderStats();
};

// --- Saving to localStorage ---
// try/catch because storage can be full or blocked (e.g. some private-browsing modes)
// Keys start with the username, so two users on the same browser don't mix their data.
function save(key, value) {
  try { localStorage.setItem(ME + ':' + key, JSON.stringify(value)); } catch {}
}
function load(key) {
  try { return JSON.parse(localStorage.getItem(ME + ':' + key)); } catch { return null; }
}
function saveChats() { save('chats', { chats, chatInfo }); }

// =====================================================================
// ACCOUNTS: register, login and history (schema types "register", "login", "history")
//
//   phone -> server  {"type":"register", "id", "from":<username>, "ts", "body":<password>}
//   phone -> server  {"type":"login",    "id", "from":<username>, "ts", "body":<password>}
//   server -> phone  {"type":"register" or "login", "ackId":<id of the request>, "ts"}   = success
//   server -> phone  {"type":"error", "ackId":<id of the request>, "body":<reason>}       = refused
//
//   phone -> server  {"type":"history", "id", "from":<username>, "ts"}
//   server -> phone  {"type":"history", "ackId", "ts", "messages":[ msg, msg, ... ]}
//
//   These messages are part of the team protocol: chat-server/docs/PROTOCOL.md
// =====================================================================
const AUTH_TIMEOUT_MS = 5000;   // give up waiting for the server's answer after 5 s
let pendingAuth = null;         // the register/login request waiting for an answer
let authMode = 'login';         // 'login' or 'register', switched by the link under the button

// Sends a register or login request and waits for the answer.
// Resolves to { ok: true } or { ok: false, refused: true/false, reason }.
function sendAuth(type, name, pass) {
  return new Promise((resolve) => {
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      resolve({ ok: false, refused: false, reason: 'Not connected to the server yet. Try again in a moment.' });
      return;
    }
    const id = newId();
    const timer = setTimeout(() => {
      if (pendingAuth && pendingAuth.id === id) {
        pendingAuth = null;
        resolve({ ok: false, refused: false, reason: 'No answer from the server.' });
      }
    }, AUTH_TIMEOUT_MS);
    pendingAuth = { id, resolve: (r) => { clearTimeout(timer); pendingAuth = null; resolve(r); } };
    ws.send(JSON.stringify({ type, id, from: name, ts: Date.now(), body: pass }));
  });
}

// Asks the server for the messages it has stored for me
function requestHistory() {
  if (ws && ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify({ type: 'history', id: newId(), from: ME, ts: Date.now() }));
  }
}

// Adds history messages that aren't already on this phone (dedup by id)
function receiveHistory(list) {
  if (!Array.isArray(list)) return;
  receiveChain = receiveChain.then(async () => {
    for (const m of list) {
      if (!m || m.type !== 'msg' || !m.id || isDuplicate(m.id)) continue;
      if (m.from === ME && m.to === ME) continue;          // skip old measurement messages
      if (m.enc) {
        try { m.body = await decryptText(m.body); }
        catch { m.cipher = m.body; m.body = LOCKED_TEXT; m.broken = true; }   // decrypted later
      }
      if (m.from === ME) m.saved = true;                   // the server has it
      addMessage(m, true);
    }
    saveChats();
    renderChatList();
    if (currentChat) renderMessages();
  }).catch(console.error);
}

// Switch between "Log in" and "Create account"
function setAuthMode(mode) {
  authMode = mode;
  const reg = mode === 'register';
  $('authTitle').textContent = reg ? 'Create account' : 'Log in';
  $('authHint').textContent = reg
    ? 'Choose a username and a password. Other people will use your username to message you.'
    : 'Log in with your username and password.';
  $('authBtn').textContent = reg ? 'Create account' : 'Log in';
  $('authSwitchText').textContent = reg ? 'Already have an account?' : 'No account yet?';
  $('authSwitch').textContent = reg ? 'Log in' : 'Create one';
  $('authPass').autocomplete = reg ? 'new-password' : 'current-password';
  $('authError').textContent = '';
}

$('authSwitch').onclick = (e) => {
  e.preventDefault();
  setAuthMode(authMode === 'login' ? 'register' : 'login');
};

$('authForm').onsubmit = async (e) => {
  e.preventDefault();
  const name = $('authName').value.trim();
  const pass = $('authPass').value;
  if (!/^[A-Za-z0-9_-]{2,20}$/.test(name)) {
    $('authError').textContent = 'Username: 2 to 20 letters, digits, - or _ (no spaces).';
    return;
  }
  if (pass.length < 4) {
    $('authError').textContent = 'Password: at least 4 characters.';
    return;
  }
  $('authBtn').disabled = true;
  $('authError').textContent = 'Please wait...';
  const r = await sendAuth(authMode, name, pass);
  $('authBtn').disabled = false;
  if (!r.ok) {
    $('authError').textContent = r.reason;
    return;
  }
  ME = name;
  myPass = pass;
  try {
    sessionStorage.setItem('myName', ME);
    sessionStorage.setItem('myPass', myPass);
  } catch {}
  $('authPass').value = '';
  enterApp();
  requestHistory();
};

// Log out: forget the login for this tab and start again from the login screen
function logout(reason) {
  try {
    sessionStorage.removeItem('myName');
    sessionStorage.removeItem('myPass');
    if (reason) sessionStorage.setItem('logoutReason', reason);
  } catch {}
  location.reload();   // a fresh page, so nothing from this user stays in memory
}
$('logoutBtn').onclick = () => logout();

// --- Start-up ---
// Runs once logged in: restore this user's data from the phone and show the chat list.
function enterApp() {
  outbox = load('outbox') || [];
  statsResults = load('stats') || [];
  const stored = load('chats');
  if (stored) {
    Object.assign(chats, stored.chats);
    Object.assign(chatInfo, stored.chatInfo);
  }
  $('authScreen').classList.add('hidden');
  listScreen.classList.remove('hidden');
  renderChatList();
  flushOutbox();
}

connect();   // connect right away; the login request is sent over this connection

try {
  ME = sessionStorage.getItem('myName');
  myPass = sessionStorage.getItem('myPass');
} catch {}

if (ME && myPass) {
  enterApp();          // already logged in in this tab: ws.onopen logs in again automatically
} else {
  ME = null;
  myPass = null;
  setAuthMode('login');
  $('authScreen').classList.remove('hidden');
  let reason = null;
  try { reason = sessionStorage.getItem('logoutReason'); sessionStorage.removeItem('logoutReason'); } catch {}
  if (reason) $('authError').textContent = reason;
  $('authName').focus();
}
