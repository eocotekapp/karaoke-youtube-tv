// jsdom panel test for v1.0.48 — real PAGE extracted from the built dex
// (string-identical to source, verified).
// NEW (v1.0.48):
//  1. "Chất lượng video" selector (auto/144p/240p/360p/480p/720p/1080p/
//     1080p60, default 1080p60) — persists via /api/quality, applies live.
//  2. Settings password gate — Settings tab locked until POST
//     /api/admin/login succeeds; the panel sends X-Admin-Token on
//     settings mutations; a 401 re-locks the tab.
//  3. Real quality display — /api/state videoQuality/videoWidth/
//     videoHeight/videoFps rendered in Now Playing ("1080p60 · 1920×1080").
//  4. v1.0.47 authLogin + v1.0.46 upload card re-proven (now behind the
//     admin token — runs 1-3 log in first).
// SECURITY: the mock stubs the login with a fake password ('TEST-PASS')
// and a fake token ('TEST-TOKEN-UUID'). The real default password
// NEVER appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v48-page.html', 'utf-8');
const AUTH_URL = 'https://accounts.google.com/o/oauth2/v2/auth?client_id=TESTID&state=TESTSTATE';
const STUB_PASS = 'TEST-PASS';
const STUB_TOKEN = 'TEST-TOKEN-UUID';
const QUALITIES = ['auto', '144p', '240p', '360p', '480p', '720p', '1080p', '1080p60'];
// Settings mutations the server guards with 401 (v1.0.48).
const GUARDED = ['/api/auth/secret', '/api/auth/signout', '/api/pinggy/token',
  '/api/pinggy', '/api/overlay', '/api/update', '/api/update/check',
  '/api/update/upload', '/api/fix', '/api/quality'];

function makeDom(stateOverride, opts) {
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const navAttempts = [];
  const uploadError = opts && opts.uploadError;
  const openMode = opts && opts.openMode; // 'null' = popup blocked
  const authUrlMode = opts && opts.authUrlMode; // 'notok' | 'error'
  let quality = (opts && opts.quality) || '1080p60';
  // v1.0.47: jsdom cannot navigate (location is unforgeable), so the
  // same-tab fallback (location.href = url) is observed as a jsdom
  // "navigation to another Document" error on the virtual console.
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
        let isFormData = false;
        let formApk = null;
        if (opts && opts.body) {
          const b = opts.body;
          // NOTE: URLSearchParams also has .append/.get — only a real
          // FormData counts as one (the panel's post() uses
          // URLSearchParams, the upload uses FormData).
          if (b && b instanceof window.FormData) {
            isFormData = true;
            try { formApk = b.get('apk'); } catch (e) { formApk = null; }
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
        if (method === 'POST') posts.push({ url, body, headers, isFormData, formApk });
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
          videoQualityPref: quality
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
        }
        else if (up.includes('/api/update/upload'))
          obj = uploadError
            ? { ok: false, error: 'Bản 47 không mới hơn bản đang chạy (48)' }
            : { ok: true, versionCode: 49, versionName: '1.0.48-pinggy', bytes: 2830958 };
        else if (up.includes('/api/auth/url')) {
          if (authUrlMode === 'error') return Promise.reject(new Error('net down'));
          obj = authUrlMode === 'notok'
            ? { ok: false, message: 'Chưa nhập Client ID/secret' }
            : { ok: true, url: AUTH_URL };
        }
        else if (up.includes('/api/pinggy/token')) obj = { ok: true, hasToken: true };
        else if (up.includes('/api/auth/secret')) obj = { ok: true, hasClient: true };
        else if (up.includes('/api/playlists')) obj = { ok: true, playlists: [] };
        else obj = { ok: true };
        const str = JSON.stringify(obj);
        // The panel wraps window.fetch with a Pinggy Caution shim that
        // calls r.clone().text() — the mock must honour that contract.
        return Promise.resolve({
          ok: status === 200, status,
          json: () => Promise.resolve(obj),
          text: () => Promise.resolve(str),
          clone: () => ({ text: () => Promise.resolve(str) })
        });
      };
    }
  });
  return { dom, posts, gets, opened, wins, navAttempts, getQuality: () => quality };
}

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

