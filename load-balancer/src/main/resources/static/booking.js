const byId = (id) => document.getElementById(id);

let currentSport = 'cricket';
let currentVenue = 'arun-jaitley';
let currentDate = '';
let currentTime = '07:00 - 09:00';
let selectedSeats = new Set();
let seatDataMap = new Map();
let toastHandle;
let availabilitySequence = 0;
let availabilityLoaded = false;
let networkRefreshing = false;

const SPORTS_DATA = {
  'cricket': { id: 'cricket', venueId: 'arun-jaitley', name: 'Arun Jaitley Cricket Stadium', location: 'New Delhi', sport: 'Cricket', icon: '🏏', pitch: '🏏 CRICKET PITCH & 22-YARD STRIP' },
  'football': { id: 'football', venueId: 'city-arena', name: 'City Football Arena', location: 'Mumbai', sport: 'Football', icon: '⚽', pitch: '⚽ REGULATION FOOTBALL PITCH' },
  'tennis': { id: 'tennis', venueId: 'grand-tennis', name: 'Grand Tennis Arena', location: 'Bengaluru', sport: 'Tennis', icon: '🎾', pitch: '🎾 HARDCOURT CENTER STAGE' },
  'basketball': { id: 'basketball', venueId: 'indoor-arena', name: 'Indoor Basketball Arena', location: 'Hyderabad', sport: 'Basketball', icon: '🏀', pitch: '🏀 INDOOR BASKETBALL HARDWOOD COURT' },
  'badminton': { id: 'badminton', venueId: 'smash-complex', name: 'Smash Badminton Complex', location: 'Pune', sport: 'Badminton', icon: '🏸', pitch: '🏸 OLYMPIC BADMINTON COURT 1' },
};

const DEFAULT_TIERS = [
  { row: 'A', name: '🌟 VIP Box (₹1,200)', price: 1200 },
  { row: 'B', name: '🥇 Premium Stand (₹800)', price: 800 },
  { row: 'C', name: '🥈 Club Tier (₹600)', price: 600 },
  { row: 'D', name: '🎟️ Standard Stand (₹400)', price: 400 },
];

function initDefaultSeats() {
  DEFAULT_TIERS.forEach(tier => {
    for (let i = 1; i <= 10; i++) {
      const id = `${tier.row}${i}`;
      if (!seatDataMap.has(id)) {
        seatDataMap.set(id, {
          id: id,
          row: tier.row,
          number: i,
          category: tier.name.replace(/^[^\w]+/, '').split('(')[0].trim(),
          price: tier.price,
          booked: false
        });
      }
    }
  });
}

async function requestJson(url, options = {}) {
  const response = await fetch(url, {
    ...options,
    headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
  });
  let payload = {};
  try { payload = await response.json(); } catch (_) {}
  if (!response.ok) throw new Error(payload.message || payload.error || `Request failed (${response.status})`);
  return payload;
}

function showToast(text) {
  const toast = byId('booking-toast');
  if (!toast) return;
  toast.textContent = text;
  toast.classList.add('visible');
  clearTimeout(toastHandle);
  toastHandle = setTimeout(() => toast.classList.remove('visible'), 3500);
}

function setBookingStatusBanner(mode, text) {
  const banner = byId('booking-status-banner');
  const label = byId('booking-status-text');
  const retryBtn = byId('booking-retry-btn');
  if (!banner || !label) return;
  if (mode === 'none') {
    banner.style.display = 'none';
    return;
  }
  banner.className = mode === 'error' ? 'booking-status-banner' : 'booking-status-banner loading';
  label.textContent = text;
  if (retryBtn) retryBtn.style.display = mode === 'error' ? 'inline-block' : 'none';
  banner.style.display = 'flex';
}

function localDate(date) {
  const adjusted = new Date(date.getTime() - date.getTimezoneOffset() * 60_000);
  return adjusted.toISOString().slice(0, 10);
}

