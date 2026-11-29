// jsdom panel test for v1.0.61 — real PAGE extracted from source
// (/tmp/v61-page.html, same extractor as v60: Java \uXXXX escapes
// become real chars).
// v1.0.61 = v1.0.60 + OAuth device flow (RFC 8628) routed through the
// user's OWN Cloudflare Worker (karaoke-auth) for the token exchange
// and refresh. The PANEL is UNCHANGED from the v1.0.61 builder's
// device-flow UI (button "Đăng nhập bằng mã TV", big-code row,
// status row, poll loop) — this test proves that UI still works end
// to end against mocked /api/auth/device/* endpoints, and that the
// panel never sees a device_code (the server never sends one).
// The Java side of the change (Worker URLs, JSON bodies, no secret)
// is proven by the Java harness TestV61 (33/33); the Worker itself
// is live-probed by /health (secret_configured=false until the
// secret is set — expected, NOT a failure).
// SECURITY: the mock uses fake codes/tokens ('TEST-USER-CODE',
// 'TEST-DEVICE-CODE-FAKE'). No real secret, client secret or
// password appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v61-page.html', 'utf-8');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }

function makeDom(opts) {
  opts = opts || {};
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const jsdomErrors = [];
  let signedIn = !!opts.signedIn;
  let account = opts.account || '';
  // status queue: each GET /api/auth/device/status pops one entry
  const statusQueue = (opts.statusQueue || []).slice();
  const startResp = opts.startResp !== undefined ? opts.startResp : {
    ok: true, user_code: 'TEST-USER-CODE',
    verification_url: 'https://www.google.com/device',
    verification_url_complete: 'https://www.google.com/device?user_code=TEST-USER-CODE',
    expires_in: 1800, interval: 5,
  };
  const vc = new VirtualConsole();
  vc.forwardTo(console);
  // jsdom's CSS parser chokes on modern panel CSS (env(), etc.) —
  // "Could not parse CSS stylesheet" is a benign parser warning, not
  // a page JS error; only real script errors count here.
  vc.on('jsdomError', (e) => {
    const m = String((e && e.message) || e);
    if (!m.includes('Could not parse CSS stylesheet')) jsdomErrors.push(m);
  });
  const dom = new JSDOM(html, {
    url: 'http://127.0.0.1:8792/panel',
    runScripts: 'dangerously',
    pretendToBeVisual: true,
    virtualConsole: vc,
    beforeParse(window) {
      window.confirm = () => true;
      window.prompt = () => null;
      window.open = (u, t) => {
        opened.push([u, t]);
        const f = { closed: false, closeCalls: 0, _loc: null,
          close() { this.closeCalls++; this.closed = true; } };
        Object.defineProperty(f, 'location', {
          get() { return this._loc; },
          set(v) { this._loc = v; },
          configurable: true });
        wins.push(f);
        return f;
      };
      window.fetch = (url, fOpts) => {
        const method = (fOpts && fOpts.method) || 'GET';
        const up = String(url);
        let body = null;
        if (fOpts && fOpts.body) {
          const raw = String(fOpts.body);
          body = {};
          raw.split('&').forEach((kv) => { const [k, v] = kv.split('='); if (k) body[decodeURIComponent(k)] = decodeURIComponent(v || ''); });
        }
        if (method === 'POST') posts.push({ url: up, body });
        else gets.push(up);
        let obj;
        if (up.includes('/api/state')) {
          obj = { ok: true, state: '1,0,0,0,0,', queue: [], current: null,
            index: 0, volume: 100, pinggyPro: true,
            pinggyUrl: 'https://oculdkcqgo.a.pinggy.link',
            updateState: 'none', autoUpdate: true, updateAvailable: false,
            authSignedIn: signedIn, authAccount: account, authSource: signedIn ? 'device' : 'none',
            authExpired: false, authHasClient: false,
            videoQuality: '', videoWidth: 0, videoHeight: 0, videoFps: 0,
            videoQualityPref: '1080p60',
            warpEnabled: false, warpState: 'off', warpIp: '', warpError: '' };
        } else if (up.includes('/api/auth/device/start')) {
          obj = startResp;
        } else if (up.includes('/api/auth/device/status')) {
          obj = statusQueue.length ? statusQueue.shift() : { status: 'pending', interval: 5 };
          if (obj.status === 'authorized') { signedIn = true; account = obj.account || ''; }
        } else {
          obj = { ok: true };
        }
        const str = JSON.stringify(obj);
        return Promise.resolve({
          ok: true, status: 200,
          json: () => Promise.resolve(obj),
          text: () => Promise.resolve(str),
          clone: () => ({ text: () => Promise.resolve(str) }),
        });
      };
    },
  });
  return { dom, posts, gets, opened, wins, jsdomErrors,
    statusGets: () => gets.filter((u) => u.includes('/api/auth/device/status')).length,
    setSignedIn: (v, a) => { signedIn = v; account = a || ''; } };
}

