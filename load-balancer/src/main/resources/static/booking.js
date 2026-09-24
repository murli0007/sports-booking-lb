const byId = (id) => document.getElementById(id);
const venueNames = {
  'arun-jaitley': 'Arun Jaitley Stadium',
  'city-arena': 'City Football Arena',
  'riverside-complex': 'Riverside Sports Complex',
};
let selectedTime = '';
let availabilitySequence = 0;
let toastHandle;

async function requestJson(url, options = {}) {
  const response = await fetch(url, {
    headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
    ...options,
  });
  let payload = {};
  try { payload = await response.json(); } catch (_) { /* Empty/non-JSON error response */ }
  if (!response.ok) throw new Error(payload.message || `The request failed (${response.status}).`);
  return payload;
}

function localDate(date) {
  const adjusted = new Date(date.getTime() - date.getTimezoneOffset() * 60_000);
  return adjusted.toISOString().slice(0, 10);
}

function showToast(text) {
  const toast = byId('booking-toast');
  toast.textContent = text;
  toast.classList.add('visible');
  clearTimeout(toastHandle);
  toastHandle = setTimeout(() => toast.classList.remove('visible'), 2800);
}

function updateConfirmState() {
  byId('confirm-booking').disabled = !(byId('venue-select').value && byId('booking-date').value && selectedTime && byId('customer-name').value.trim());
}

async function loadAvailability() {
  const venueId = byId('venue-select').value;
  const date = byId('booking-date').value;
  const list = byId('time-slots');
  const token = ++availabilitySequence;
  selectedTime = '';
  updateConfirmState();
  if (!venueId || !date) {
    list.innerHTML = '<div class="slot-placeholder">Pick a venue and date to see live availability.</div>';
    byId('slot-count').textContent = 'Choose a venue and date';
    return;
  }
  list.innerHTML = '<div class="slot-placeholder">Checking live availability…</div>';
  try {
    const slots = await requestJson(`/api/bookings/availability?venueId=${encodeURIComponent(venueId)}&date=${encodeURIComponent(date)}`);
    if (token !== availabilitySequence) return;
    list.replaceChildren();
    slots.forEach((slot) => {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = `time-slot${slot.booked ? ' unavailable' : ''}`;
      button.disabled = slot.booked;
      button.innerHTML = `<span>${escapeText(slot.time)}</span><small>${slot.booked ? 'RESERVED' : '2 HOUR SESSION'}</small>`;
      if (!slot.booked) button.addEventListener('click', () => {
        document.querySelectorAll('.time-slot').forEach((node) => node.classList.remove('selected'));
        button.classList.add('selected');
        selectedTime = slot.time;
        updateConfirmState();
      });
      list.appendChild(button);
    });
    const open = slots.filter((slot) => !slot.booked).length;
    byId('slot-count').textContent = `${open} of ${slots.length} available`;
  } catch (error) {
    if (token !== availabilitySequence) return;
    list.innerHTML = `<div class="slot-placeholder error-copy">${escapeText(error.message)} Try refreshing availability.</div>`;
    byId('slot-count').textContent = 'Unavailable';
  }
}

async function confirmBooking() {
  const button = byId('confirm-booking');
  const message = byId('booking-message');
  const payload = {
    venueId: byId('venue-select').value,
    date: byId('booking-date').value,
    time: selectedTime,
    customerName: byId('customer-name').value.trim(),
  };
  if (!payload.venueId || !payload.date || !payload.time || !payload.customerName) return;
  button.disabled = true;
  button.querySelector('span').textContent = 'Routing your booking…';
  message.className = 'booking-message';
  message.replaceChildren();
  document.querySelector('.booking-form-card').classList.add('routing');
  try {
    const booking = await requestJson('/api/bookings', { method: 'POST', body: JSON.stringify(payload) });
    message.className = 'booking-message confirmed';
    message.innerHTML = `<div class="confirmation-icon">✓</div><div><strong>You’re booked, ${escapeText(booking.customerName)}!</strong><p>${escapeText(booking.venue)} · ${escapeText(booking.date)} at ${escapeText(booking.time)}</p><small>CONFIRMATION ${escapeText(booking.bookingId)} &nbsp;·&nbsp; ROUTED BY ${escapeText(booking.server)} &nbsp;·&nbsp; ${escapeText(booking.latencyMs)} MS</small></div>`;
    selectedTime = '';
    await loadAvailability();
    showToast(`Slot confirmed through ${booking.server}`);
    refreshNetworkStatus();
  } catch (error) {
    message.className = 'booking-message error-message';
    message.textContent = error.message;
    showToast(error.message);
    await loadAvailability();
  } finally {
    document.querySelector('.booking-form-card').classList.remove('routing');
    button.querySelector('span').textContent = 'Confirm booking';
    updateConfirmState();
  }
}

function escapeText(value) {
  return String(value).replace(/[&<>"']/g, (char) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
}

async function refreshNetworkStatus() {
  try {
    const [servers, metrics, config] = await Promise.all([
      requestJson('/api/servers'), requestJson('/api/metrics'), requestJson('/api/config'),
    ]);
    const activeServers = servers.filter((server) => server.status !== 'SCALED_DOWN');
    const up = activeServers.filter((server) => server.status === 'HEALTHY').length;
    byId('hero-network-state').textContent = up === activeServers.length ? 'ALL SERVERS ONLINE' : `${up} OF ${activeServers.length} ONLINE`;
    activeServers.slice(0, 3).forEach((server, index) => {
      const node = byId(`hero-health-${index + 1}`);
      if (node) { node.classList.toggle('server-down', server.status !== 'HEALTHY'); node.title = server.status; }
    });
    byId('hero-request-count').textContent = new Intl.NumberFormat().format(metrics.totalRequests || 0);
    const strategy = config.algorithm === 'AUTO'
      ? `auto · ${config.effectiveAlgorithm.replaceAll('_', ' ').toLowerCase()}`
      : config.algorithm.replaceAll('_', ' ').toLowerCase();
    byId('venue-live-text').textContent = `${activeServers.length} booking servers · ${strategy}`;
  } catch (_) {
    byId('hero-network-state').textContent = 'NETWORK OFFLINE';
    byId('venue-live-text').textContent = 'Booking network is starting';
  }
}

document.querySelectorAll('.venue-book-button').forEach((button) => button.addEventListener('click', () => {
  byId('venue-select').value = button.dataset.venue;
  byId('booking-message').textContent = '';
  loadAvailability();
  byId('booking').scrollIntoView({ behavior: 'smooth', block: 'start' });
}));
byId('venue-select').addEventListener('change', loadAvailability);
byId('booking-date').addEventListener('change', loadAvailability);
byId('customer-name').addEventListener('input', updateConfirmState);
byId('confirm-booking').addEventListener('click', confirmBooking);
byId('mobile-menu').addEventListener('click', () => document.querySelector('.sportx-nav-links').classList.toggle('mobile-open'));

const today = localDate(new Date());
const latest = new Date(); latest.setDate(latest.getDate() + 90);
byId('booking-date').min = today;
byId('booking-date').max = localDate(latest);
const tomorrow = new Date(); tomorrow.setDate(tomorrow.getDate() + 1);
byId('booking-date').value = localDate(tomorrow);
refreshNetworkStatus();
setInterval(refreshNetworkStatus, 4000);