function selectSport(sportKey, preserveSelection = false) {
  const data = SPORTS_DATA[sportKey] || SPORTS_DATA['cricket'];
  currentSport = data.id;
  currentVenue = data.venueId;

  document.querySelectorAll('.sport-chip-btn').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.sport === sportKey);
  });

  const venueSelect = byId('venue-select');
  if (venueSelect) venueSelect.value = currentVenue;

  const stageLabel = byId('court-stage-label');
  if (stageLabel) stageLabel.textContent = data.pitch;

  const venueTitle = byId('selected-venue-title');
  if (venueTitle) venueTitle.textContent = `${data.icon} ${data.name} · ${data.location}`;

  if (!preserveSelection) {
    selectedSeats.clear();
  }

  updateSelectionBar();
  loadIntervalsAndSeats();
}

async function loadIntervalsAndSeats() {
  const dateInput = byId('booking-date');
  if (dateInput && dateInput.value) {
    currentDate = dateInput.value;
  }
  if (!currentDate) {
    currentDate = localDate(new Date());
    if (dateInput) dateInput.value = currentDate;
  }

  const token = ++availabilitySequence;
  const intervalsContainer = byId('time-intervals-container');
  setBookingStatusBanner('loading', 'Checking live slot availability…');

  try {
    const intervals = await requestJson(`/api/bookings/availability?venueId=${encodeURIComponent(currentVenue)}&date=${encodeURIComponent(currentDate)}`);
    if (token !== availabilitySequence) return;

    if (intervalsContainer && Array.isArray(intervals) && intervals.length > 0) {
      intervalsContainer.replaceChildren();
      let matchedCurrent = false;

      intervals.forEach((interval) => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.dataset.time = interval.time;
        const isActive = interval.time === currentTime;
        if (isActive) matchedCurrent = true;
        btn.className = `interval-btn${interval.booked ? ' full' : ''}${isActive ? ' active' : ''}`;

        const openSeats = interval.availableSeats !== undefined ? interval.availableSeats : (interval.booked ? 0 : 40);
        const badgeText = interval.booked ? 'SOLD OUT' : `${openSeats} seats open`;

        btn.innerHTML = `
          <span class="interval-time">${escapeText(interval.time)}</span>
          <span class="interval-badge">${badgeText}</span>
        `;

        intervalsContainer.appendChild(btn);
      });

      if (!matchedCurrent && intervals.length > 0) {
        const firstAvail = intervals.find(i => !i.booked) || intervals[0];
        currentTime = firstAvail.time;
        intervalsContainer.querySelectorAll('.interval-btn').forEach(btn => {
          btn.classList.toggle('active', btn.dataset.time === currentTime);
        });
      }
    }

    await loadSeatsForCurrentSlot(token);
  } catch (err) {
    if (token !== availabilitySequence) return;
    availabilityLoaded = false;
    const countBadge = byId('available-seats-count');
    if (countBadge) countBadge.textContent = 'Availability unavailable';
    setBookingStatusBanner('error', `Could not load availability: ${err.message}`);
    updateSelectionBar();
  }
}

async function loadSeatsForCurrentSlot(sequenceToken = ++availabilitySequence) {
  const seatsWrap = byId('stadium-seat-grid');
  if (!seatsWrap) return;

  try {
    const data = await requestJson(`/api/bookings/seats?venueId=${encodeURIComponent(currentVenue)}&date=${encodeURIComponent(currentDate)}&time=${encodeURIComponent(currentTime)}`);
    if (sequenceToken !== availabilitySequence) return;
    const seats = data.seats || [];
    if (!seats.length) {
      availabilityLoaded = false;
      setBookingStatusBanner('error', 'No seat map returned for the selected slot.');
      updateSelectionBar();
      return;
    }

    seatDataMap.clear();
    seats.forEach(s => seatDataMap.set(s.id, s));

    selectedSeats.forEach(id => {
      const s = seatDataMap.get(id);
      if (s && s.booked) {
        selectedSeats.delete(id);
      }
    });

    availabilityLoaded = true;
    setBookingStatusBanner('none', '');
    renderStadiumSeats(seats);

    const openCount = seats.filter(s => !s.booked).length;
    const countBadge = byId('available-seats-count');
    if (countBadge) countBadge.textContent = `${openCount} of ${seats.length} seats free`;

    updateSelectionBar();
  } catch (err) {
    if (sequenceToken !== availabilitySequence) return;
    availabilityLoaded = false;
    const countBadge = byId('available-seats-count');
    if (countBadge) countBadge.textContent = 'Seats unavailable';
    setBookingStatusBanner('error', `Could not load seat map: ${err.message}`);
    updateSelectionBar();
  }
}