(async () => {
  // ---- run 1: button + rows exist, rows hidden at load ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    check('(1) Device button #authDeviceLogin exists, label "Đăng nhập bằng mã TV"',
      !!d.getElementById('authDeviceLogin')
      && d.getElementById('authDeviceLogin').textContent.includes('Đăng nhập bằng mã TV'));
    check('(1) Web Google button #authLogin still exists beside it (web flow untouched)',
      !!d.getElementById('authLogin')
      && d.getElementById('authLogin').textContent.includes('Đăng nhập bằng Google'));
    check('(1) Web secret fields still exist (web flow untouched)',
      !!d.getElementById('authClientId') && !!d.getElementById('authClientSecret'));
    check('(1) #deviceRow + #deviceStatusRow hidden at load',
      d.getElementById('deviceRow').style.display === 'none'
      && d.getElementById('deviceStatusRow').style.display === 'none');
    check('(1) No page JS errors at load', r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- run 2: tap -> start -> code shown, window opened to verification URL, poll pending ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    check('(2) Tap POSTs /api/auth/device/start (empty body)',
      r.posts.some((p) => p.url.includes('/api/auth/device/start')));
    check('(2) window.open("about:blank") called synchronously in the tap',
      r.opened.length >= 1 && r.opened[0][0] === 'about:blank' && r.opened[0][1] === '_blank');
    check('(2) Opened window navigated to verification_url_complete',
      r.wins.length >= 1 && r.wins[0]._loc === 'https://www.google.com/device?user_code=TEST-USER-CODE');
    check('(2) user_code shown BIG in #deviceCode',
      d.getElementById('deviceCode').textContent === 'TEST-USER-CODE');
    check('(2) #deviceRow + #deviceStatusRow become visible',
      d.getElementById('deviceRow').style.display !== 'none'
      && d.getElementById('deviceStatusRow').style.display !== 'none');
    check('(2) Status text tells the user to type the code',
      (d.getElementById('deviceStatus').textContent || '').includes('Nhập mã này'));
    // the first poll fires after the interval (5 s), not immediately
    await sleep(5500);
    check('(2) Poll starts: GET /api/auth/device/status called',
      r.statusGets() >= 1);
    // panel never sees a device_code: the mock start response carries
    // a fake one to prove the panel does not render it anywhere.
    check('(2) device_code value never appears in the page text',
      !(d.body.textContent || '').includes('TEST-DEVICE-CODE-FAKE'));
    r.dom.window.close();
  }

  // ---- run 2b: start response WITH a device_code field is still ignored ----
  {
    const r = makeDom({ startResp: {
      ok: true, user_code: 'TEST-USER-CODE', device_code: 'TEST-DEVICE-CODE-FAKE',
      verification_url: 'https://www.google.com/device',
      verification_url_complete: 'https://www.google.com/device?user_code=TEST-USER-CODE',
      expires_in: 1800, interval: 5 } });
    const d = r.dom.window.document;
    await sleep(300);
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    check('(2b) Even when the server (wrongly) sends device_code, the panel never renders it',
      !(d.body.textContent || '').includes('TEST-DEVICE-CODE-FAKE')
      && d.getElementById('deviceCode').textContent === 'TEST-USER-CODE');
    r.dom.window.close();
  }

  // ---- run 3: pending -> authorized (5 s poll interval), rows hide after 4 s ----
  {
    const r = makeDom({ statusQueue: [
      { status: 'pending', interval: 5 },
      { status: 'authorized', account: 'tracthong009@gmail.com' },
    ] });
    const d = r.dom.window.document;
    await sleep(300);
    const stateGets0 = r.gets.filter((u) => u.includes('/api/state')).length;
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    await sleep(5500); // first poll fires at ~5 s (pending) and schedules the next
    check('(3) Pending: first poll fired',
      r.statusGets() >= 1);
    await sleep(5500); // second poll fires at ~10 s (authorized)
    check('(3) Pending keeps polling (status GETs increase)',
      r.statusGets() >= 2);
    check('(3) Authorized: status shows account',
      (d.getElementById('deviceStatus').textContent || '').includes('Đã đăng nhập · tracthong009@gmail.com'));
    check('(3) Authorized: toast shown',
      (d.getElementById('toast').textContent || '').includes('Đã đăng nhập YouTube'));
    check('(3) Authorized: authStatus() re-fetched /api/state (panel now signed in)',
      r.gets.filter((u) => u.includes('/api/state')).length > stateGets0);
    await sleep(4500); // the 4 s hide timer
    check('(3) Rows hide 4 s after authorized',
      d.getElementById('deviceRow').style.display === 'none'
      && d.getElementById('deviceStatusRow').style.display === 'none');
    r.dom.window.close();
  }

  // ---- run 4: denied + expired stop polling with the right message ----
  {
    const r = makeDom({ statusQueue: [{ status: 'denied' }] });
    const d = r.dom.window.document;
    await sleep(300);
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    await sleep(5500);
    const n1 = r.statusGets();
    await sleep(5500);
    check('(4) Denied: message tells the user to get a new code',
      (d.getElementById('deviceStatus').textContent || '').includes('Đã từ chối'));
    check('(4) Denied: polling stops (no more status GETs)',
      r.statusGets() === n1);
    r.dom.window.close();
  }
  {
    const r = makeDom({ statusQueue: [{ status: 'expired' }] });
    const d = r.dom.window.document;
    await sleep(300);
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    await sleep(5500);
    check('(4) Expired: message tells the user the code expired',
      (d.getElementById('deviceStatus').textContent || '').includes('Mã đã hết hạn'));
    r.dom.window.close();
  }

  // ---- run 5: start failure closes the opened window, rows stay hidden ----
  {
    const r = makeDom({ startResp: { ok: false, message: 'Không lấy được mã TV — thử lại' } });
    const d = r.dom.window.document;
    await sleep(300);
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    check('(5) Start failure: opened window is closed again',
      r.wins.length >= 1 && r.wins[0].closed === true);
    check('(5) Start failure: toast shows the error',
      (d.getElementById('toast').textContent || '').includes('Không lấy được mã TV'));
    check('(5) Start failure: code rows stay hidden',
      d.getElementById('deviceRow').style.display === 'none');
    check('(5) Start failure: no status polling starts',
      r.statusGets() === 0);
    r.dom.window.close();
  }

  // ---- run 6: no verification_url_complete -> falls back to verification_url ----
  {
    const r = makeDom({ startResp: {
      ok: true, user_code: 'TEST-USER-CODE',
      verification_url: 'https://www.google.com/device',
      expires_in: 1800, interval: 5 } });
    const d = r.dom.window.document;
    await sleep(300);
    d.getElementById('authDeviceLogin').click();
    await sleep(400);
    check('(6) Missing verification_url_complete falls back to verification_url',
      r.wins.length >= 1 && r.wins[0]._loc === 'https://www.google.com/device');
    r.dom.window.close();
  }

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v61: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v61 crashed:', e); process.exit(2); });
