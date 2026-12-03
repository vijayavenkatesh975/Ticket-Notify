'use strict';

const byId = id => document.getElementById(id);
const auth = byId('auth-dialog');
const alertDialog = byId('alert-dialog');
const alertForm = byId('alert-form');
let currentUser, selectedMovie, pendingMovie, csrf, registration = false, mode = 'now';
let providerList = [], movieRequest = 0, locationRequest = 0, theatreRequest = 0;
const channelNames = {EMAIL:'Email', SMS:'SMS', TELEGRAM:'Telegram', PUSH:'Browser push'};
const indianDate = () => new Intl.DateTimeFormat('sv-SE', {timeZone:'Asia/Kolkata'}).format(new Date());
const el = (tag, text, className) => {
  const node = document.createElement(tag);
  if (text) node.textContent = text;
  if (className) node.className = className;
  return node;
};
const action = (label, handler) => {
  const node = el('button', label, 'outline');
  node.type = 'button';
  node.addEventListener('click', async () => {
    node.disabled = true;
    try { await handler(); }
    catch (error) { byId('link-status').textContent = error.message; }
    finally { node.disabled = false; }
  });
  return node;
};
const option = (label, value = label) => new Option(label, value);
const officialLink = (name, url) => {
  const link = el('a', name);
  link.href = url;
  link.target = '_blank';
  link.rel = 'noopener noreferrer';
  return link;
};
async function api(path, {method = 'GET', body} = {}) {
  const headers = new Headers();
  if (method !== 'GET') {
    if (!csrf) csrf = await api('/api/csrf');
    headers.set(csrf.headerName, csrf.token);
  }
  if (body && !(body instanceof URLSearchParams)) {
    headers.set('Content-Type', 'application/json');
    body = JSON.stringify(body);
  }
  const response = await fetch(path, {method, headers, body, cache:'no-store'});
  if (!response.ok) {
    const messages = {400:'Check the fields and try again.',401:'Sign in with valid credentials.',403:'Access denied. Refresh and try again.',409:'An account with this email already exists.',429:'Wait a minute before requesting another code.',503:'This delivery channel is unavailable.'};
    if (response.status === 403) csrf = null;
    throw new Error(messages[response.status] ?? 'The request could not be completed.');
  }
  return response.headers.get('content-type')?.includes('json') ? response.json() : undefined;
}
function showAuth() {
  registration = false;
  byId('auth-form').reset();
  authStatus();
  if (!auth.open) auth.showModal();
}
function authStatus() {
  byId('auth-title').textContent = registration ? 'Create your account' : 'Sign in';
  byId('auth-submit').textContent = registration ? 'Create account' : 'Sign in';
  byId('auth-toggle').textContent = registration ? 'Already registered? Sign in' : 'Create an account';
  byId('auth-status').textContent = registration ? 'Use a password of at least 12 characters.' : '';
  const password = byId('auth-form').elements.password;
  password.autocomplete = registration ? 'new-password' : 'current-password';
  password.minLength = registration ? 12 : 1;
}
byId('auth-toggle').onclick = () => { registration = !registration; authStatus(); };
document.querySelectorAll('dialog .close').forEach(button => button.onclick = () => button.closest('dialog').close());
byId('auth-form').onsubmit = async event => {
  event.preventDefault();
  const form = new FormData(event.currentTarget);
  const submit = byId('auth-submit');
  submit.disabled = true;
  try {
    if (registration) await api('/api/register', {method:'POST', body:Object.fromEntries(form)});
    await api('/api/login', {method:'POST',body:new URLSearchParams(form)});
    csrf = null;
    auth.close();
    await dashboard();
    if (pendingMovie) { const movie = pendingMovie; pendingMovie = null; openAlert(movie); }
  } catch (error) { byId('auth-status').textContent = error.message; }
  finally { submit.disabled = false; }
};
byId('account').onclick = async () => {
  if (!currentUser) { pendingMovie = null; showAuth(); return; }
  try {
    await api('/api/logout', {method:'POST'});
    closeShowtimes();
    csrf = null;
    alertDialog.close();
    await dashboard();
  } catch (error) { byId('link-status').textContent = error.message; }
};
async function movies() {
  const request = ++movieRequest;
  const grid = byId('movies');
  grid.replaceChildren(...Array.from({length:4}, () => el('div', '', 'skeleton')));
  grid.setAttribute('aria-busy','true');
  const status = byId('catalog-status');
  status.textContent = 'Loading films…';
  try {
    const q = byId('query').value.trim();
    const language = byId('catalog-language').value;
    const result = await api('/api/catalog/movies?' + new URLSearchParams({mode,q,language}));
    if (request !== movieRequest) return;
    status.textContent = result.status + ' · ' + result.message;
    grid.replaceChildren(...result.items.map(renderMovie));
    if (!result.items.length) grid.append(el('p', q ? 'No films match your search.' : 'No films match these catalog filters.', 'notice'));
    const backdrop = result.items.find(movie => movie.backdrop)?.backdrop;
    byId('hero').querySelector('.hero-art')?.remove();
    if (backdrop) {
      const art = el('img', '', 'hero-art');
      art.src = backdrop;
      art.alt = '';
      byId('hero').prepend(art);
    }
  } catch (error) {
    if (request === movieRequest) { grid.replaceChildren(); status.textContent = error.message; }
  } finally { if (request === movieRequest) grid.removeAttribute('aria-busy'); }
}
function renderMovie(movie) {
  const card = el('article', '', 'movie');
  const poster = movie.image ? el('img', '', 'poster') : el('div', movie.title, 'poster');
  if (movie.image) { poster.src = movie.image; poster.alt = ''; poster.loading = 'lazy'; }
  const body = el('div', '', 'movie-body');
  const date = /^\d{4}-\d{2}-\d{2}$/.test(movie.date) && Number.isFinite(Date.parse(movie.date)) ? new Intl.DateTimeFormat('en-IN', {day:'numeric', month:'short', year:'numeric', timeZone:'UTC'})
    .format(new Date(movie.date + 'T00:00:00Z')) : '';
  body.append(el('h3', movie.title), el('p', [date, movie.language?.toUpperCase()].filter(Boolean).join(' · ')));
  if (movie.overview) {
    const detail = el('details');
    detail.append(el('summary', 'Synopsis'), el('p', movie.overview));
    body.append(detail);
  }
  body.append(action('Set alert', () => {
    if (currentUser) openAlert(movie);
    else { pendingMovie = movie; showAuth(); }
  }));
  card.append(poster, body);
  return card;
}
byId('catalog-language').onchange = movies;
byId('search').onsubmit = event => { event.preventDefault(); movies(); };
document.querySelectorAll('[data-mode]').forEach(button => button.onclick = () => {
  mode = button.dataset.mode;
  byId('query').value = '';
  document.querySelectorAll('[data-mode]').forEach(tab => tab.setAttribute('aria-pressed', String(tab === button)));
  movies();
});
const languages = ['Any','Hindi','English','Tamil','Telugu','Malayalam','Kannada','Bengali','Marathi','Gujarati','Punjabi','Odia','Assamese'];
const formats = ['Any','2D','3D','IMAX','4DX','Dolby Cinema','Dolby Atmos'];
const seatTypes = ['Any','Standard','Premium','Recliner','Accessible'];
const linked = channel => currentUser?.[({EMAIL:'emailVerified',SMS:'sms',TELEGRAM:'telegram',PUSH:'push'})[channel]];
function checkbox(label, name, value) {
  const row = el('label','', 'check');
  const input = el('input');
  input.type = 'checkbox'; input.name = name; input.value = value;
  row.append(input, document.createTextNode(label));
  return row;
}
function resetTheatres() {
  theatreRequest++;
  byId('theatres').textContent = 'Select a location to find theatres.';
}
function openAlert(movie) {
  locationRequest++;
  selectedMovie = movie;
  alertForm.reset();
  byId('alert-title').textContent = movie.title;
  byId('alert-status').textContent = '';
  byId('location-status').textContent = '';
  byId('location').replaceChildren(option('Find and select a location',''));
  resetTheatres();
  alertForm.elements.showDate.min = indianDate();
  alertForm.elements.showDate.value = indianDate();
  alertForm.elements.language.replaceChildren(...languages.map(value => option(value)));
  alertForm.elements.screeningFormat.replaceChildren(...formats.map(value => option(value)));
  alertForm.elements.seatType.replaceChildren(...seatTypes.map(value => option(value)));
  if (preferredCinemas.size) {
    byId('location-search').value = preferredLocation;
    byId('location').add(option(preferredLocation));
    byId('location').selectedIndex = 1;
    byId('theatres').replaceChildren(...Array.from(preferredCinemas.values(), cinema => {
      const label = checkbox(cinema.name, 'theatres', cinema.id);
      label.firstElementChild.checked = true;
      return label;
    }));
  }
  byId('channels').replaceChildren(...Object.keys(channelNames).filter(linked)
    .map(channel => checkbox(channelNames[channel], 'channels', channel)));
  if (!byId('channels').children.length) byId('channels').textContent = 'In-app history only. Link a channel in My alerts.';
  const simulator = providerList.some(provider => provider.status === 'SIMULATED');
  byId('simulation-label').hidden = !simulator;
  alertForm.elements.simulation.checked = simulator;
  alertForm.elements.simulation.disabled = movie.id < 0;
  alertDialog.showModal();
}
byId('find-location').onclick = async () => {
  const request = ++locationRequest;
  const q = byId('location-search').value.trim();
  const status = byId('location-status');
  byId('location').replaceChildren(option('Select a location',''));
  resetTheatres();
  if (q.length < 2) { status.textContent = 'Enter at least two characters.'; return; }
  status.textContent = 'Finding locations…';
  try {
    const result = await api('/api/catalog/places?' + new URLSearchParams({q}));
    if (request !== locationRequest) return;
    status.textContent = result.status + ' · ' + (result.items.length ? result.message : 'No locations found.');
    for (const item of result.items) byId('location').add(option(item.address === 'Simulation' ? item.name : item.address));
    if (result.items.length === 1) { byId('location').selectedIndex = 1; loadTheatres(); }
  } catch (error) { if (request === locationRequest) status.textContent = error.message; }
};
byId('location').onchange = loadTheatres;
async function loadTheatres() {
  const q = byId('location').value;
  resetTheatres();
  const request = theatreRequest;
  if (!q) return;
  const container = byId('theatres');
  container.textContent = 'Finding theatres…';
  try {
    const result = await api('/api/catalog/places?' + new URLSearchParams({kind:'theatre',q}));
    if (request !== theatreRequest) return;
    byId('location-status').textContent = result.status + ' · ' + result.message;
    container.replaceChildren(...result.items.map(theatre =>
      checkbox(theatre.name, 'theatres', theatre.id)));
    if (!result.items.length) container.textContent = 'No matching theatres found.';
  } catch (error) { if (request === theatreRequest) container.textContent = error.message; }
}
alertForm.onsubmit = async event => {
  event.preventDefault();
  const form = new FormData(alertForm);
  const submit = alertForm.querySelector('button.button');
  const theatres = form.getAll('theatres');
  if (!theatres.length || theatres.length > 10) { byId('alert-status').textContent = 'Select 1–10 theatres.'; return; }
  if (form.get('earliest') > form.get('latest')) { byId('alert-status').textContent = 'The end time must follow the start time.'; return; }
  submit.disabled = true;
  try {
    await api('/api/alerts', {method:'POST',body:{...Object.fromEntries(form),
      theatres, channels:form.getAll('channels'), movieId:selectedMovie.id, movieTitle:selectedMovie.title,
      location:byId('location-search').value.trim(), simulation:alertForm.elements.simulation.checked}});
    alertDialog.close();
    location.hash = 'dashboard';
    await dashboard();
  } catch (error) { byId('alert-status').textContent = error.message; }
  finally { submit.disabled = false; }
};
function row(title, detail, control) {
  const item = el('div', '', 'row');
  const description = el('div');
  description.append(el('strong', title), el('small', detail));
  item.append(description);
  if (control) item.append(control);
  return item;
}
function alertControls(alert) {
  const controls = el('div', '', 'alert-controls');
  controls.append(action('Showtimes', () => openShowtimes(alert)));
  if (alert.active) controls.append(action('Stop', async () => {
    await api('/api/alerts/' + alert.id, {method:'DELETE'});
    await dashboard();
  }));
  return controls;
}
async function dashboard() {
  try { currentUser = await api('/api/me'); }
  catch { currentUser = null; }
  byId('signed-in').hidden = byId('refresh').hidden = !currentUser;
  byId('signed-out').hidden = Boolean(currentUser);
  byId('account').textContent = currentUser ? 'Sign out' : 'Sign in';
  byId('admin').hidden = !currentUser?.admin;
  if (!currentUser) return;
  try {
    const [alerts, history, config] = await Promise.all([api('/api/alerts'),api('/api/notifications'),api('/api/links')]);
    byId('alerts').replaceChildren(...alerts.map(item => row(item.movieTitle,
      [item.active ? 'Active' : 'Stopped', item.simulation ? 'Simulation' : 'Awaiting authorized feed',
        item.location, item.showDate, item.earliest.slice(0,5) + '–' + item.latest.slice(0,5) + ' IST',
        item.language, item.screeningFormat, item.seatType === 'Any' ? 'Any seat' : item.seatType, item.theatres.split('|').length + ' theatres'].join(' · '),
      alertControls(item))));
    if (!alerts.length) byId('alerts').append(el('p','Choose a movie in Discover to set your first alert.','notice'));
    byId('history').replaceChildren(...history.map(item => row(item.message, item.channel + ' · ' + item.status,
      item.booking_url ? officialLink('Open booking',item.booking_url) : null)));
    if (!history.length) byId('history').append(el('p','No matching bookings yet.','notice'));
    renderLinks(config);
    if (currentUser.admin) {
      const admin = await api('/api/admin');
      byId('admin-data').replaceChildren(row('Summary', admin.accounts + ' accounts · ' + admin.alerts + ' alerts'),
        ...admin.providers.map(provider => row(provider.name, provider.status + ' · ' + provider.health)),
        ...admin.delivery.map(result => row(result.status, String(result.total))));
    }
  } catch (error) { byId('alerts').replaceChildren(el('p',error.message,'notice')); }
}
function renderLinks(config) {
  const target = byId('links');
  target.replaceChildren();
  for (const [channel,name] of Object.entries(channelNames)) {
    const configured = {EMAIL:config.email === 'true', SMS:config.sms === 'true',
      TELEGRAM:!!config.telegramBot, PUSH:!!config.pushKey}[channel];
    if (linked(channel)) {
      target.append(row(name, 'Linked', action('Unlink', async () => {
        await api('/api/links/' + channel, {method:'DELETE'}); await dashboard();
      })));
    } else if (!configured) {
      const setup = {EMAIL:'SMTP', SMS:'SMS provider', TELEGRAM:'Telegram bot', PUSH:'Web Push keys'}[channel];
      target.append(row(name,'Unavailable · ' + setup + ' setup required'));
    }
    else if (channel === 'PUSH') target.append(row(name, 'Subscribe on this browser', action('Enable', async () => {
      if (!('serviceWorker' in navigator) || !('PushManager' in window)) throw new Error('This browser does not support web push.');
      const worker = await navigator.serviceWorker.register('/sw.js');
      await navigator.serviceWorker.ready;
      const encoded = config.pushKey.replace(/-/g,'+').replace(/_/g,'/');
      const applicationServerKey = Uint8Array.from(atob(encoded), char => char.charCodeAt(0));
      const subscription = await worker.pushManager.getSubscription() ??
        await worker.pushManager.subscribe({userVisibleOnly:true, applicationServerKey});
      await api('/api/links/push',{method:'PUT',body:subscription.toJSON()});
      await dashboard();
    })));
    else if (channel === 'TELEGRAM') {
      const controls = el('div');
      controls.append(action('Connect Telegram', async () => {
        const result = await api('/api/links/TELEGRAM/start',{method:'POST'});
        controls.replaceChildren(officialLink('Open Telegram and tap Start',result.url));
        byId('link-status').textContent = 'After tapping Start in Telegram, refresh the dashboard.';
      }));
      target.append(row(name,'Connect with the TicketNotify bot',controls));
    } else {
      const controls = el('div');
      const input = el('input');
      if (channel === 'SMS') {
        input.type = 'tel'; input.placeholder = '+91…'; input.setAttribute('aria-label','Indian mobile number');
        controls.append(input);
      }
      controls.append(action('Send code', async () => {
        const result = await api('/api/links/' + channel + '/start',{method:'POST', body:{phone:input.value}});
        byId('link-status').textContent = result.message;
        const code = el('input'); code.placeholder = 'Six-digit code'; code.inputMode = 'numeric'; code.autocomplete = 'one-time-code'; code.setAttribute('aria-label','Verification code');
        controls.replaceChildren(code, action('Confirm', async () => {
          await api('/api/links/' + channel + '/confirm',{method:'POST',body:{code:code.value.trim()}});
          byId('link-status').textContent = name + ' linked.';
          await dashboard();
        }));
      }));
      target.append(row(name,'Verify your destination',controls));
    }
  }
}
byId('refresh').onclick = dashboard;
async function providers() {
  const target = byId('providers');
  try {
    providerList = await api('/api/providers');
    target.replaceChildren(...providerList.map(provider => {
      const card = el('div','','provider');
      card.append(provider.url ? officialLink(provider.name,provider.url) : el('strong',provider.name),
        el('small',provider.status === 'UNSUPPORTED' ? 'Live feed unsupported' : provider.status));
      return card;
    }));
  } catch (error) { target.textContent = error.message; }
}
const availabilityLabels = {
  NOT_OPEN:'Not open', OPEN:'Open', FAST_FILLING:'Filling fast', SOLD_OUT:'Sold out'
};
let showtimeStream;
let showtimeRefresh;
let showtimeRequest = 0;

