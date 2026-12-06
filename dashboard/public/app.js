const loginPanel = document.querySelector('#login');
const dashboard = document.querySelector('#dashboard');
const loginForm = document.querySelector('#login-form');
const loginError = document.querySelector('#login-error');
const toast = document.querySelector('#toast');
const titles = {
  overview: ['VISTA GENERAL', 'Resumen del servidor'],
  tournaments: ['COMPETICIÓN', 'Torneos'],
  arenas: ['INFRAESTRUCTURA', 'Arenas'],
  configuration: ['SERVIDOR', 'Configuración'],
  leaderboard: ['RENDIMIENTO', 'Clasificación']
};
let currentSnapshot;
let socket;
let reconnectDelay = 1000;
let reconnectTimer;
let fallbackTimer;
let toastTimer;

document.addEventListener('DOMContentLoaded', initialize);
document.querySelector('#navigation').addEventListener('click', (event) => {
  const button = event.target.closest('[data-view]');
  if (button) showView(button.dataset.view);
});
document.querySelector('#refresh').addEventListener('click', () => void refreshSnapshot());
document.querySelector('#logout').addEventListener('click', () => void logout());
loginForm.addEventListener('submit', (event) => void login(event));
document.querySelector('#create-tournament').addEventListener('submit', (event) => void createTournament(event));
document.querySelector('#configuration-form').addEventListener('submit', (event) => void saveConfiguration(event));
document.querySelector('#leaderboard-form').addEventListener('submit', (event) => void loadLeaderboard(event));
document.querySelector('#tournaments').addEventListener('click', (event) => void handleAdminAction(event, 'tournament'));
document.querySelector('#arenas').addEventListener('click', (event) => void handleAdminAction(event, 'arena'));
document.querySelector('#arenas').addEventListener('submit', (event) => void saveArenaCompatibility(event));

async function initialize() {
  try {
    const session = await request('/api/session');
    showAuthenticated(Boolean(session.authenticated));
  } catch {
    showLogin('No se pudo conectar con el panel. Vuelve a intentarlo.');
  }
}

async function login(event) {
  event.preventDefault();
  loginError.textContent = '';
  const password = new FormData(loginForm).get('password');
  try {
    await request('/api/login', {
      method: 'POST',
      body: JSON.stringify({ password })
    });
    loginForm.reset();
    showAuthenticated(true);
  } catch {
    loginError.textContent = 'Acceso rechazado o servicio no disponible.';
  }
}

async function logout() {
  try {
    await request('/api/logout', { method: 'POST', body: '{}' });
  } catch {
    showToast('No se pudo cerrar la sesión en el servidor.');
  }
  stopLive();
  showLogin('');
}

function showAuthenticated(authenticated) {
  loginPanel.hidden = authenticated;
  dashboard.hidden = !authenticated;
  if (!authenticated) {
    showLogin('');
    return;
  }
  void refreshSnapshot();
  connectLive();
  fallbackTimer = setInterval(() => {
    if (!socket || socket.readyState !== WebSocket.OPEN) void refreshSnapshot();
  }, 15000);
}

function showLogin(message) {
  loginPanel.hidden = false;
  dashboard.hidden = true;
  loginError.textContent = message;
}

function showView(name) {
  for (const section of document.querySelectorAll('.view')) {
    section.hidden = section.id !== `view-${name}`;
  }
  for (const link of document.querySelectorAll('.nav-link')) {
    link.classList.toggle('active', link.dataset.view === name);
  }
  document.querySelector('#page-eyebrow').textContent = titles[name][0];
  document.querySelector('#page-title').textContent = titles[name][1];
}

async function refreshSnapshot() {
  try {
    const snapshot = await request('/api/panel?resource=snapshot');
    applySnapshot(snapshot);
    setConnection(true, 'Conectado');
  } catch {
    setConnection(false, 'Sin conexión');
    showToast('No se pudo obtener el estado actual.');
  }
}

