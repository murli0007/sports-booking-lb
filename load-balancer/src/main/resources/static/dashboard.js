const $ = (id) => document.getElementById(id);
const number = (value) => new Intl.NumberFormat().format(Number(value || 0));
const points = Array(30).fill(0);
let previousTotal = null;
let toastTimer;
let latestEventKey = null;
let isRefreshing = false;
let maxTrafficRequests = 10000;
let maxTrafficConcurrency = 10000;
let cachedAdminToken = '';

async function api(path, options = {}) {
  const response = await fetch(path, {
    ...options,
    headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
  });
  if (!response.ok) {
    let message = `Request failed (${response.status})`;
    try {
      const errBody = await response.json();
      message = errBody.message || errBody.error || message;
    } catch (_) { /* response is not JSON */ }
    const error = new Error(message);
    error.status = response.status;
    throw error;
  }
  return response.json();
}

function showToast(message) {
  const toast = $('toast');
  toast.textContent = message;
  toast.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.remove('show'), 2600);
}

function formatEndpoint(url) {
  try {
    const parsed = new URL(url);
    const port = parsed.port || (parsed.protocol === 'https:' ? '443' : '80');
    return `${parsed.hostname}:${port}`;
  } catch (_) {
    return String(url || 'unknown');
  }
}

function setCluster(servers) {
  const active = servers.filter((server) => server.status !== 'SCALED_DOWN');
  const healthy = active.filter((server) => server.status === 'HEALTHY').length;
  const retired = servers.length - active.length;
  $('healthy-count').textContent = healthy;
  $('healthy-count').nextElementSibling.textContent = `/ ${active.length}`;
  $('server-count').textContent = active.length;
  $('cluster-label').textContent = active.length === 0 ? 'NO SERVERS' : healthy === active.length ? 'ALL SYSTEMS UP' : healthy === 0 ? 'OFFLINE' : 'DEGRADED';
  $('cluster-copy').textContent = active.length === 0
    ? 'No backend servers registered.'
    : `${healthy} of ${active.length} active backend nodes healthy.${retired ? ` ${retired} scaled-down node${retired === 1 ? '' : 's'} retained in history.` : ''}`;
  $('cluster-progress').style.width = `${active.length ? (healthy / active.length) * 100 : 0}%`;
  $('health-caption').textContent = active.length === 0
    ? 'No configured backends'
    : healthy === active.length ? 'All systems operational' : `${active.length - healthy} server${active.length - healthy === 1 ? '' : 's'} unavailable`;
  const dot = document.querySelector('.cluster-top .live-dot');
  dot.style.background = active.length && healthy === active.length ? 'var(--green)' : healthy ? 'var(--orange)' : 'var(--red)';
}

function renderServers(servers) {
  const rows = $('server-rows');
  rows.replaceChildren();
  if (!servers.length) {
    rows.innerHTML = '<tr><td colspan="5" class="loading-row">No backend servers are configured.</td></tr>';
    setCluster([]);
    renderDistribution([]);
    return;
  }
  servers.forEach((server) => {
    const healthy = server.status === 'HEALTHY';
    const retired = server.status === 'SCALED_DOWN';
    const statusLabel = retired ? 'SCALED DOWN' : healthy ? 'HEALTHY' : 'UNHEALTHY';
    const row = document.createElement('tr');
    row.innerHTML = `<td><div class="server-name"><span class="server-glyph">⌘</span>${escapeHtml(server.name)}${server.autoScaled ? '<span class="auto-scale-tag">AUTO</span>' : ''}</div></td>
      <td><span class="status-pill ${healthy ? 'up' : retired ? 'retired' : 'down'}"><i></i>${statusLabel}</span></td>
      <td class="table-number">${number(server.requests)}</td><td class="table-number">${number(server.activeConnections)}</td>
      <td class="endpoint">${escapeHtml(formatEndpoint(server.url))}</td>`;
    rows.appendChild(row);
  });
  setCluster(servers);
  renderDistribution(servers);
}