function renderStadiumSeats(seats) {
  const seatsWrap = byId('stadium-seat-grid');
  if (!seatsWrap) return;

  seatsWrap.replaceChildren();

  const rows = ['A', 'B', 'C', 'D'];
  const tierNames = {
    'A': '🌟 VIP Box (₹1,200)',
    'B': '🥇 Premium Stand (₹800)',
    'C': '🥈 Club Tier (₹600)',
    'D': '🎟️ Standard Stand (₹400)',
  };

  rows.forEach(rowLetter => {
    const rowSeats = seats.filter(s => s.row === rowLetter);
    if (!rowSeats.length) return;

    const tierSection = document.createElement('div');
    tierSection.className = 'tier-section';

    const tierHeader = document.createElement('div');
    tierHeader.className = 'tier-header';
    tierHeader.innerHTML = `<span>${tierNames[rowLetter] || ('Row ' + rowLetter)}</span><span class="tier-price">₹${rowSeats[0].price} / seat</span>`;
    tierSection.appendChild(tierHeader);

    const gridRow = document.createElement('div');
    gridRow.className = 'seat-grid-row';

    rowSeats.forEach(seat => {
      const cell = document.createElement('button');
      cell.type = 'button';
      cell.dataset.seatId = seat.id;
      cell.dataset.price = seat.price;
      cell.dataset.row = seat.row;
      const isSelected = selectedSeats.has(seat.id);
      cell.className = `seat-cell ${seat.booked ? 'booked' : isSelected ? 'selected' : 'avail'}`;
      cell.disabled = seat.booked;
      cell.title = `${seat.id} - ${seat.category || ('Tier ' + seat.row)} (₹${seat.price})`;

      cell.innerHTML = `
        <span class="seat-id">${escapeText(seat.id)}</span>
        <span class="seat-cat">${seat.booked ? 'BOOKED' : '₹' + seat.price}</span>
      `;

      gridRow.appendChild(cell);
    });

    tierSection.appendChild(gridRow);
    seatsWrap.appendChild(tierSection);
  });
}

function updateSelectionBar() {
  const chipsWrap = byId('selection-chips');
  const totalAmount = byId('selection-total-amount');
  const seatCount = byId('selection-seat-count');
  const confirmBtn = byId('confirm-booking-btn');
  const clearBtn = byId('clear-selection-btn');
  const guideText = byId('selection-guide-text');

  let total = 0;
  if (chipsWrap) chipsWrap.replaceChildren();

  // Sort seats alphabetically (A1, A2, B3, etc.)
  const sortedSeatIds = Array.from(selectedSeats).sort((a, b) => {
    const rowDiff = a.charAt(0).localeCompare(b.charAt(0));
    if (rowDiff !== 0) return rowDiff;
    return parseInt(a.slice(1), 10) - parseInt(b.slice(1), 10);
  });

  sortedSeatIds.forEach(id => {
    const seat = seatDataMap.get(id) || { id, price: id.startsWith('A') ? 1200 : id.startsWith('B') ? 800 : id.startsWith('C') ? 600 : 400 };
    total += Number(seat.price || 0);

    if (chipsWrap) {
      const chip = document.createElement('button');
      chip.type = 'button';
      chip.className = 'sel-chip';
      chip.dataset.seatId = id;
      chip.title = `Click to remove seat ${id}`;
      chip.innerHTML = `${escapeText(id)} <span class="chip-remove">✕</span>`;
      chipsWrap.appendChild(chip);
    }
  });

  if (clearBtn) {
    clearBtn.style.display = selectedSeats.size > 0 ? 'inline-flex' : 'none';
  }

  if (seatCount) {
    if (selectedSeats.size === 0) {
      seatCount.textContent = 'No seats selected';
    } else {
      seatCount.textContent = `${selectedSeats.size} seat${selectedSeats.size > 1 ? 's' : ''} chosen (${sortedSeatIds.join(', ')})`;
    }
  }

  if (guideText) {
    guideText.textContent = selectedSeats.size === 0
      ? 'Click seats on the stadium floor to select or remove'
      : 'Seats ready for checkout. Click any chip or seat to remove.';
  }

  if (totalAmount) {
    totalAmount.textContent = `₹${total.toLocaleString('en-IN')}`;
  }

  const customerName = byId('customer-name')?.value.trim();
  const nameHint = byId('customer-name-hint');
  if (nameHint) {
    nameHint.textContent = !customerName
      ? 'Enter an attendee name above to enable booking.'
      : 'Tickets and cluster booking receipts will be issued under this name.';
  }
  if (confirmBtn) {
    confirmBtn.disabled = !availabilityLoaded || selectedSeats.size === 0 || !customerName;
  }
}