function closeShowtimes() {
  showtimeRequest++;
  showtimeStream?.close();
  showtimeStream = undefined;
  clearInterval(showtimeRefresh);
  byId('showtimes').hidden = true;
  byId('showtime-cards').replaceChildren();
}

function displayShowtimes(snapshot) {
  clearInterval(showtimeRefresh);
  const badges = [];
  const source = byId('showtime-source');
  source.textContent = {DEMO:'Demo data', LIVE:'Live data', UNAVAILABLE:'Live showtimes not available yet'}[snapshot.source];
  const cards = snapshot.shows.map(show => {
    const pill = el('span', availabilityLabels[show.availability], 'availability ' + show.availability.toLowerCase());
    const theatre = {'demo-central':'Demo Central Cinema','demo-north':'Demo North Screens'}[show.theatre] ?? show.theatre;
    const card = row(theatre, [show.date, show.time.slice(0,5) + ' IST', show.language, show.format, show.seatTypes?.length ? show.seatTypes.join(', ') : 'Seat types unavailable', show.provider].join(' · '), pill);
    const clock = el('small');
    card.firstElementChild.append(clock);
    badges.push(() => {
      const seconds = Math.max(0, Math.floor((Date.now() - Date.parse(show.updatedAt)) / 1000));
      const age = seconds < 60 ? 'just now' : Math.floor(seconds / 60) + ' min ago';
      const stale = seconds >= snapshot.staleAfterSeconds;
      clock.textContent = 'Updated ' + age + (stale ? ' · Last known status' : '');
      pill.classList.toggle('stale', stale);
      return stale;
    });
    return card;
  });
  byId('showtime-cards').replaceChildren(...cards);
  if (!cards.length) byId('showtime-cards').append(el('p', snapshot.source === 'DEMO'
    ? 'Waiting for the simulator to check your theatres.' : 'Your alert is saved. Matching showtimes will appear here when a provider feed becomes available.', 'notice'));
  const updateClocks = () => {
    const stale = badges.map(update => update()).some(Boolean);
    if (snapshot.source === 'LIVE') source.textContent = stale ? 'Last known data' : 'Live data';
  };
  updateClocks();
  if (badges.length) showtimeRefresh = setInterval(updateClocks, 1000);
}

