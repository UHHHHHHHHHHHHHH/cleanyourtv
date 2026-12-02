'use strict';

const $ = (id) => document.getElementById(id);

let token = null;
try { token = localStorage.getItem('token'); } catch (e) {}
let state = null;
let schema = null;
let pollTimer = null;

function remember(value) {
  token = value;
  try {
    if (value) localStorage.setItem('token', value);
    else localStorage.removeItem('token');
  } catch (e) {}
}

function toast(text) {
  const t = $('toast');
  t.textContent = text;
  t.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { t.hidden = true; }, 2200);
}

function buzz() {
  if (navigator.vibrate) navigator.vibrate(8);
}

async function api(path, body, raw) {
  const opts = { headers: { 'X-Token': token || '' } };
  if (body !== undefined) {
    opts.method = 'POST';
    opts.body = raw ? body : JSON.stringify(body);
  }
  const res = await fetch('/api/' + path, opts);
  const data = await res.json().catch(() => ({}));
  if (res.status === 401 && path !== 'login') {
    remember(null);
    showLogin();
    throw new Error('logged out');
  }
  if (!res.ok) throw new Error(data.error || res.statusText);
  return data;
}

async function cmd(body) {
  buzz();
  try {
    const s = await api('cmd', body);
    render(s);
    return s;
  } catch (e) {
    if (e.message !== 'logged out') toast(e.message);
  }
}


function showLogin() {
  clearInterval(pollTimer);
  $('app').hidden = true;
  $('login').hidden = false;
  $('code').focus();
}

$('loginBtn').onclick = async () => {
  try {
    const r = await api('login', { code: $('code').value.trim() });
    remember(r.token);
    start();
  } catch (e) {
    $('loginMsg').textContent = e.message;
  }
};
$('code').addEventListener('keydown', (e) => { if (e.key === 'Enter') $('loginBtn').click(); });
$('showCode').onclick = async () => {
  await api('showcode', {}).catch(() => {});
  $('loginMsg').textContent = 'Look at the TV.';
};


document.querySelectorAll('nav button').forEach((b) => {
  b.onclick = () => {
    document.querySelectorAll('nav button').forEach((x) => x.classList.toggle('on', x === b));
    document.querySelectorAll('.tab').forEach((t) => { t.hidden = t.id !== 'tab-' + b.dataset.tab; });
    if (b.dataset.tab === 'apps') loadApps();
    window.scrollTo(0, 0);
  };
});


document.addEventListener('click', (e) => {
  const b = e.target.closest('[data-cmd]');
  if (b) cmd(JSON.parse(b.dataset.cmd));
});


let volDragging = false;
$('vol').addEventListener('input', () => {
  volDragging = true;
  $('volVal').textContent = $('vol').value;
});
$('vol').addEventListener('change', async () => {
  await cmd({ do: 'volume', level: Number($('vol').value) });
  volDragging = false;
});
$('mute').onclick = () => cmd({ do: 'volume', mute: !(state && state.volume.muted) });


let appsLoaded = false;
async function loadApps() {
  if (appsLoaded) return;
  const apps = await api('apps');
  const box = $('apps');
  box.textContent = '';
  for (const a of apps) {
    const b = document.createElement('button');
    b.className = 'app';
    const img = document.createElement('img');
    img.loading = 'lazy';
    img.alt = '';
    img.src = '/api/icon?pkg=' + encodeURIComponent(a.pkg) + '&t=' + encodeURIComponent(token);
    const label = document.createElement('span');
    label.textContent = a.label;
    b.append(img, label);
    b.onclick = () => { cmd({ do: 'launch', pkg: a.pkg }); toast(a.label); };
    box.appendChild(b);
  }
  appsLoaded = true;
}


function choiceOrder(s) {
  return s.order || s.labels.map((_, i) => i);
}

function settingRow(s) {
  const box = document.createElement('div');
  box.className = 'setting';
  box.dataset.id = s.id;
  const name = document.createElement('div');
  name.className = 'name';
  name.textContent = s.name;
  box.appendChild(name);
  const choices = document.createElement('div');
  choices.className = 'choices';
  if (s.id === schema.ids.resolution) {
    for (const v of schema.resolutions) choices.appendChild(choiceButton(s.id, v, v === 0 ? 'Auto' : v + '%'));
  } else {
    for (const v of choiceOrder(s)) choices.appendChild(choiceButton(s.id, v, s.labels[v]));
  }
  box.appendChild(choices);
  if (s.notes) {
    const note = document.createElement('div');
    note.className = 'note';
    box.appendChild(note);
  }
  return box;
}

function choiceButton(id, value, label) {
  const b = document.createElement('button');
  b.textContent = label;
  b.dataset.value = value;
  b.onclick = () => cmd({ do: 'vis', setting: id, value });
  return b;
}

function oftenList(title, items) {
  const d = document.createElement('details');
  d.className = 'setting';
  const sum = document.createElement('summary');
  sum.textContent = title;
  d.appendChild(sum);
  for (const it of items) {
    const row = document.createElement('div');
    row.className = 'sub';
    const label = document.createElement('span');
    label.textContent = it.label;
    const sel = document.createElement('select');
    schema.often.forEach((o, i) => {
      const opt = document.createElement('option');
      opt.value = i;
      opt.textContent = o;
      sel.appendChild(opt);
    });
    sel.dataset.kind = it.kind;
    sel.dataset.id = it.id;
    sel.onchange = () => cmd(it.kind === 'shape'
      ? { do: 'shape', k: it.id, often: Number(sel.value) }
      : { do: 'vis', setting: it.id, value: Number(sel.value) });
    row.append(label, sel);
    d.appendChild(row);
  }
  return d;
}

