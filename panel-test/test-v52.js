// jsdom panel test for v1.0.52 — real PAGE extracted from the built dex
// (string-identical to source, verified).
// NEW (v1.0.51):
//  1. WARP section in Settings: status line (warpStatus) + "Bật WARP" /
//     "Tắt WARP" toggle (warpToggle) + "Đổi IP (WARP)" (warpReconnect).
//     All three POST /api/warp behind the admin token; the status line
//     is fed by /api/state warpEnabled/warpState/warpIp via updFoot().
//  3. NEW (v1.0.52): warpError — when WARP auto-disables itself
//     (dead egress), /api/state carries warpError and updFoot()
//     appends it to the status line, so the panel says WHY the
//     tunnel is off instead of just "Tắt · off".
//  2. Regression subset: quality selector (8 options, persists),
//     fixRefresh posts /api/fix, authLogin opens about:blank
//     synchronously (v1.0.47), upload card still present.
// SECURITY: the mock stubs the login with a fake password ('TEST-PASS')
// and a fake token ('TEST-TOKEN-UUID'). The real default password
// NEVER appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v52-page.html', 'utf-8');
const AUTH_URL = 'https://accounts.google.com/o/oauth2/v2/auth?client_id=TESTID&state=TESTSTATE';
const STUB_PASS = 'TEST-PASS';
const STUB_TOKEN = 'TEST-TOKEN-UUID';
const QUALITIES = ['auto', '144p', '240p', '360p', '480p', '720p', '1080p', '1080p60'];
// Settings mutations the server guards with 401 (v1.0.48 + v1.0.51 /api/warp).
const GUARDED = ['/api/auth/secret', '/api/auth/signout', '/api/pinggy/token',
  '/api/pinggy', '/api/overlay', '/api/update', '/api/update/check',
  '/api/update/upload', '/api/fix', '/api/quality', '/api/warp'];

function makeDom(stateOverride, opts) {
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const navAttempts = [];
  const openMode = opts && opts.openMode; // 'null' = popup blocked
  let quality = (opts && opts.quality) || '1080p60';
  // v1.0.51: mock WARP state (lives across fetches in this DOM).
  const warp = { enabled: false, state: 'off', ip: '', error: '' };
  const vc = new VirtualConsole();
  vc.forwardTo(console);
  vc.on('jsdomError', (e) => { navAttempts.push(String((e && e.message) || e)); });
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
        if (openMode === 'null') return null;
        const f = { closed: false, closeCalls: 0, _loc: null,
          close() { this.closeCalls++; this.closed = true; } };
        Object.defineProperty(f, 'location', {
          get() { return this._loc; },
          set(v) { this._loc = v; },
          configurable: true });
        wins.push(f);
        return f;
      };
      window.fetch = (url, opts) => {
        const method = (opts && opts.method) || 'GET';
        const headers = (opts && opts.headers) || {};
        let body = null;
        if (opts && opts.body) {
          const b = opts.body;
          if (b && b instanceof window.FormData) {
            body = { __formData: true };
          } else {
            const raw = String(b);
            try { body = JSON.parse(raw); }
            catch (e) {
              body = {};
              raw.split('&').forEach(kv => { const [k, v] = kv.split('='); if (k) body[decodeURIComponent(k)] = decodeURIComponent(v || ''); });
            }
          }
        }
        if (method === 'POST') posts.push({ url, body, headers });
        else gets.push(url);
        let obj;
        let status = 200;
        const up = String(url);
        if (method === 'POST' && GUARDED.indexOf(up) >= 0 && headers['X-Admin-Token'] !== STUB_TOKEN) {
          obj = { ok: false, error: 'Cần đăng nhập quản trị' };
          status = 401;
        } else if (up.includes('/api/state')) obj = Object.assign({
          ok: true, state: '1,0,0,0,0,', queue: [], current: null,
          volume: 100, pinggyPro: true, pinggyUrl: 'https://oculdkcqgo.a.pinggy.link',
          updateState: 'none', autoUpdate: true, updateAvailable: false,
          authSignedIn: false, authAccount: '', authSource: 'none',
          authExpired: false, authHasClient: false,
          videoQuality: '', videoWidth: 0, videoHeight: 0, videoFps: 0,
          videoQualityPref: quality,
          warpEnabled: warp.enabled, warpState: warp.state, warpIp: warp.ip, warpError: warp.error
        }, stateOverride || {});
        else if (up.includes('/api/admin/login')) obj = (body && body.password === STUB_PASS)
          ? { ok: true, token: STUB_TOKEN }
          : { ok: false, error: 'Sai mật khẩu' };
        else if (up.includes('/api/quality')) {
          if (method === 'GET') obj = { quality };
          else {
            const qv = body && body.quality;
            if (QUALITIES.indexOf(qv) >= 0) { quality = qv; obj = { ok: true, quality: qv }; }
            else obj = { ok: false, message: 'Chất lượng không hợp lệ' };
          }
        } else if (up.includes('/api/warp')) {
          const a = body && body.action;
          if (a === 'enable') {
            warp.enabled = true; warp.state = 'dang chay'; warp.ip = '104.28.12.34'; warp.error = '';
            obj = { ok: true, message: 'Đã bật WARP — đang kết nối…' };
          } else if (a === 'disable') {
            warp.enabled = false; warp.state = 'off'; warp.ip = ''; warp.error = '';
            obj = { ok: true, message: 'Đã tắt WARP — dùng lại IP trực tiếp' };
          } else if (a === 'reconnect') {
            if (!warp.enabled) obj = { ok: false, message: 'WARP chưa bật' };
            else {
              warp.ip = '104.28.56.78'; // new egress IP after reconnect
              obj = { ok: true, message: 'Đang đổi IP (WARP) — video đang phát có thể giật vài giây' };
            }
          } else obj = { ok: false, message: 'Không biết hành động: ' + a };
        }
        else if (up.includes('/api/update/upload'))
          obj = { ok: true, versionCode: 53, versionName: '1.0.52-pinggy', bytes: 4989624 };
        else if (up.includes('/api/auth/url')) obj = { ok: true, url: AUTH_URL };
        else if (up.includes('/api/pinggy/token')) obj = { ok: true, hasToken: true };
        else if (up.includes('/api/auth/secret')) obj = { ok: true, hasClient: true };
        else if (up.includes('/api/playlists')) obj = { ok: true, playlists: [] };
        else obj = { ok: true };
        const str = JSON.stringify(obj);
        return Promise.resolve({
          ok: status === 200, status,
          json: () => Promise.resolve(obj),
          text: () => Promise.resolve(str),
          clone: () => ({ text: () => Promise.resolve(str) })
        });
      };
    }
  });
  return { dom, posts, gets, opened, wins, navAttempts,
    getQuality: () => quality, getWarp: () => ({ ...warp }),
    setWarp: (o) => { Object.assign(warp, o); } };
}

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