async function handleBookingSubmission() {
  const confirmBtn = byId('confirm-booking-btn');
  const customerNameInput = byId('customer-name');
  const customerName = customerNameInput?.value.trim() || '';
  const resultCard = byId('booking-result-card');

  if (!customerName) {
    showToast('Please enter an attendee name first.');
    customerNameInput?.focus();
    updateSelectionBar();
    return;
  }

  if (selectedSeats.size === 0) {
    showToast('Please pick at least one seat to book.');
    return;
  }

  if (confirmBtn) {
    confirmBtn.disabled = true;
    confirmBtn.querySelector('.btn-label').textContent = 'Routing via Load Balancer…';
  }

  if (resultCard) {
    resultCard.style.display = 'block';
    resultCard.innerHTML = `
      <div style="display:flex;align-items:center;gap:12px;padding:16px;background:#1e293b;border-radius:8px;color:#94a3b8;">
        <span class="live-dot" style="background:#38bdf8;"></span>
        <span>Evaluating cluster node health &amp; routing your ${selectedSeats.size} seat(s)…</span>
      </div>
    `;
  }

  const payload = {
    venueId: currentVenue,
    sport: currentSport,
    date: currentDate,
    time: currentTime,
    seats: Array.from(selectedSeats),
    customerName: customerName,
  };

  try {
    const response = await requestJson('/api/bookings', {
      method: 'POST',
      body: JSON.stringify(payload),
    });

    const bookedSeatsList = Array.isArray(response.seats) ? response.seats.join(', ') : Array.from(selectedSeats).join(', ');

    if (resultCard) {
      resultCard.innerHTML = `
        <div style="background:#052e16;border:1px solid #16a34a;border-radius:10px;padding:20px;color:#dcfce7;animation:fadeIn 0.3s ease;">
          <div style="display:flex;align-items:center;justify-content:space-between;margin-bottom:12px;flex-wrap:wrap;gap:8px;">
            <div style="display:flex;align-items:center;gap:10px;">
              <span style="display:inline-grid;place-items:center;width:32px;height:32px;border-radius:50%;background:#16a34a;color:#fff;font-size:16px;font-weight:bold;">✓</span>
              <div>
                <strong style="font-size:16px;color:#fff;">Booking Confirmed!</strong>
                <p style="margin:2px 0 0;font-size:11px;color:#86efac;">Confirmation Ref: <b style="font-family:'DM Mono',monospace;color:#fff;">${escapeText(response.bookingId || 'SPX-SUCCESS')}</b></p>
              </div>
            </div>
            <span style="font-family:'DM Mono',monospace;font-size:11px;background:#14532d;padding:5px 10px;border-radius:6px;color:#4ade80;font-weight:700;">STATUS: CONFIRMED</span>
          </div>

          <div style="font-size:13px;margin:14px 0;line-height:1.7;color:#bbf7d0;background:rgba(0,0,0,0.2);padding:12px;border-radius:8px;">
            <div>🏟️ <b>${escapeText(response.venue || currentVenue)}</b></div>
            <div>📅 <b>${escapeText(response.date || currentDate)}</b> &nbsp;•&nbsp; 🕒 <b>${escapeText(response.time || currentTime)}</b></div>
            <div>🎟️ Reserved Seats: <b style="color:#fff;font-family:'DM Mono',monospace;letter-spacing:1px;">${escapeText(bookedSeatsList)}</b></div>
            <div>👤 Booked For: <b>${escapeText(response.customerName || customerName)}</b></div>
          </div>

          <div class="routing-proof-card">
            <div class="routing-proof-title">
              <span>●</span> LOAD BALANCER TELEMETRY &amp; NETWORK DISPATCH
            </div>
            <div class="routing-proof-grid">
              <div class="proof-item">
                <small>HANDLED BY BACKEND NODE</small>
                <strong class="proof-badge-server">⌘ ${escapeText(response.server || 'Server-1')}</strong>
              </div>
              <div class="proof-item">
                <small>ROUND-TRIP LATENCY</small>
                <strong class="proof-badge-latency">⚡ ${escapeText(response.latencyMs || '8')} ms</strong>
              </div>
              <div class="proof-item">
                <small>ACTIVE ALGORITHM</small>
                <strong class="proof-badge-algo">⇄ ${escapeText(response.algorithm || 'Round Robin')}</strong>
              </div>
            </div>
          </div>
        </div>
      `;
    }

    showToast(`Confirmed! Routed to ${response.server || 'Server-1'} (${response.latencyMs || 8}ms)`);
    selectedSeats.clear();
    updateSelectionBar();
    await loadIntervalsAndSeats();
    refreshNetworkStatus();

  } catch (err) {
    if (resultCard) {
      resultCard.innerHTML = `
        <div style="background:#450a0a;border:1px solid #b91c1c;border-radius:10px;padding:18px;color:#fecaca;">
          <div style="display:flex;align-items:center;gap:10px;margin-bottom:8px;">
            <span style="font-size:18px;">❌</span>
            <strong style="font-size:14px;color:#fff;">Booking Could Not Be Completed</strong>
          </div>
          <p style="margin:0;font-size:12px;color:#fca5a5;">${escapeText(err.message)}</p>
        </div>
      `;
    }
    showToast(`Booking failed: ${err.message}`);
    await loadIntervalsAndSeats();
  } finally {
    if (confirmBtn) {
      confirmBtn.disabled = false;
      confirmBtn.querySelector('.btn-label').textContent = 'Confirm Booking';
      updateSelectionBar();
    }
  }
}