function buildVisualizer() {
  const box = $('vis');
  box.textContent = '';
  for (const section of schema.sections) {
    const h = document.createElement('h2');
    h.textContent = section.name;
    box.appendChild(h);
    for (const id of section.settings) {
      if (id === schema.ids.shapes) {
        box.appendChild(oftenList('Shapes', schema.shapes.map((label, k) => ({ kind: 'shape', id: k, label }))));
      } else {
        box.appendChild(settingRow(schema.settings[id]));
      }
    }
    if (section === schema.sections[schema.sections.length - 1]) {
      box.appendChild(oftenList('Effects', schema.effects.map((id) => ({ kind: 'vis', id, label: schema.settings[id].name }))));
    }
  }
}

function renderVisualizer(vis) {
  if (!schema) return;
  $('visOff').hidden = vis.offered;
  document.querySelectorAll('#vis .setting[data-id]').forEach((row) => {
    const id = Number(row.dataset.id);
    const v = vis.values[id];
    row.querySelectorAll('.choices button').forEach((b) => b.classList.toggle('sel', Number(b.dataset.value) === v));
    const note = row.querySelector('.note');
    if (note) note.textContent = schema.settings[id].notes[v] || '';
  });
  document.querySelectorAll('#vis select').forEach((sel) => {
    const id = Number(sel.dataset.id);
    const v = sel.dataset.kind === 'shape' ? vis.shapes[id] : vis.values[id];
    if (document.activeElement !== sel) sel.value = v;
  });
}

$('visReset').onclick = () => cmd({ do: 'visreset' });


function renderSounds(sounds) {
  const box = $('sounds');
  const key = sounds.join('|');
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  box.textContent = '';
  if (!sounds.length) {
    box.innerHTML = '<p class="muted">No sounds yet. Add some below.</p>';
    return;
  }
  for (const name of sounds) {
    const wrap = document.createElement('div');
    wrap.className = 'sound';
    const play = document.createElement('button');
    play.className = 'play';
    play.textContent = name.replace(/^theme\//, '🎨 ').replace(/\.[a-z0-9]+$/i, '');
    play.onclick = () => cmd({ do: 'sound', name });
    wrap.appendChild(play);
    if (!name.startsWith('theme/')) {
      const del = document.createElement('button');
      del.className = 'del';
      del.textContent = '✕';
      del.onclick = () => { if (confirm('Delete ' + name + '?')) cmd({ do: 'unsound', name }); };
      wrap.appendChild(del);
    }
    box.appendChild(wrap);
  }
}

$('upload').addEventListener('change', async (e) => {
  for (const file of e.target.files) {
    const name = file.name.replace(/[^\w .()-]/g, '_').slice(-80);
    try {
      render(await api('sound?name=' + encodeURIComponent(name), file, true));
      toast('Added ' + name);
    } catch (err) {
      toast(err.message);
    }
  }
  e.target.value = '';
});

$('sayBtn').onclick = () => {
  const text = $('say').value.trim();
  if (!text) return;
  cmd({ do: 'say', text });
  $('say').value = '';
};
$('say').addEventListener('keydown', (e) => { if (e.key === 'Enter') $('sayBtn').click(); });

document.querySelectorAll('[data-sleep]').forEach((b) => {
  b.onclick = () => cmd({ do: 'sleep', minutes: Number(b.dataset.sleep) });
});


function renderThemes(s) {
  const box = $('themes');
  const key = s.themes.join('|') + '#' + s.theme;
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  box.textContent = '';
  if (!s.themes.length) box.innerHTML = '<p class="muted">No themes stored on the TV.</p>';
  for (const name of s.themes) {
    const b = document.createElement('button');
    b.textContent = name;
    b.classList.toggle('sel', name === s.theme);
    b.onclick = () => { cmd({ do: 'theme', name }); toast('Theme ' + name); };
    box.appendChild(b);
  }
}

$('logout').onclick = () => { remember(null); showLogin(); };


function render(s) {
  state = s;
  $('getApp').hidden = !s.app || /wv\)/.test(navigator.userAgent);
  if (!volDragging) {
    $('vol').max = s.volume.max;
    $('vol').value = s.volume.level;
    $('volVal').textContent = s.volume.level;
  }
  $('mute').textContent = s.volume.muted ? '🔇' : '🔊';
  renderVisualizer(s.vis);
  renderSounds(s.sounds);
  renderThemes(s);
  $('sleepMsg').textContent = s.sleepIn ? 'Off in ' + Math.ceil(s.sleepIn / 60) + ' min' : '';
}

async function poll() {
  if (document.hidden) return;
  try { render(await api('state')); } catch (e) {}
}

async function start() {
  $('login').hidden = true;
  $('app').hidden = false;
  try {
    schema = await api('schema');
    buildVisualizer();
    render(await api('state'));
  } catch (e) {
    if (e.message !== 'logged out') toast(e.message);
    return;
  }
  clearInterval(pollTimer);
  pollTimer = setInterval(poll, 4000);
}

document.addEventListener('visibilitychange', poll);

if (token) start();
else showLogin();