async function openShowtimes(alert) {
  closeShowtimes();
  const request = showtimeRequest;
  const panel = byId('showtimes');
  const connection = byId('showtime-connection');
  byId('showtime-title').textContent = alert.movieTitle + ' showtimes';
  byId('showtime-source').textContent = '';
  connection.textContent = 'Loading showtimes…';
  panel.hidden = false;
  location.hash = 'showtimes';
  const url = '/api/alerts/' + alert.id + '/showtimes';
  try {
    const current = await api(url);
    if (request !== showtimeRequest) return;
    displayShowtimes(current);
    const stream = new EventSource(url + '/stream');
    showtimeStream = stream;
    stream.onopen = () => { if (request === showtimeRequest) connection.textContent = 'Updates connected'; };
    stream.addEventListener('showtimes', event => {
      if (request === showtimeRequest) displayShowtimes(JSON.parse(event.data));
    });
    stream.onerror = () => {
      if (request !== showtimeRequest) return;
      connection.textContent = stream.readyState === EventSource.CLOSED
        ? 'Updates disconnected. Open Showtimes again to reconnect.' : 'Reconnecting to updates…';
    };
  } catch (error) {
    if (request === showtimeRequest) connection.textContent = error.message;
  }
}
byId('close-showtimes').onclick = () => { closeShowtimes(); location.hash = 'dashboard'; };