function renderDistribution(servers) {
  const total = servers.reduce((sum, server) => sum + Number(server.requests || 0), 0);
  $('distribution-total').textContent = number(total);
  const circumference = 389.56;
  let offset = 0;
  const colors = ['#a18fff', '#53d5b1', '#63aaff', '#ffb47d', '#f28da8', '#75d6cf', '#c995ff', '#f0d36f', '#8ac3ff', '#e69f76'];
  const segments = $('donut-segments');
  segments.replaceChildren();
  servers.forEach((server, index) => {
    const circle = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
    circle.setAttribute('cx', '80');
    circle.setAttribute('cy', '80');
    circle.setAttribute('r', '62');
    circle.classList.add('donut-segment');
    const share = total ? Number(server.requests || 0) / total : 0;
    const length = Math.max(share * circumference - (share ? 3 : 0), 0);
    circle.style.strokeDasharray = `${length} ${circumference - length}`;
    circle.style.strokeDashoffset = `${-offset}`;
    circle.style.stroke = colors[index % colors.length];
    circle.setAttribute('aria-label', `${server.name}: ${number(server.requests)} requests`);
    segments.appendChild(circle);
    offset += share * circumference;
  });
  const list = $('distribution-list');
  list.replaceChildren();
  if (!total) {
    const empty = document.createElement('div');
    empty.className = 'empty-distribution';
    empty.textContent = 'Generate traffic to see distribution';
    list.appendChild(empty);
    return;
  }
  servers.forEach((server, index) => {
    const row = document.createElement('div');
    row.className = 'distribution-row';
    const share = Math.round((Number(server.requests || 0) / total) * 100);
    row.innerHTML = `<i style="background:${colors[index % colors.length]}"></i><span>${escapeHtml(server.name)}${server.autoScaled ? ' <span style="color:#8dc5ff">AUTO</span>' : ''} <span style="color:#758198">${share}%</span></span><b>${number(server.requests)}</b>`;
    list.appendChild(row);
  });
}

function renderActivity(requests) {
  const rows = $('request-rows');
  rows.replaceChildren();
  if (!requests.length) {
    rows.innerHTML = '<tr><td colspan="5" class="loading-row">No requests yet. Generate traffic to see activity.</td></tr>';
    return;
  }
  requests.forEach((request) => {
    const row = document.createElement('tr');
    const failed = request.status === 'FAILED';
    const time = new Date(request.time);
    row.innerHTML = `<td><span class="request-status ${failed ? 'failed' : ''}">● ${failed ? 'FAILED' : 'SUCCESS'}</span></td>
      <td>${escapeHtml(request.server)}</td><td class="request-route">GET ${escapeHtml(request.path)}</td>
      <td class="table-number">${number(request.latencyMs)} ms</td><td class="request-time">${Number.isNaN(time.getTime()) ? '—' : time.toLocaleTimeString()}</td>`;
    rows.appendChild(row);
  });
}

function renderChart() {
  const width = 720;
  const height = 170;
  const max = Math.max(2.5, Math.ceil(Math.max(...points) / 2.5) * 2.5);
  const coords = points.map((point, index) => [index * width / (points.length - 1), height - (point / max) * height]);
  const line = coords.map(([x, y], index) => `${index ? 'L' : 'M'}${x.toFixed(1)} ${y.toFixed(1)}`).join(' ');
  $('chart-line').setAttribute('d', line);
  $('chart-area').setAttribute('d', `${line} L${width} ${height} L0 ${height} Z`);
  $('chart-point').setAttribute('cx', coords.at(-1)[0]);
  $('chart-point').setAttribute('cy', coords.at(-1)[1]);
  $('rps-value').textContent = (points.slice(-5).reduce((sum, point) => sum + point, 0) / 5).toFixed(1);
}