function applySnapshot(snapshot) {
  currentSnapshot = snapshot;
  const server = snapshot.server || {};
  const arenas = snapshot.arenas || [];
  const tournaments = snapshot.tournaments || [];
  const available = arenas.filter((arena) => arena.status === 'AVAILABLE').length;
  const active = tournaments.filter((tournament) => ['running', 'paused'].includes(tournament.status)).length;
  text('#metric-online', `${server.online ?? 0}`);
  text('#metric-capacity', `de ${server.maxPlayers ?? '—'} espacios`);
  text('#metric-arenas', `${available}`);
  text('#metric-tournaments', `${active}`);
  text('#metric-version', server.pluginVersion || '—');
  text('#metric-server', server.version || 'Paper');
  renderPlayers(server.players || []);
  renderServerDetails(server);
  renderTournaments(tournaments);
  renderArenas(arenas);
  renderConfiguration(snapshot.configuration || {});
  renderKits(snapshot.kits || []);
  text('#updated-at', `Actualizado ${new Date(snapshot.capturedAt || Date.now()).toLocaleTimeString('es-ES')}`);
}

function renderPlayers(players) {
  const container = document.querySelector('#players');
  container.replaceChildren();
  if (players.length === 0) {
    container.textContent = 'No hay jugadores conectados.';
    container.classList.add('empty-state');
    return;
  }
  container.classList.remove('empty-state');
  for (const player of players) {
    const row = element('div', 'player-row');
    const avatar = element('span', 'avatar', initials(player.name));
    const details = element('div');
    details.append(element('div', 'player-name', player.name));
    details.append(element('div', 'player-id', player.id));
    row.append(avatar, details);
    container.append(row);
  }
}

function renderServerDetails(server) {
  const list = document.querySelector('#server-details');
  list.replaceChildren();
  addDefinition(list, 'Nombre', server.name || 'PracticeTournament');
  addDefinition(list, 'Versión Paper', server.version || '—');
  addDefinition(list, 'Jugadores máximos', String(server.maxPlayers ?? '—'));
  addDefinition(list, 'Kits habilitados', String(currentSnapshot?.kits?.length ?? 0));
  addDefinition(list, 'Tornejos cargados', currentSnapshot?.tournamentsLoaded ? 'Sí' : 'Cargando');
}

function renderTournaments(tournaments) {
  const container = document.querySelector('#tournaments');
  container.replaceChildren();
  if (!currentSnapshot?.tournamentsLoaded) {
    setEmpty(container, 'Cargando los torneos guardados…');
    return;
  }
  if (tournaments.length === 0) {
    setEmpty(container, 'No hay torneos. Puedes crear uno arriba.');
    return;
  }
  container.classList.remove('empty-state');
  for (const tournament of tournaments) {
    const card = element('article', 'admin-card');
    const head = element('div', 'admin-card-head');
    const title = element('div');
    title.append(element('h3', '', tournament.name));
    title.append(element('div', 'meta',
      `${tournament.kit} · ${tournament.participants.length} participantes`));
    head.append(title, badge(tournament.status));
    card.append(head);
    const actions = element('div', 'actions');
    if (tournament.status === 'open') {
      actions.append(actionButton('Iniciar', 'start', tournament.name, 'primary'));
    }
    if (tournament.status === 'paused') {
      actions.append(actionButton('Reanudar', 'resume', tournament.name, 'primary'));
    }
    if (['open', 'paused'].includes(tournament.status)) {
      actions.append(actionButton('Cancelar', 'cancel', tournament.name, 'danger'));
    }
    card.append(actions);
    const details = element('details', 'details');
    details.append(element('summary', '', `Participantes y cuadro (${tournament.participants.length})`));
    const list = element('ul');
    for (const participant of tournament.participants) {
      list.append(element('li', '', `#${participant.seed} ${participant.name} · ${participant.status}`));
    }
    for (let index = 0; index < tournament.rounds.length; index++) {
      details.append(element('p', 'meta', `Ronda ${index + 1}`));
      const roundList = element('ul');
      for (const match of tournament.rounds[index].matches) {
        const second = match.playerTwo || 'Pase';
        const winner = match.winner ? ` · ganador: ${match.winner}` : ` · ${match.status}`;
        roundList.append(element('li', '', `${match.playerOne} vs ${second}${winner}`));
      }
      details.append(roundList);
    }
    details.append(list);
    card.append(details);
    container.append(card);
  }
}