// Log in with the STUB password (never the real default) and wait for
// unlockSettings() -> updFoot() to run.
async function login(r, pass) {
  const d = r.dom.window.document;
  d.getElementById('adminPass').value = pass || STUB_PASS;
  d.getElementById('adminLoginBtn').click();
  await sleep(200);
}

(async () => {
  // ---- run 1: upload card, happy path (behind the admin gate) ----
  const r1 = makeDom();
  const { window } = r1.dom;
  const { document } = window;
  await sleep(300); // let refresh()/updFoot()/authStatus() run once
  const text = document.body.textContent || '';
  check('Upload card present (Cap nhat bang file APK)', text.includes('Cập nhật bằng file APK'));
  check('updFile input type=file present', !!document.querySelector('#updFile') && document.querySelector('#updFile').type === 'file');
  check('updUpload button exists', !!document.getElementById('updUpload'));
  check('updUploadStatus line exists', !!document.getElementById('updUploadStatus'));
  check('no credential/token value in page text',
    !text.includes('c61a4426') && !text.includes('7c383cb4') && !text.includes('887924a9'));
  check('Tai khoan YouTube card still present', text.includes('Tài khoản YouTube'));
  check('Kiem tra ngay button still exists (updCheck)', !!document.getElementById('updCheck'));
  check('Chat luong video section present', text.includes('Chất lượng video'));
  check('qualitySel has all 8 options',
    ['auto', '144p', '240p', '360p', '480p', '720p', '1080p', '1080p60']
      .every(v => !!document.querySelector('#qualitySel option[value="' + v + '"]')));
  check('npQuality line exists in Now Playing', !!document.getElementById('npQuality'));

  const click = (id) => { const el = document.getElementById(id); if (!el) return false; el.click(); return true; };

  // upload before login -> server 401, lockSettings keeps body hidden
  const file0 = new window.File([new Uint8Array([0x50, 0x4b, 0x03, 0x04])], 'KaraokeYouTube.apk',
    { type: 'application/vnd.android.package-archive' });
  Object.defineProperty(document.getElementById('updFile'), 'files', { value: [file0], configurable: true });
  r1.posts.length = 0;
  click('updUpload');
  await sleep(200);
  const ups0 = r1.posts.filter(p => p.url === '/api/update/upload');
  check('Upload without login posts once but carries no valid token',
    ups0.length === 1 && ups0[0].headers['X-Admin-Token'] !== STUB_TOKEN);
  check('Upload without login shows Het phien in status line',
    (document.getElementById('updUploadStatus').textContent || '').includes('Hết phiên'));
  check('Settings body stays hidden after 401',
    document.getElementById('settingsBody').style.display === 'none');

  // log in, then the same upload succeeds
  await login(r1);
  check('Settings body visible after login',
    document.getElementById('settingsBody').style.display === '');
  check('Settings lock prompt hidden after login',
    document.getElementById('settingsLocked').style.display === 'none');

  // no file selected -> toast, no POST
  Object.defineProperty(document.getElementById('updFile'), 'files', { value: [], configurable: true });
  r1.posts.length = 0;
  click('updUpload');
  await sleep(150);
  check('Upload with no file posts nothing',
    r1.posts.filter(p => p.url === '/api/update/upload').length === 0);
  check('Upload with no file shows toast text',
    (document.getElementById('toast').textContent || '').includes('Chọn file APK trước'));

  // file selected -> exactly one multipart POST with field "apk" + token
  const file = new window.File([new Uint8Array([0x50, 0x4b, 0x03, 0x04])], 'KaraokeYouTube.apk',
    { type: 'application/vnd.android.package-archive' });
  Object.defineProperty(document.getElementById('updFile'), 'files', { value: [file], configurable: true });
  r1.posts.length = 0; r1.gets.length = 0;
  click('updUpload');
  await sleep(200);
  const ups = r1.posts.filter(p => p.url === '/api/update/upload');
  check('Upload with file posts /api/update/upload exactly once', ups.length === 1);
  check('Upload posts multipart FormData', ups.length === 1 && ups[0].isFormData === true);
  check('Upload FormData field apk is the chosen file',
    ups.length === 1 && ups[0].formApk && ups[0].formApk.name === 'KaraokeYouTube.apk');
  check('Upload sends X-Admin-Token header',
    ups.length === 1 && ups[0].headers['X-Admin-Token'] === STUB_TOKEN);
  const st1 = document.getElementById('updUploadStatus').textContent || '';
  check('Success status line shows version + bytes',
    st1.includes('1.0.48-pinggy') && st1.includes('2830958'));
  check('updFoot ran after upload (GET /api/state)',
    r1.gets.filter(u => u === '/api/state').length >= 1);
  r1.dom.window.close();

  // ---- run 2: server rejects the upload ----
  const r2 = makeDom(null, { uploadError: true });
  const d2 = r2.dom.window.document;
  await sleep(300);
  await login(r2);
  const file2 = new r2.dom.window.File([new Uint8Array([0x50, 0x4b])], 'KaraokeYouTube.apk',
    { type: 'application/vnd.android.package-archive' });
  Object.defineProperty(d2.getElementById('updFile'), 'files', { value: [file2], configurable: true });
  d2.getElementById('updUpload').click();
  await sleep(200);
  const st2 = d2.getElementById('updUploadStatus').textContent || '';
  check('Error status line shows Loi + server message',
    st2.includes('Lỗi') && st2.includes('không mới hơn'));
  r2.dom.window.close();

  // ---- run 3: old buttons still work (behind the gate, with token) ----
  const r3 = makeDom();
  const d3 = r3.dom.window.document;
  await sleep(300);
  await login(r3);
  r3.posts.length = 0;
  d3.getElementById('updCheck').click();
  await sleep(100);
  const chk = r3.posts.filter(p => p.url === '/api/update/check');
  check('Kiem tra ngay posts /api/update/check exactly once', chk.length === 1);
  check('Kiem tra ngay sends X-Admin-Token',
    chk.length === 1 && chk[0].headers['X-Admin-Token'] === STUB_TOKEN);
  r3.posts.length = 0;
  d3.getElementById('authClientId').value = 'TEST-CLIENT-ID.apps.googleusercontent.com';
  d3.getElementById('authClientSecret').value = 'TEST-SECRET-VALUE';
  d3.getElementById('authSecretSave').click();
  await sleep(150);
  check('authSecretSave still posts /api/auth/secret exactly once',
    r3.posts.filter(p => p.url === '/api/auth/secret').length === 1);
  r3.posts.length = 0;
  d3.getElementById('fixRefresh').click();
  await sleep(100);
  check('fixRefresh still posts /api/fix action=refresh exactly once',
    r3.posts.filter(p => p.url === '/api/fix' && p.body && p.body.action === 'refresh').length === 1);
  r3.dom.window.close();

  // ---- run 4: v1.0.47 authLogin happy path ----
  const r4 = makeDom();
  const d4 = r4.dom.window.document;
  await sleep(300);
  check('authLogin button exists', !!d4.getElementById('authLogin'));
  r4.opened.length = 0;
  d4.getElementById('authLogin').click();
  // synchronous: window.open must already have fired, before any await
  check('window.open called synchronously on click with about:blank',
    r4.opened.length === 1 && r4.opened[0][0] === 'about:blank' && r4.opened[0][1] === '_blank');
  check('exactly one fake tab opened', r4.wins.length === 1);
  await sleep(200);
  check('blank tab steered to the auth URL after fetch resolves',
    r4.wins.length === 1 && r4.wins[0]._loc === AUTH_URL);
  check('blank tab NOT closed on success', r4.wins[0].closeCalls === 0);
  check('same-tab fallback NOT used on success (no navigation attempted)',
    r4.navAttempts.filter(m => m.includes('navigation to another Document')).length === 0);
  check('no error toast on success',
    !(d4.getElementById('toast').textContent || '').includes('Mất kết nối'));
  r4.dom.window.close();

  // ---- run 5: window.open blocked (returns null) -> same-tab fallback ----
  const r5 = makeDom(null, { openMode: 'null' });
  const d5 = r5.dom.window.document;
  await sleep(300);
  d5.getElementById('authLogin').click();
  check('window.open still attempted synchronously when blocked',
    r5.opened.length === 1 && r5.opened[0][0] === 'about:blank');
  await sleep(200);
  check('blocked popup falls back to same-tab navigation (jsdom navigation attempt)',
    r5.navAttempts.filter(m => m.includes('navigation to another Document')).length === 1);
  check('fallback navigates to the fetched auth URL (handler code)',
    html.includes('location.href=s.url'));
  r5.dom.window.close();

  // ---- run 6: /api/auth/url fetch rejects -> blank tab closed + toast ----
  const r6 = makeDom(null, { authUrlMode: 'error' });
  const d6 = r6.dom.window.document;
  await sleep(300);
  d6.getElementById('authLogin').click();
  check('blank tab opened before failing fetch', r6.wins.length === 1);
  await sleep(200);
  check('blank tab closed on fetch error', r6.wins[0].closeCalls === 1);
  check('fetch error shows Mat ket noi toast',
    (d6.getElementById('toast').textContent || '').includes('Mất kết nối tới thiết bị.'));
  check('no navigation on fetch error',
    r6.navAttempts.filter(m => m.includes('navigation to another Document')).length === 0);
  r6.dom.window.close();

  // ---- run 7: /api/auth/url returns !ok -> blank tab closed + server toast ----
  const r7 = makeDom(null, { authUrlMode: 'notok' });
  const d7 = r7.dom.window.document;
  await sleep(300);
  d7.getElementById('authLogin').click();
  await sleep(200);
  check('blank tab closed on !ok response', r7.wins.length === 1 && r7.wins[0].closeCalls === 1);
  check('!ok shows server toast (Chua nhap Client ID/secret)',
    (d7.getElementById('toast').textContent || '').includes('Chưa nhập Client ID/secret'));
  check('no navigation on !ok response',
    r7.navAttempts.filter(m => m.includes('navigation to another Document')).length === 0);
  r7.dom.window.close();

  // ---- run 8: admin gate — locked by default, wrong vs correct password ----
  const r8 = makeDom();
  const d8 = r8.dom.window.document;
  await sleep(300);
  check('Settings body hidden by default',
    d8.getElementById('settingsBody').style.display === 'none');
  check('Settings lock prompt shown by default',
    d8.getElementById('settingsLocked').style.display === '');
  check('adminPass input + adminLoginBtn exist',
    !!d8.getElementById('adminPass') && !!d8.getElementById('adminLoginBtn'));
  check('qualitySel defaults to first option before sync (auto)',
    d8.getElementById('qualitySel').value === 'auto');
  // wrong password
  r8.posts.length = 0;
  await login(r8, 'WRONG-PASS');
  const lg = r8.posts.filter(p => p.url === '/api/admin/login');
  check('Wrong password posts /api/admin/login exactly once', lg.length === 1);
  check('Wrong password shows Sai mat khau toast',
    (d8.getElementById('toast').textContent || '').includes('Sai mật khẩu'));
  check('Settings body stays hidden after wrong password',
    d8.getElementById('settingsBody').style.display === 'none');
  check('No admin token stored after wrong password',
    r8.dom.window.sessionStorage.getItem('adminToken') === null);
  // correct stub password
  r8.gets.length = 0;
  await login(r8);
  check('Correct password stores the token in sessionStorage',
    r8.dom.window.sessionStorage.getItem('adminToken') === STUB_TOKEN);
  check('Settings body visible after correct password',
    d8.getElementById('settingsBody').style.display === '');
  check('Settings lock prompt hidden after correct password',
    d8.getElementById('settingsLocked').style.display === 'none');
  check('updFoot ran after unlock (GET /api/state)',
    r8.gets.filter(u => u === '/api/state').length >= 1);
  check('qualitySel synced from state videoQualityPref (1080p60)',
    d8.getElementById('qualitySel').value === '1080p60');
  r8.dom.window.close();

  // ---- run 9: quality selector persists + applies ----
  const r9 = makeDom();
  const d9 = r9.dom.window.document;
  await sleep(300);
  await login(r9);
  check('qualitySel starts at saved default 1080p60',
    d9.getElementById('qualitySel').value === '1080p60');
  const sel = d9.getElementById('qualitySel');
  sel.value = '720p';
  r9.posts.length = 0;
  sel.dispatchEvent(new r9.dom.window.Event('change', { bubbles: true }));
  await sleep(150);
  const qp = r9.posts.filter(p => p.url === '/api/quality');
  check('Quality change posts /api/quality exactly once', qp.length === 1);
  check('Quality change posts quality=720p',
    qp.length === 1 && qp[0].body && qp[0].body.quality === '720p');
  check('Quality change sends X-Admin-Token',
    qp.length === 1 && qp[0].headers['X-Admin-Token'] === STUB_TOKEN);
  check('Quality change persisted in mock (getQuality 720p)', r9.getQuality() === '720p');
  check('Quality change shows Da luu chat luong toast',
    (d9.getElementById('toast').textContent || '').includes('Đã lưu chất lượng: 720p'));
  r9.dom.window.close();

  // ---- run 10: real quality display from /api/state ----
  const r10 = makeDom({
    current: { title: 'Test Song', artist: 'Test Artist', thumb: '' },
    videoQuality: '1080p60', videoWidth: 1920, videoHeight: 1080, videoFps: 60,
    videoQualityPref: '1080p60'
  });
  const d10 = r10.dom.window.document;
  await sleep(400); // refresh() runs on load + every 2.5s
  check('Now Playing shows real quality 1080p60 · 1920×1080',
    (d10.getElementById('npQuality').textContent || '') === '1080p60 · 1920×1080');
  r10.dom.window.close();
  const r10b = makeDom(); // nothing playing: current null, no quality
  const d10b = r10b.dom.window.document;
  await sleep(400);
  check('Now Playing quality empty when nothing is playing',
    (d10b.getElementById('npQuality').textContent || '') === '');
  r10b.dom.window.close();

  // ---- run 11: expired session -> 401 re-locks the tab ----
  const r11 = makeDom();
  const d11 = r11.dom.window.document;
  await sleep(300);
  await login(r11);
  check('Body visible after login (run 11)', d11.getElementById('settingsBody').style.display === '');
  r11.dom.window.sessionStorage.removeItem('adminToken'); // session expired
  r11.posts.length = 0;
  d11.getElementById('updCheck').click();
  await sleep(150);
  const chk11 = r11.posts.filter(p => p.url === '/api/update/check');
  check('Expired session still posts (no valid token)', chk11.length === 1);
  check('Expired session sends no valid token',
    chk11.length === 1 && chk11[0].headers['X-Admin-Token'] !== STUB_TOKEN);
  check('401 shows Het phien toast',
    (d11.getElementById('toast').textContent || '').includes('Hết phiên'));
  check('401 re-locks Settings (body hidden again)',
    d11.getElementById('settingsBody').style.display === 'none');
  check('401 re-shows the lock prompt',
    d11.getElementById('settingsLocked').style.display === '');
  r11.dom.window.close();

  let pass = 0;
  for (const [s, n] of results) { console.log(s + ' ' + n); if (s === 'PASS') pass++; }
  console.log(pass + '/' + results.length + ' PASS');
  process.exit(pass === results.length ? 0 : 1);
})().catch(e => { console.error('TEST ERROR', e); process.exit(2); });