function renderMetrics(metrics) {
  const total = Number(metrics.totalRequests || 0);
  $('total-requests').textContent = number(total);
  $('failed-requests').textContent = number(metrics.failedRequests);
  $('avg-latency').textContent = number(metrics.averageLatencyMs);
  const delta = previousTotal === null ? 0 : Math.max(0, total - previousTotal);
  points.push(delta / 2);
  points.shift();
  previousTotal = total;
  renderChart();
}

function applyConfigUI(config) {
  const autoscale = config?.autoscale;
  const traffic = config?.traffic;
  if (traffic) {
    maxTrafficRequests = Math.max(1, Number(traffic.maxRequests || 10000));
    maxTrafficConcurrency = Math.max(1, Number(traffic.maxConcurrency || 10000));
    $('request-count').max = String(maxTrafficRequests);
    $('concurrency-count').max = String(maxTrafficConcurrency);
  }

  const label = $('autoscale-status-label');
  const desc = $('autoscale-desc');
  const presetAuto = $('preset-autoscale');
  const presetHigh = $('preset-high');

  if (autoscale && autoscale.enabled) {
    label.textContent = `● ACTIVE (${number(autoscale.requestsPerServer)} req/node · max ${number(autoscale.maxServers)})`;
    label.classList.remove('disabled');
    desc.innerHTML = autoscale.backendJarAvailable
      ? `When concurrent in-flight load exceeds <b>${number(autoscale.requestsPerServer)}</b> per node, the local scaler launches extra JVMs up to <b>${number(autoscale.maxServers)}</b> nodes.`
      : 'Autoscaling is enabled, but the <b>backend-server</b> JAR was not found; build it with <code>./mvnw package</code> to launch replicas.';
    if (presetAuto) presetAuto.disabled = false;
    if (presetHigh) presetHigh.disabled = false;
  } else {
    label.textContent = '○ FIXED POOL (AUTOSCALING OFF)';
    label.classList.add('disabled');
    desc.textContent = `Local JVM autoscaling is disabled in this environment (max burst: ${number(maxTrafficRequests)} requests, ${number(maxTrafficConcurrency)} concurrency).`;
    if (presetAuto) presetAuto.disabled = maxTrafficRequests < 300 || maxTrafficConcurrency < 100;
    if (presetHigh) presetHigh.disabled = maxTrafficRequests < 600 || maxTrafficConcurrency < 150;
  }
}

async function refreshDashboard() {
  if (isRefreshing) return;
  isRefreshing = true;
  const errorBanner = $('dashboard-error-banner');
  try {
    const [servers, metrics, requests, events, config] = await Promise.all([
      api('/api/servers'), api('/api/metrics'), api('/api/metrics/requests'), api('/api/servers/events'), api('/api/config'),
    ]);
    if (errorBanner) errorBanner.style.display = 'none';
    renderServers(servers);
    renderMetrics(metrics);
    renderActivity(requests);
    renderServerEvents(events);
    $('algorithm-select').value = config.algorithm;
    updateAlgorithmHint(config);
    applyConfigUI(config);
    $('last-updated').textContent = `Updated ${new Date().toLocaleTimeString()}`;
    $('last-updated').classList.remove('offline');
  } catch (error) {
    if (errorBanner) {
      $('dashboard-error-text').textContent = `Unable to reach load balancer API (${error.message}).`;
      errorBanner.style.display = 'flex';
    }
    $('last-updated').textContent = 'API unavailable';
    $('last-updated').classList.add('offline');
    $('cluster-label').textContent = 'API OFFLINE';
    $('cluster-copy').textContent = 'Start the load balancer or retry connection.';
    const dot = document.querySelector('.cluster-top .live-dot');
    if (dot) dot.style.background = 'var(--red)';
  } finally {
    isRefreshing = false;
  }
}

async function loadConfig() {
  try {
    const config = await api('/api/config');
    $('algorithm-select').value = config.algorithm;
    updateAlgorithmHint(config);
    applyConfigUI(config);
  } catch (_) { /* refreshDashboard banner reports an unavailable API */ }
}