function formatEndpointLabel(url) {
  try {
    const parsed = new URL(url);
    return parsed.port ? `Port ${parsed.port}` : parsed.hostname;
  } catch (_) {
    return 'Active node';
  }
}

async function refreshNetworkStatus() {
  if (networkRefreshing) return;
  networkRefreshing = true;
  try {
    const [servers, metrics, config] = await Promise.all([
      requestJson('/api/servers'),
      requestJson('/api/metrics'),
      requestJson('/api/config'),
    ]);

    const activeServers = servers.filter((server) => server.status !== 'SCALED_DOWN');
    const healthyCount = activeServers.filter((server) => server.status === 'HEALTHY').length;

    const netState = byId('hero-network-state');
    if (netState) {
      netState.textContent = activeServers.length === 0
        ? 'NO BACKENDS'
        : healthyCount === activeServers.length
        ? 'ALL SERVERS ONLINE'
        : healthyCount === 0
        ? 'CLUSTER OFFLINE'
        : `${healthyCount} OF ${activeServers.length} ONLINE`;
    }

    const stack = byId('hero-server-stack');
    if (stack) {
      stack.replaceChildren();
      if (activeServers.length === 0) {
        const empty = document.createElement('div');
        empty.className = 'hero-server-empty';
        empty.textContent = 'No active backend nodes registered.';
        stack.appendChild(empty);
      } else {
        activeServers.slice(0, 6).forEach((server, index) => {
          const item = document.createElement('div');
          const healthy = server.status === 'HEALTHY';
          const num = String(index + 1).padStart(2, '0');
          const tag = server.autoScaled ? ' · Auto' : '';
          item.innerHTML = `<span class="mini-server-icon">${num}</span><span><b>${escapeText(server.name)}</b><small>${escapeText(formatEndpointLabel(server.url))} · ${healthy ? 'Healthy' : 'Unhealthy'}${tag}</small></span><i class="${healthy ? '' : 'server-down'}" title="${escapeText(server.name)}: ${escapeText(server.status)}"></i>`;
          stack.appendChild(item);
        });
      }
    }

    const reqCount = byId('hero-request-count');
    if (reqCount) {
      reqCount.textContent = new Intl.NumberFormat().format(metrics.totalRequests || 0);
    }

    const liveText = byId('venue-live-text');
    if (liveText) {
      const strat = config.algorithm === 'AUTO'
        ? `auto (${(config.effectiveAlgorithm || 'ROUND_ROBIN').replaceAll('_', ' ').toLowerCase()})`
        : config.algorithm.replaceAll('_', ' ').toLowerCase();
      liveText.textContent = `${healthyCount} of ${activeServers.length} healthy nodes · ${strat}`;
    }
  } catch (_) {
    const netState = byId('hero-network-state');
    if (netState) netState.textContent = 'CLUSTER OFFLINE';
    const stack = byId('hero-server-stack');
    if (stack) {
      stack.innerHTML = '<div class="hero-server-empty">Unable to reach load balancer cluster API.</div>';
    }
    const liveText = byId('venue-live-text');
    if (liveText) liveText.textContent = 'Cluster API unavailable';
  } finally {
    networkRefreshing = false;
  }
}