async function login(r, pass) {
  const d = r.dom.window.document;
  d.getElementById('adminPass').value = pass || STUB_PASS;
  d.getElementById('adminLoginBtn').click();
  await sleep(200);
}

(async () => {
  // ---- run 1: WARP section present, default state (off) ----
  const r1 = makeDom();
  const d1 = r1.dom.window.document;
  await sleep(300);
  const text1 = d1.body.textContent || '';
  check('WARP section header present', text1.includes('Cloudflare WARP'));
  check('warpStatus line exists', !!d1.getElementById('warpStatus'));
  check('warpToggle button exists', !!d1.getElementById('warpToggle'));
  check('warpReconnect button exists (Doi IP (WARP))',
    !!d1.getElementById('warpReconnect')
    && (d1.getElementById('warpReconnect').textContent || '').includes('Đổi IP (WARP)'));
  check('no credential/token value in page text',
    !text1.includes('e48ab664') && !text1.includes('c61a4426') && !text1.includes('7c383cb4'));
  await login(r1);
  check('Settings body visible after login (run 1)',
    d1.getElementById('settingsBody').style.display === '');
  await sleep(200); // updFoot() -> /api/state -> warpStatus
  check('Status line shows Tat · off by default',
    (d1.getElementById('warpStatus').textContent || '') === 'Tắt · off');
  check('Toggle label is Bat WARP by default',
    (d1.getElementById('warpToggle').textContent || '') === 'Bật WARP');

  // ---- run 2: toggle ON -> enable post + status + label update ----
  r1.posts.length = 0;
  d1.getElementById('warpToggle').click();
  await sleep(250);
  const en = r1.posts.filter(p => p.url === '/api/warp' && p.body && p.body.action === 'enable');
  check('Toggle ON posts /api/warp action=enable exactly once', en.length === 1);
  check('Toggle ON sends X-Admin-Token',
    en.length === 1 && en[0].headers['X-Admin-Token'] === STUB_TOKEN);
  check('Toggle ON toast mentions WARP',
    (d1.getElementById('toast').textContent || '').includes('WARP'));
  check('Mock warp enabled after enable', r1.getWarp().enabled === true);
  check('Status line shows Bat · dang chay · IP after enable',
    (d1.getElementById('warpStatus').textContent || '') === 'Bật · dang chay · IP 104.28.12.34');
  check('Toggle label becomes Tat WARP after enable',
    (d1.getElementById('warpToggle').textContent || '') === 'Tắt WARP');

  // ---- run 3: reconnect -> new IP, status line updates ----
  r1.posts.length = 0;
  d1.getElementById('warpReconnect').click();
  await sleep(250);
  const rc = r1.posts.filter(p => p.url === '/api/warp' && p.body && p.body.action === 'reconnect');
  check('Doi IP posts /api/warp action=reconnect exactly once', rc.length === 1);
  check('Doi IP sends X-Admin-Token',
    rc.length === 1 && rc[0].headers['X-Admin-Token'] === STUB_TOKEN);
  check('Doi IP toast mentions doi IP',
    (d1.getElementById('toast').textContent || '').toLowerCase().includes('đổi ip'));
  check('Status line shows the NEW IP after reconnect',
    (d1.getElementById('warpStatus').textContent || '').includes('IP 104.28.56.78'));
  check('Mock warp IP changed after reconnect',
    r1.getWarp().ip === '104.28.56.78');
  r1.dom.window.close();

  // ---- run 4: toggle OFF -> disable post + status back to off ----
  const r4 = makeDom();
  const d4 = r4.dom.window.document;
  await sleep(300);
  await login(r4);
  // turn on first (via the same toggle), then off
  d4.getElementById('warpToggle').click();
  await sleep(250);
  check('Setup: warp on before toggle-off test', r4.getWarp().enabled === true);
  r4.posts.length = 0;
  d4.getElementById('warpToggle').click();
  await sleep(250);
  const dis = r4.posts.filter(p => p.url === '/api/warp' && p.body && p.body.action === 'disable');
  check('Toggle OFF posts /api/warp action=disable exactly once', dis.length === 1);
  check('Toggle OFF sends X-Admin-Token',
    dis.length === 1 && dis[0].headers['X-Admin-Token'] === STUB_TOKEN);
  check('Status line back to Tat · off after disable',
    (d4.getElementById('warpStatus').textContent || '') === 'Tắt · off');
  check('Toggle label back to Bat WARP after disable',
    (d4.getElementById('warpToggle').textContent || '') === 'Bật WARP');
  r4.dom.window.close();

  // ---- run 5: reconnect while WARP off -> server says WARP chua bat ----
  const r5 = makeDom();
  const d5 = r5.dom.window.document;
  await sleep(300);
  await login(r5);
  r5.posts.length = 0;
  d5.getElementById('warpReconnect').click();
  await sleep(250);
  const rc5 = r5.posts.filter(p => p.url === '/api/warp' && p.body && p.body.action === 'reconnect');
  check('Reconnect while off still posts once', rc5.length === 1);
  check('Reconnect while off shows WARP chua bat toast',
    (d5.getElementById('toast').textContent || '').includes('WARP chưa bật'));
  check('Status stays Tat · off after failed reconnect',
    (d5.getElementById('warpStatus').textContent || '') === 'Tắt · off');
  r5.dom.window.close();

  // ---- run 6: WARP buttons behind the admin gate (no login -> 401) ----
  const r6 = makeDom();
  const d6 = r6.dom.window.document;
  await sleep(300);
  r6.posts.length = 0;
  d6.getElementById('warpToggle').click();
  await sleep(200);
  const en6 = r6.posts.filter(p => p.url === '/api/warp' && p.body && p.body.action === 'enable');
  check('Toggle without login posts once but carries no valid token',
    en6.length === 1 && en6[0].headers['X-Admin-Token'] !== STUB_TOKEN);
  check('Toggle without login shows Het phien toast',
    (d6.getElementById('toast').textContent || '').includes('Hết phiên'));
  check('Settings body stays hidden after 401 (run 6)',
    d6.getElementById('settingsBody').style.display === 'none');
  r6.dom.window.close();

  // ---- run 7: state override — warp already on when panel opens ----
  const r7 = makeDom({ warpEnabled: true, warpState: 'dang chay', warpIp: '104.28.99.11' });
  const d7 = r7.dom.window.document;
  await sleep(300);
  await login(r7);
  await sleep(200);
  check('Status line from state override shows Bat · dang chay · IP',
    (d7.getElementById('warpStatus').textContent || '') === 'Bật · dang chay · IP 104.28.99.11');
  check('Toggle label from state override is Tat WARP',
    (d7.getElementById('warpToggle').textContent || '') === 'Tắt WARP');
  r7.dom.window.close();

  // ---- run 8: regression — quality selector + fix + authLogin + upload ----
  const r8 = makeDom();
  const d8 = r8.dom.window.document;
  await sleep(300);
  check('Chat luong video section present',
    (d8.body.textContent || '').includes('Chất lượng video'));
  check('qualitySel has all 8 options',
    ['auto', '144p', '240p', '360p', '480p', '720p', '1080p', '1080p60']
      .every(v => !!d8.querySelector('#qualitySel option[value="' + v + '"]')));
  check('Upload card present (Cap nhat bang file APK)',
    (d8.body.textContent || '').includes('Cập nhật bằng file APK'));
  await login(r8);
  const sel = d8.getElementById('qualitySel');
  sel.value = '720p';
  r8.posts.length = 0;
  sel.dispatchEvent(new r8.dom.window.Event('change', { bubbles: true }));
  await sleep(150);
  const qp = r8.posts.filter(p => p.url === '/api/quality');
  check('Quality change posts /api/quality exactly once', qp.length === 1);
  check('Quality change posts quality=720p',
    qp.length === 1 && qp[0].body && qp[0].body.quality === '720p');
  r8.posts.length = 0;
  d8.getElementById('fixRefresh').click();
  await sleep(100);
  check('fixRefresh still posts /api/fix action=refresh exactly once',
    r8.posts.filter(p => p.url === '/api/fix' && p.body && p.body.action === 'refresh').length === 1);
  r8.opened.length = 0;
  d8.getElementById('authLogin').click();
  check('authLogin opens about:blank synchronously (v1.0.47)',
    r8.opened.length === 1 && r8.opened[0][0] === 'about:blank' && r8.opened[0][1] === '_blank');
  await sleep(200);
  check('authLogin blank tab steered to the auth URL',
    r8.wins.length === 1 && r8.wins[0]._loc === AUTH_URL);
  r8.dom.window.close();

  // ---- run 9 (v1.0.52): auto-disabled WARP shows the death reason ----
  const r9 = makeDom({ warpEnabled: false, warpState: 'off', warpIp: '', warpError: 'egress khong chay' });
  const d9 = r9.dom.window.document;
  await sleep(300);
  await login(r9);
  await sleep(200);
  check('Status line shows the WARP death reason after auto-disable',
    (d9.getElementById('warpStatus').textContent || '') === 'Tắt · off · egress khong chay');
  check('Toggle label is Bat WARP after auto-disable',
    (d9.getElementById('warpToggle').textContent || '') === 'Bật WARP');
  r9.dom.window.close();

  // ---- run 10 (v1.0.52): manual disable clears the error text ----
  // NOTE: a stateOverride pins its values on EVERY /api/state fetch,
  // so the dead-tunnel state is set through the live mock instead
  // (setWarp) — otherwise the override would re-assert the error
  // after the disable and the test could never go green.
  const r10 = makeDom();
  const d10 = r10.dom.window.document;
  await sleep(300);
  await login(r10);
  r10.setWarp({ enabled: true, state: 'dang chay', ip: '104.28.99.11', error: 'egress khong chay' });
  r10.dom.window.updFoot();
  await sleep(200);
  check('Setup: status shows error while WARP was on-but-dead',
    (d10.getElementById('warpStatus').textContent || '') === 'Bật · dang chay · IP 104.28.99.11 · egress khong chay');
  r10.posts.length = 0;
  d10.getElementById('warpToggle').click();
  await sleep(250);
  check('Manual disable posts /api/warp action=disable',
    r10.posts.filter(p => p.url === '/api/warp' && p.body && p.body.action === 'disable').length === 1);
  check('Status line back to Tat · off with no error after manual disable',
    (d10.getElementById('warpStatus').textContent || '') === 'Tắt · off');
  r10.dom.window.close();

  let pass = 0;
  for (const [s, n] of results) { console.log(s + ' ' + n); if (s === 'PASS') pass++; }
  console.log(pass + '/' + results.length + ' PASS');
  process.exit(pass === results.length ? 0 : 1);
})().catch(e => { console.error('TEST ERROR', e); process.exit(2); });
