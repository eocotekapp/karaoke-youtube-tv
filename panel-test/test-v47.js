// jsdom panel test for v1.0.47 — real PAGE extracted from the built dex
// (string-identical to source, verified).
// NEW (v1.0.47 fix): tapping "Đăng nhập bằng Google" did nothing on iPhone
// Safari — the old handler fetched /api/auth/url and THEN called
// window.open(url), which iOS blocks as a popup because it is async.
// The fix opens the tab synchronously in the click handler
// (window.open('about:blank','_blank')), then steers it to the auth URL
// once the fetch resolves; if window.open returns null, it falls back to
// same-tab navigation (location.href = url). Proves: window.open is called
// synchronously on click with 'about:blank'; after the fetch resolves the
// blank tab's location is the auth URL; with window.open blocked (null)
// location.href is set instead; on fetch failure the blank tab is closed
// and the toast shows. Also re-proves the v1.0.46 upload card + old buttons.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v47-page.html', 'utf-8');
const AUTH_URL = 'https://accounts.google.com/o/oauth2/v2/auth?client_id=TESTID&state=TESTSTATE';

function makeDom(stateOverride, opts) {
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const navAttempts = [];
  const uploadError = opts && opts.uploadError;
  const openMode = opts && opts.openMode; // 'null' = popup blocked
  const authUrlMode = opts && opts.authUrlMode; // 'notok' | 'error'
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
        if (method === 'POST') posts.push({ url, body, isFormData, formApk });
        else gets.push(url);
        let obj;
        if (String(url).includes('/api/state')) obj = Object.assign({
          ok: true, state: '1,0,0,0,0,', queue: [], current: null,
          volume: 100, pinggyPro: true, pinggyUrl: 'https://oculdkcqgo.a.pinggy.link',
          updateState: 'none', autoUpdate: true, updateAvailable: false,
          authSignedIn: false, authAccount: '', authSource: 'none',
          authExpired: false, authHasClient: false
        }, stateOverride || {});
        else if (String(url).includes('/api/update/upload'))
          obj = uploadError
            ? { ok: false, error: 'Bản 46 không mới hơn bản đang chạy (47)' }
            : { ok: true, versionCode: 48, versionName: '1.0.47-pinggy', bytes: 2826860 };
        else if (String(url).includes('/api/auth/url')) {
          if (authUrlMode === 'error') return Promise.reject(new Error('net down'));
          obj = authUrlMode === 'notok'
            ? { ok: false, message: 'Chưa nhập Client ID/secret' }
            : { ok: true, url: AUTH_URL };
        }
        else if (String(url).includes('/api/pinggy/token')) obj = { ok: true, hasToken: true };
        else if (String(url).includes('/api/auth/secret')) obj = { ok: true, hasClient: true };
        else if (String(url).includes('/api/playlists')) obj = { ok: true, playlists: [] };
        else obj = { ok: true };
        const str = JSON.stringify(obj);
        // The panel wraps window.fetch with a Pinggy Caution shim that
        // calls r.clone().text() — the mock must honour that contract.
        return Promise.resolve({
          ok: true, status: 200,
          json: () => Promise.resolve(obj),
          text: () => Promise.resolve(str),
          clone: () => ({ text: () => Promise.resolve(str) })
        });
      };
    }
  });
  return { dom, posts, gets, opened, wins, navAttempts };
}

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

(async () => {
  // ---- run 1: upload card, happy path ----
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

  const click = (id) => { const el = document.getElementById(id); if (!el) return false; el.click(); return true; };

  // no file selected -> toast, no POST
  r1.posts.length = 0;
  click('updUpload');
  await sleep(150);
  check('Upload with no file posts nothing',
    r1.posts.filter(p => p.url === '/api/update/upload').length === 0);
  check('Upload with no file shows toast text',
    (document.getElementById('toast').textContent || '').includes('Chọn file APK trước'));

  // file selected -> exactly one multipart POST with field "apk"
  const file = new window.File([new Uint8Array([0x50, 0x4b, 0x03, 0x04])], 'KaraokeYouTube.apk',
    { type: 'application/vnd.android.package-archive' });
  const input = document.getElementById('updFile');
  Object.defineProperty(input, 'files', { value: [file], configurable: true });
  r1.posts.length = 0; r1.gets.length = 0;
  click('updUpload');
  await sleep(200);
  const ups = r1.posts.filter(p => p.url === '/api/update/upload');
  check('Upload with file posts /api/update/upload exactly once', ups.length === 1);
  check('Upload posts multipart FormData', ups.length === 1 && ups[0].isFormData === true);
  check('Upload FormData field apk is the chosen file',
    ups.length === 1 && ups[0].formApk && ups[0].formApk.name === 'KaraokeYouTube.apk');
  const st1 = document.getElementById('updUploadStatus').textContent || '';
  check('Success status line shows version + bytes',
    st1.includes('1.0.47-pinggy') && st1.includes('2826860'));
  check('updFoot ran after upload (GET /api/state)',
    r1.gets.filter(u => u === '/api/state').length >= 1);
  r1.dom.window.close();

  // ---- run 2: server rejects the upload ----
  const r2 = makeDom(null, { uploadError: true });
  const d2 = r2.dom.window.document;
  await sleep(300);
  const file2 = new r2.dom.window.File([new Uint8Array([0x50, 0x4b])], 'KaraokeYouTube.apk',
    { type: 'application/vnd.android.package-archive' });
  Object.defineProperty(d2.getElementById('updFile'), 'files', { value: [file2], configurable: true });
  d2.getElementById('updUpload').click();
  await sleep(200);
  const st2 = d2.getElementById('updUploadStatus').textContent || '';
  check('Error status line shows Loi + server message',
    st2.includes('Lỗi') && st2.includes('không mới hơn'));
  r2.dom.window.close();

  // ---- run 3: old buttons still work ----
  const r3 = makeDom();
  const d3 = r3.dom.window.document;
  await sleep(300);
  r3.posts.length = 0;
  d3.getElementById('updCheck').click();
  await sleep(100);
  check('Kiem tra ngay posts /api/update/check exactly once',
    r3.posts.filter(p => p.url === '/api/update/check').length === 1);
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

  let pass = 0;
  for (const [s, n] of results) { console.log(s + ' ' + n); if (s === 'PASS') pass++; }
  console.log(pass + '/' + results.length + ' PASS');
  process.exit(pass === results.length ? 0 : 1);
})().catch(e => { console.error('TEST ERROR', e); process.exit(2); });