function renderArenas(arenas) {
  const container = document.querySelector('#arenas');
  container.replaceChildren();
  if (arenas.length === 0) {
    setEmpty(container, 'No hay arenas configuradas.');
    return;
  }
  container.classList.remove('empty-state');
  for (const arena of arenas) {
    const card = element('article', 'admin-card');
    const head = element('div', 'admin-card-head');
    const title = element('div');
    title.append(element('h3', '', arena.id));
    const spawnSummary = Object.entries(arena.spawnCounts || {})
      .map(([team, count]) => `Equipo ${team}: ${count}`).join(' · ') || 'Sin apariciones';
    title.append(element('div', 'meta',
      `${arena.world} · ${arena.modes.join(', ') || 'todos los modos'} · ${arena.kits.join(', ') || 'todos los kits'}`));
    title.append(element('div', 'meta', spawnSummary));
    head.append(title, badge(arena.status.toLowerCase()));
    card.append(head);
    const busy = ['RESERVED', 'IN_USE', 'RESETTING'].includes(arena.status);
    const actions = element('div', 'actions');
    actions.append(actionButton(arena.enabled ? 'Deshabilitar' : 'Habilitar',
      arena.enabled ? 'disable' : 'enable', arena.id, 'secondary', busy));
    actions.append(actionButton('Restaurar arena', 'reset', arena.id, 'danger', busy));
    card.append(actions);
    const form = element('form', 'compat-form');
    form.dataset.arenaId = arena.id;
    form.append(inputField('Modalidades (coma o *)', 'modes', arena.modes.join(',') || '*'));
    form.append(inputField('Kits (coma o *)', 'kits', arena.kits.join(',') || '*'));
    const submit = element('button', 'button secondary small', 'Guardar compatibilidad');
    submit.type = 'submit';
    submit.disabled = busy;
    form.append(submit);
    card.append(form);
    container.append(card);
  }
}

function renderConfiguration(configuration) {
  const form = document.querySelector('#configuration-form');
  for (const [key, value] of Object.entries(configuration)) {
    const input = form.elements.namedItem(key);
    if (input) input.value = value;
  }
}

function renderKits(kits) {
  const select = document.querySelector('#tournament-kit');
  const selected = select.value;
  select.replaceChildren();
  for (const kit of kits) {
    const option = element('option', '', kit);
    option.value = kit;
    select.append(option);
  }
  if (kits.includes(selected)) select.value = selected;
}

async function createTournament(event) {
  event.preventDefault();
  const values = new FormData(event.currentTarget);
  await runAction('createTournament', { name: values.get('name'), kit: values.get('kit') },
    'Solicitud de creación enviada.');
  event.currentTarget.reset();
}

async function handleAdminAction(event, operation) {
  const button = event.target.closest('[data-action]');
  if (!button) return;
  const action = button.dataset.action;
  if (action === 'cancel' && !window.confirm(`¿Cancelar el torneo "${button.dataset.id}"?`)) return;
  if (action === 'reset' && !window.confirm(`¿Restaurar la arena "${button.dataset.id}"?`)) return;
  await runAction(operation, { action, name: button.dataset.id, id: button.dataset.id },
    'Operación enviada al servidor.');
}

async function saveArenaCompatibility(event) {
  event.preventDefault();
  const form = event.target.closest('form[data-arena-id]');
  if (!form) return;
  const values = new FormData(form);
  await runAction('arenaCompatibility', {
    id: form.dataset.arenaId,
    modes: splitList(values.get('modes')),
    kits: splitList(values.get('kits'))
  }, 'Compatibilidad de arena actualizada.');
}

async function saveConfiguration(event) {
  event.preventDefault();
  const form = event.currentTarget;
  const entries = [...new FormData(form).entries()];
  for (const [key, rawValue] of entries) {
    const value = Number(rawValue);
    if (!Number.isInteger(value)) {
      showToast('Introduce un número entero válido.');
      return;
    }
    try {
      await request('/api/panel', {
        method: 'POST',
        body: JSON.stringify({ operation: 'configuration', key, value })
      });
    } catch {
      showToast(`No se pudo guardar ${key}.`);
      return;
    }
  }
  showToast('Configuración guardada. Reinicia el servidor para aplicarla.');
  await refreshSnapshot();
}

async function loadLeaderboard(event) {
  event.preventDefault();
  const values = new FormData(event.currentTarget);
  const query = new URLSearchParams({
    resource: 'leaderboard',
    mode: values.get('mode'),
    kit: values.get('kit').trim(),
    limit: '50'
  });
  const container = document.querySelector('#leaderboard');
  try {
    const entries = await request(`/api/panel?${query}`);
    renderLeaderboard(container, entries);
  } catch {
    setEmpty(container, 'No se pudo cargar la clasificación.');
  }
}