function updateAlgorithmHint(config) {
  const hints = {
    AUTO: 'Automatically chooses a strategy from server health and current load.',
    ROUND_ROBIN: 'Requests rotate evenly across healthy servers.',
    LEAST_CONNECTIONS: 'New requests go to the server with the fewest active connections.',
    WEIGHTED_ROUND_ROBIN: 'Traffic follows a 5 : 3 : 2 server weight ratio.',
  };
  const selected = $('algorithm-select').value;
  const detail = selected === 'AUTO' && config?.effectiveAlgorithm
    ? ` Current choice: ${config.effectiveAlgorithm.replaceAll('_', ' ').toLowerCase()} — ${config.reason}`
    : '';
  $('algorithm-hint').textContent = `${hints[selected]}${detail}`;
}

function renderServerEvents(events) {
  if (!Array.isArray(events) || events.length === 0) {
    $('server-event-note').textContent = 'No scaling events yet · pool at baseline';
    return;
  }
  const latest = events[0];
  $('server-event-note').textContent = `${new Date(latest.time).toLocaleTimeString()} · ${latest.message}`;
  const key = `${latest.type}:${latest.time}`;
  if (latestEventKey !== null && key !== latestEventKey) showToast(latest.message);
  latestEventKey = key;
}

async function changeAlgorithm() {
  const select = $('algorithm-select');
  select.disabled = true;
  try {
    const config = await api('/api/config/algorithm', { method: 'PUT', body: JSON.stringify({ algorithm: select.value }) });
    select.value = config.algorithm;
    updateAlgorithmHint(config);
    showToast(`Algorithm changed to ${select.options[select.selectedIndex].text}`);
  } catch (error) {
    showToast(error.message);
    await loadConfig();
  } finally { select.disabled = false; }
}

async function resetDemoData() {
  if (!window.confirm('Reset bookings, backend seat data, and traffic metrics?')) return;
  const button = $('reset-demo-button');
  button.disabled = true;
  try {
    const headers = cachedAdminToken ? { 'X-Admin-Token': cachedAdminToken } : {};
    let result;
    try {
      result = await api('/api/admin/reset', { method: 'POST', headers, body: '{}' });
    } catch (err) {
      if (err.status === 401 || err.status === 403) {
        const entered = window.prompt('Admin reset requires an X-Admin-Token. Enter the configured admin token:');
        if (!entered) {
          showToast('Reset canceled: admin token required');
          return;
        }
        cachedAdminToken = entered.trim();
        result = await api('/api/admin/reset', {
          method: 'POST',
          headers: { 'X-Admin-Token': cachedAdminToken },
          body: '{}',
        });
      } else {
        throw err;
      }
    }
    previousTotal = null;
    points.fill(0);
    const note = result.backendResetFailures.length
      ? `Reset completed with backend failures: ${result.backendResetFailures.join(', ')}`
      : `Reset complete · ${number(result.bookingsRemoved)} bookings and ${number(result.backendRowsRemoved)} backend records cleared`;
    showToast(note);
    await refreshDashboard();
  } catch (error) {
    if (error.status === 401 || error.status === 403) cachedAdminToken = '';
    showToast(error.message);
  } finally { button.disabled = false; }
}