const preferredCinemas = new Map();
let preferredLocation = '';
let cinemaSearchRequest = 0;
const cinemaStatus = byId('cinema-status');

function appendMapLink(container, cinema) {
  if (!cinema.mapUrl) return;
  try {
    const url = new URL(cinema.mapUrl);
    if (url.protocol === 'https:' && ['maps.google.com','www.google.com','maps.app.goo.gl'].includes(url.hostname))
      container.append(officialLink('View on map', url.href));
  } catch { /* The discovery result can omit an invalid map link. */ }
}

async function findNearbyCinemas(query, location, request) {
  try {
    const result = await api('/api/catalog/places?' + new URLSearchParams({kind:'theatre', ...query}));
    if (request !== cinemaSearchRequest) return;
    preferredLocation = location;
    cinemaStatus.textContent = result.status + ' · ' + result.message
      + (result.items.length ? '' : ' No cinemas found for this search.');
    byId('cinema-results').replaceChildren(...result.items.map(cinema => {
      const card = el('div', '', 'cinema-card');
      const choice = checkbox(cinema.name, 'preferred-cinema', cinema.id);
      choice.firstElementChild.onchange = event => {
        if (!event.target.checked) preferredCinemas.delete(cinema.id);
        else if (preferredCinemas.size < 10) preferredCinemas.set(cinema.id, cinema);
        else {
          event.target.checked = false;
          cinemaStatus.textContent = 'Choose at most ten cinemas for your next alert.';
          return;
        }
        cinemaStatus.textContent = result.status + ' · ' + result.message + ' ' + preferredCinemas.size + ' selected.';
      };
      card.append(choice, el('small', cinema.address));
      appendMapLink(card, cinema);
      return card;
    }));
  } catch (error) {
    if (request === cinemaSearchRequest) cinemaStatus.textContent = error.message;
  }
}
function startCinemaSearch() {
  preferredCinemas.clear();
  byId('cinema-results').replaceChildren();
  cinemaStatus.textContent = 'Finding cinemas…';
  return ++cinemaSearchRequest;
}
byId('cinema-search').onsubmit = event => {
  event.preventDefault();
  const q = byId('cinema-area').value.trim();
  if (q.length < 2) return;
  findNearbyCinemas({q}, q, startCinemaSearch());
};
byId('use-location').onclick = () => {
  if (!navigator.geolocation) {
    cinemaStatus.textContent = 'Location access is unavailable. Enter a city or neighbourhood.';
    return;
  }
  const request = startCinemaSearch();
  cinemaStatus.textContent = 'Waiting for location permission…';
  navigator.geolocation.getCurrentPosition(({coords}) => {
    if (request !== cinemaSearchRequest) return;
    findNearbyCinemas({q:'Near me',lat:coords.latitude.toFixed(3),lon:coords.longitude.toFixed(3)},
      'Nearby cinemas', request);
  }, () => {
    if (request === cinemaSearchRequest) cinemaStatus.textContent = 'Could not get your location. Enter a city or neighbourhood instead.';
  }, {timeout:10000,maximumAge:300000});
};
byId('time-slot').onchange = event => {
  if (!event.target.value) return;
  const [earliest,latest] = event.target.value.split(',');
  alertForm.elements.earliest.value = earliest;
  alertForm.elements.latest.value = latest;
};
for (const name of ['earliest','latest']) alertForm.elements[name].addEventListener('input', () => {
  byId('time-slot').value = '';
});
byId('open-notification-settings').onclick = () => {
  alertDialog.close();
  location.hash = 'notification-settings';
};


providers();
movies();
dashboard();