function renderLeaderboard(container, entries) {
  container.replaceChildren();
  if (entries.length === 0) {
    setEmpty(container, 'Todavía no hay resultados para mostrar.');
    return;
  }
  container.classList.remove('empty-state');
  const table = element('table');
  const head = element('thead');
  const heading = element('tr');
  for (const label of ['#', 'Jugador', 'Victorias', 'Derrotas', 'Bajas', 'Muertes', 'Rating']) {
    heading.append(element('th', '', label));
  }
  head.append(heading);
  table.append(head);
  const body = element('tbody');
  entries.forEach((entry, index) => {
    const row = element('tr');
    for (const value of [
      index + 1, entry.lastKnownName, entry.wins, entry.losses, entry.kills, entry.deaths, entry.rating
    ]) row.append(element('td', '', String(value ?? '—')));
    body.append(row);
  });
  table.append(body);
  container.append(table);
}

async function runAction(operation, data, message) {
  try {
    await request('/api/panel', {
      method: 'POST',
      body: JSON.stringify({ operation, ...data })
    });
    showToast(message);
    window.setTimeout(() => void refreshSnapshot(), 900);
  } catch {
    showToast('No se pudo ejecutar la operación. Revisa el estado y vuelve a intentarlo.');
  }
}

function connectLive() {
  if (dashboard.hidden) return;
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  socket = new WebSocket(`${protocol}//${window.location.host}/api/live`);
  socket.addEventListener('open', () => {
    reconnectDelay = 1000;
    setConnection(true, 'En vivo');
  });
  socket.addEventListener('message', (event) => {
    try {
      const payload = JSON.parse(event.data);
      if (payload.type === 'snapshot') {
        applySnapshot(payload.data);
        setConnection(true, 'En vivo');
      } else if (payload.type === 'error') {
        setConnection(false, 'API sin respuesta');
      }
    } catch {
      setConnection(false, 'Datos inválidos');
    }
  });
  socket.addEventListener('close', scheduleReconnect);
  socket.addEventListener('error', () => socket.close());
}

function scheduleReconnect() {
  if (dashboard.hidden || reconnectTimer) return;
  setConnection(false, 'Reconectando…');
  reconnectTimer = setTimeout(() => {
    reconnectTimer = undefined;
    reconnectDelay = Math.min(30000, reconnectDelay * 2);
    connectLive();
  }, reconnectDelay + Math.random() * 500);
}

function stopLive() {
  if (reconnectTimer) clearTimeout(reconnectTimer);
  if (fallbackTimer) clearInterval(fallbackTimer);
  reconnectTimer = undefined;
  fallbackTimer = undefined;
  if (socket) socket.close();
  socket = undefined;
}

async function request(path, options = {}) {
  const response = await fetch(path, {
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
    ...options
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    if (response.status === 401 && !path.includes('/api/login')) {
      stopLive();
      showLogin('Tu sesión terminó. Vuelve a iniciar sesión.');
    }
    throw new Error(body.error || 'request_failed');
  }
  return body;
}

function inputField(label, name, value) {
  const wrapper = element('label', '', label);
  const input = element('input');
  input.name = name;
  input.value = value;
  input.maxLength = 256;
  wrapper.append(input);
  return wrapper;
}

function actionButton(label, action, id, style = 'secondary', disabled = false) {
  const button = element('button', `button small ${style}`, label);
  button.type = 'button';
  button.dataset.action = action;
  button.dataset.id = id;
  button.disabled = disabled;
  return button;
}

function badge(status) {
  return element('span', `badge ${status}`, status.replaceAll('_', ' '));
}

function addDefinition(list, label, value) {
  list.append(element('dt', '', label), element('dd', '', value));
}

function setEmpty(container, message) {
  container.replaceChildren();
  container.classList.add('empty-state');
  container.textContent = message;
}

function element(tag, className = '', value) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (value !== undefined) node.textContent = value;
  return node;
}

function text(selector, value) {
  document.querySelector(selector).textContent = value;
}

function initials(name) {
  return (name || '?').slice(0, 2).toUpperCase();
}

function splitList(value) {
  const raw = String(value).trim();
  if (raw === '*' || raw.toLowerCase() === 'todos') return ['*'];
  return raw.split(',').map((part) => part.trim()).filter(Boolean);
}

function setConnection(connected, label) {
  document.querySelector('#connection-dot').className =
    `connection-dot ${connected ? 'online' : 'offline'}`;
  text('#connection-label', label);
}

function showToast(message) {
  toast.textContent = message;
  toast.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.remove('show'), 3200);
}