async function generateTraffic() {
  const input = $('request-count');
  const requests = Math.min(maxTrafficRequests, Math.max(1, Number.parseInt(input.value, 10) || 1));
  input.value = requests;
  const concurrencyInput = $('concurrency-count');
  const concurrency = Math.min(requests, maxTrafficConcurrency, Math.max(1, Number.parseInt(concurrencyInput.value, 10) || 1));
  concurrencyInput.value = concurrency;
  const button = $('generate-button');
  const result = $('traffic-result');
  button.disabled = true;
  button.querySelector('.generate-text').textContent = `Launching ${number(concurrency)} together…`;
  result.className = 'traffic-result';
  result.textContent = `Preparing ${number(requests)} requests with ${number(concurrency)} in flight at once.`;
  try {
    const data = await api('/api/traffic/generate', { method: 'POST', body: JSON.stringify({ requests, concurrency }) });
    result.className = `traffic-result ${data.failed ? 'error' : 'success'}`;
    const scaling = data.autoScaling;
    let scaleLabel = '';
    if (scaling?.activeServers > 3) {
      scaleLabel = ` · ⚡ AUTOSCALED to ${number(scaling.activeServers)} nodes (${scaling.addedServers || 0} new)`;
    } else if (scaling?.activeServers !== undefined) {
      scaleLabel = ` · ${number(scaling.activeServers)} servers online`;
    }
    result.textContent = `${number(data.succeeded)} succeeded${data.failed ? ` · ${number(data.failed)} failed` : ''} · ${number(data.concurrency)} in flight${scaleLabel} · ${number(data.requestsPerSecond)} req/s · ${number(data.elapsedMs)} ms`;
    showToast(scaling?.activeServers > 3
      ? `Autoscaled! Generated ${number(data.succeeded)} requests across ${scaling.activeServers} servers`
      : `Generated ${number(data.succeeded)} routed requests`);
    previousTotal = null;
    await refreshDashboard();
  } catch (error) {
    result.className = 'traffic-result error';
    result.textContent = error.message;
    showToast(error.message);
  } finally {
    button.disabled = false;
    button.querySelector('.generate-text').textContent = 'Launch request burst';
  }
}

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (char) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
}

$('algorithm-select').addEventListener('change', changeAlgorithm);
$('generate-button').addEventListener('click', generateTraffic);
$('refresh-button').addEventListener('click', refreshDashboard);
$('servers-refresh').addEventListener('click', refreshDashboard);
$('retry-dashboard-btn')?.addEventListener('click', refreshDashboard);
$('reset-demo-button').addEventListener('click', resetDemoData);
$('decrease-count').addEventListener('click', () => { $('request-count').value = Math.max(1, Number($('request-count').value || 1) - 10); });
$('increase-count').addEventListener('click', () => { $('request-count').value = Math.min(maxTrafficRequests, Number($('request-count').value || 0) + 10); });
$('decrease-concurrency').addEventListener('click', () => { $('concurrency-count').value = Math.max(1, Number($('concurrency-count').value || 1) - 10); });
$('increase-concurrency').addEventListener('click', () => { $('concurrency-count').value = Math.min(maxTrafficConcurrency, Number($('concurrency-count').value || 0) + 10); });

$('preset-normal')?.addEventListener('click', () => {
  $('request-count').value = Math.min(maxTrafficRequests, 100);
  $('concurrency-count').value = Math.min(maxTrafficConcurrency, 20);
  showToast('Preset: 100 requests · 20 concurrency');
});
$('preset-autoscale')?.addEventListener('click', () => {
  $('request-count').value = Math.min(maxTrafficRequests, 300);
  $('concurrency-count').value = Math.min(maxTrafficConcurrency, 100);
  showToast('Preset: 300 requests · 100 concurrency');
});
$('preset-high')?.addEventListener('click', () => {
  $('request-count').value = Math.min(maxTrafficRequests, 600);
  $('concurrency-count').value = Math.min(maxTrafficConcurrency, 150);
  showToast('Preset: 600 requests · 150 concurrency');
});

document.querySelectorAll('.side-nav a[href^="#"]').forEach((link) => link.addEventListener('click', () => {
  document.querySelectorAll('.side-nav .nav-item').forEach((item) => item.classList.remove('active'));
  link.classList.add('active');
}));
setInterval(() => { $('clock').textContent = new Date().toLocaleTimeString(); }, 1000);
loadConfig();
refreshDashboard();
setInterval(refreshDashboard, 2000);