function escapeText(val) {
  return String(val ?? '').replace(/[&<>"']/g, (char) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
}

function initApp() {
  initDefaultSeats();

  const dateInput = byId('booking-date');
  const today = localDate(new Date());
  const maxDate = new Date();
  maxDate.setDate(maxDate.getDate() + 90);

  if (dateInput) {
    dateInput.min = today;
    dateInput.max = localDate(maxDate);
    if (!dateInput.value) {
      dateInput.value = today;
    }
    currentDate = dateInput.value;
    dateInput.addEventListener('change', () => {
      currentDate = dateInput.value;
      document.querySelectorAll('.quick-date-btn').forEach(b => b.classList.remove('active'));
      loadIntervalsAndSeats();
    });
  } else {
    currentDate = today;
  }

  // Quick dates buttons
  document.querySelectorAll('.quick-date-btn').forEach(btn => {
    btn.addEventListener('click', () => {
      document.querySelectorAll('.quick-date-btn').forEach(b => b.classList.remove('active'));
      btn.classList.add('active');
      const target = new Date();
      if (btn.dataset.offset === 'weekend') {
        const day = target.getDay(); // 0 is Sun, 6 is Sat
        const daysUntilSat = (6 - day + 7) % 7 || 7;
        target.setDate(target.getDate() + daysUntilSat);
      } else {
        const offset = Number(btn.dataset.offset || 0);
        target.setDate(target.getDate() + offset);
      }
      const val = localDate(target);
      if (dateInput) dateInput.value = val;
      currentDate = val;
      loadIntervalsAndSeats();
    });
  });

  // Delegated click listener for stadium seat grid
  const seatsWrap = byId('stadium-seat-grid');
  if (seatsWrap) {
    seatsWrap.addEventListener('click', (e) => {
      const cell = e.target.closest('.seat-cell');
      if (!cell || cell.disabled || cell.classList.contains('booked')) return;
      const seatId = cell.dataset.seatId;
      if (!seatId) return;

      const price = Number(cell.dataset.price || (seatId.startsWith('A') ? 1200 : seatId.startsWith('B') ? 800 : seatId.startsWith('C') ? 600 : 400));
      if (!seatDataMap.has(seatId)) {
        seatDataMap.set(seatId, { id: seatId, price: price, row: seatId.charAt(0), booked: false });
      }

      if (selectedSeats.has(seatId)) {
        selectedSeats.delete(seatId);
        cell.classList.remove('selected');
        cell.classList.add('avail');
      } else {
        selectedSeats.add(seatId);
        cell.classList.add('selected');
        cell.classList.remove('avail');
      }
      updateSelectionBar();
    });
  }

  // Delegated click listener for time intervals
  const intervalsContainer = byId('time-intervals-container');
  if (intervalsContainer) {
    intervalsContainer.addEventListener('click', (e) => {
      const btn = e.target.closest('.interval-btn');
      if (!btn || btn.classList.contains('full')) return;
      const timeVal = btn.dataset.time || btn.querySelector('.interval-time')?.textContent.trim();
      if (!timeVal) return;

      document.querySelectorAll('.interval-btn').forEach(b => b.classList.remove('active'));
      btn.classList.add('active');
      currentTime = timeVal;
      loadSeatsForCurrentSlot();
    });
  }

  // Delegated click listener for selection chips
  const chipsWrap = byId('selection-chips');
  if (chipsWrap) {
    chipsWrap.addEventListener('click', (e) => {
      const chip = e.target.closest('.sel-chip');
      if (!chip) return;
      const seatId = chip.dataset.seatId;
      if (!seatId) return;

      selectedSeats.delete(seatId);
      const cell = document.querySelector(`.seat-cell[data-seat-id="${seatId}"]`);
      if (cell) {
        cell.classList.remove('selected');
        cell.classList.add('avail');
      }
      updateSelectionBar();
    });
  }

  // Clear Selection Button
  const clearBtn = byId('clear-selection-btn');
  if (clearBtn) {
    clearBtn.addEventListener('click', () => {
      selectedSeats.clear();
      document.querySelectorAll('.seat-cell.selected').forEach(cell => {
        cell.classList.remove('selected');
        cell.classList.add('avail');
      });
      updateSelectionBar();
    });
  }

  // Sports chips (Step 1)
  document.querySelectorAll('.sport-chip-btn').forEach(btn => {
    btn.addEventListener('click', () => {
      selectSport(btn.dataset.sport, false);
    });
  });

  // Venue Book Now buttons in cards
  document.querySelectorAll('.venue-book-button').forEach(btn => {
    btn.addEventListener('click', () => {
      const sport = btn.dataset.sport || 'cricket';
      selectSport(sport, false);
      const bookingSec = byId('booking');
      if (bookingSec) {
        bookingSec.scrollIntoView({ behavior: 'smooth', block: 'start' });
      }
      showToast(`Selected ${SPORTS_DATA[sport]?.sport || sport} arena. Seats ready below!`);
    });
  });

  // Customer Name Input
  const nameInput = byId('customer-name');
  if (nameInput) {
    nameInput.addEventListener('input', updateSelectionBar);
  }

  // Confirm Booking button
  const confirmBtn = byId('confirm-booking-btn');
  if (confirmBtn) {
    confirmBtn.addEventListener('click', handleBookingSubmission);
  }

  // Retry availability button
  const retryBtn = byId('booking-retry-btn');
  if (retryBtn) {
    retryBtn.addEventListener('click', loadIntervalsAndSeats);
  }

  // Mobile menu toggle
  const mobileBtn = byId('mobile-menu');
  if (mobileBtn) {
    mobileBtn.addEventListener('click', () => {
      document.querySelector('.sportx-nav-links')?.classList.toggle('mobile-open');
    });
  }

  // Pre-fill initial selection state immediately
  updateSelectionBar();

  // Background refresh of telemetry & intervals
  loadIntervalsAndSeats();
  refreshNetworkStatus();
  setInterval(refreshNetworkStatus, 3500);
}

// Guaranteed launch whether script is loaded sync or async
if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', initApp);
} else {
  initApp();
}
