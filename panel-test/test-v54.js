// jsdom panel test for v1.0.54 — real PAGE extracted from source
// (round-trip verified string-identical after re-injection).
// NEW (v1.0.54): panel animation + press feedback
//  1. Ripple: pointerdown on any button/row spawns a .rip span that
//     is removed after ~480ms (visual only, never blocks swipe/click).
//  2. Press CSS: button:active scale(.96), .row:active background,
//     nav button pop, progress bar width transition, sheet slide-up,
//     toast slide/fade via .show class, tab switch .tabIn animation.
//  3. Shimmer skeletons: 2 .skel rows appear while the next search /
//     channel page loads, and are gone after the response.
//  4. REGRESSION: swipe-right enqueue on search rows, swipe-right
//     delete on queue rows, infinite-scroll dedup (from v53).
// NEW (v1.0.53):
//  1. Search filter chips (Tất cả / Video / Kênh): /api/search
//     gains type=all|video|channel; results carry kind video|channel;
//     channel rows show round avatar + subs + video count.
//  2. Channel view: tapping a channel row opens /api/channel/videos
//     (videos with play/enqueue rows, back button, own infinite scroll).
//  3. Swipe RIGHT on a SEARCH row adds to the queue (swipeEnq):
//     row slides with the finger, toast "Đã thêm vào hàng chờ",
//     queue badge updates. Vertical-dominant motion must NOT trigger
//     it (scroll stays intact). Swipe LEFT on a search row still
//     opens the playlist sheet.
//  4. Infinite scroll via InnerTube continuation: bottom load appends
//     the next page (no duplicate rows), stops when continuation is
//     empty (bMore hides). No hard result cap.
//  5. REGRESSION: queue tab right-swipe is still DELETE (untouched
//     handler), queue rows keep drag + swipe-left playlist.
// SECURITY: the mock stubs the login with a fake password ('TEST-PASS')
// and a fake token ('TEST-TOKEN-UUID'). The real default password
// NEVER appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v54-page.html', 'utf-8');
const STUB_PASS = 'TEST-PASS';
const STUB_TOKEN = 'TEST-TOKEN-UUID';

// --- mock search backend: continuation-paged, like InnerTube ---
const V1 = { id: 'v1', kind: 'video', title: 'ĐÓN ĐAU VÔ CÙNG', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/v1/hqdefault.jpg', duration: 208, durationMs: 208000, durationText: '3:28' };
const V2 = { id: 'v2', kind: 'video', title: 'HẠ CÒN VƯƠNG NẮNG', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/v2/hqdefault.jpg', duration: 245, durationMs: 245000, durationText: '4:05' };
const V3 = { id: 'v3', kind: 'video', title: 'TÌNH THU SAO HẠ BUỒN', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/v3/hqdefault.jpg', duration: 309, durationMs: 309000, durationText: '5:09' };
const CH1 = { id: 'ch1', kind: 'channel', title: 'DatKaa Official', thumb: 'https://yt3.ggpht.com/avatar1', subs: '962 N người đăng ký', videoCount: '75 video', handle: '@DatKaaOfficial' };
const CV1 = { id: 'cv1', kind: 'video', title: 'LẶNG NHÌN LÁ RƠI', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/cv1/hqdefault.jpg', duration: 240, durationMs: 240000, durationText: '4:00' };
const CV2 = { id: 'cv2', kind: 'video', title: 'Karaoke Đớn Đau Vô Cùng (Tone Nữ)', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/cv2/hqdefault.jpg', duration: 205, durationMs: 205000, durationText: '3:25' };
const CV3 = { id: 'cv3', kind: 'video', title: 'Đông Phai Mờ Dáng Ai', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/cv3/hqdefault.jpg', duration: 213, durationMs: 213000, durationText: '3:33' };

const SEARCH_PAGES = {
  'all|': { results: [V1, CH1, V2], continuation: 'TOK2' },
  'all|TOK2': { results: [V2, V3], continuation: '' }, // V2 repeats: dedup must drop it
  'video|': { results: [V1, V2, V3], continuation: '' },
  'channel|': { results: [CH1], continuation: '' },
};
const CH_PAGES = {
  'ch1|': { channel: CH1, results: [CV1, CV2], continuation: 'CHTOK2' },
  'ch1|CHTOK2': { channel: CH1, results: [CV2, CV3], continuation: '' }, // CV2 repeats: dedup
};

function makeDom(stateOverride, opts) {
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const navAttempts = [];
  const openMode = opts && opts.openMode;
  let quality = (opts && opts.quality) || '1080p60';
  const warp = { enabled: false, state: 'off', ip: '', error: '' };
  const mockQueue = []; // live queue: /api/enqueue pushes, /api/state returns it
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
        const qOf = (u) => {
          const out = {};
          const qi = u.indexOf('?');
          if (qi < 0) return out;
          u.slice(qi + 1).split('&').forEach(kv => { const [k, v] = kv.split('='); if (k) out[decodeURIComponent(k)] = decodeURIComponent(v || ''); });
          return out;
        };
        if (up.includes('/api/state')) obj = Object.assign({
          ok: true, state: '1,0,0,0,0,', queue: mockQueue, current: mockQueue[0] || null,
          index: 0, volume: 100, pinggyPro: true, pinggyUrl: 'https://oculdkcqgo.a.pinggy.link',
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
        else if (up.includes('/api/search')) {
          const q = qOf(up);
          const key = (q.type || 'all') + '|' + (q.continuation || '');
          const pg = SEARCH_PAGES[key];
          obj = pg ? { ok: true, results: pg.results, continuation: pg.continuation, type: q.type || 'all' }
                   : { ok: true, results: [], continuation: '', type: q.type || 'all' };
        } else if (up.includes('/api/channel/videos')) {
          const q = qOf(up);
          const key = (q.channelId || '') + '|' + (q.continuation || '');
          const pg = CH_PAGES[key];
          obj = pg ? { ok: true, channel: pg.channel, results: pg.results, continuation: pg.continuation }
                   : { ok: false, error: 'Không lấy được video của kênh' };
        } else if (up.includes('/api/enqueue')) {
          if (body && body.id) mockQueue.push({ id: body.id, title: body.title || '', artist: body.artist || '', thumb: body.thumb || '', duration: +(body.duration || 0) });
          obj = { ok: true };
        } else if (up.includes('/api/control')) {
          if (body && body.action === 'remove') {
            const idx = +(body.index || 0);
            if (idx >= 0 && idx < mockQueue.length) mockQueue.splice(idx, 1);
          }
          obj = { ok: true };
        } else if (up.includes('/api/playlists')) obj = { ok: true, playlists: [] };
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
  return { dom, posts, gets, opened, wins, navAttempts, mockQueue,
    getQuality: () => quality, getWarp: () => ({ ...warp }),
    setWarp: (o) => { Object.assign(warp, o); } };
}

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

// dispatch a pointer gesture on an element (MouseEvent carries clientX/Y;
// the panel handlers only read clientX/clientY/pointerId/target)
function gesture(win, el, moves) {
  const mk = (type, x, y) => new win.MouseEvent(type, { bubbles: true, cancelable: true, clientX: x, clientY: y });
  el.dispatchEvent(mk('pointerdown', moves[0][0], moves[0][1]));
  for (let i = 1; i < moves.length; i++) el.dispatchEvent(mk('pointermove', moves[i][0], moves[i][1]));
  el.dispatchEvent(mk('pointerup', moves[moves.length - 1][0], moves[moves.length - 1][1]));
}

async function doSearch(r, q) {
  const d = r.dom.window.document;
  d.getElementById('q').value = q;
  d.getElementById('q').dispatchEvent(new r.dom.window.KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
  await sleep(250);
}

(async () => {
  const styleText = (() => {
    const d = new (require('jsdom').JSDOM)('<!DOCTYPE html><html><head></head><body></body></html>').window.document;
    return require('fs').readFileSync('/tmp/v54-page.html', 'utf-8');
  })();
  const css = styleText.slice(styleText.indexOf('<style>') + 7, styleText.indexOf('</style>'));

  // ---- run 1: press-feedback CSS rules exist ----
  check('CSS: button:active scale(.96)', css.includes('button:active{transform:scale(.96)'));
  check('CSS: .row:active background (no transform — swipe owns it)',
    css.includes('.row:active{background-color:#181820}'));
  check('CSS: ripple keyframes + .rip rule',
    css.includes('@keyframes ripA') && css.includes('.rip{position:absolute'));
  check('CSS: toast .show slide/fade', css.includes('#toast.show{opacity:1'));
  check('CSS: sheet slide-up on .open', css.includes('.sheet.open{display:block;animation:sheetUp'));
  check('CSS: tab switch animation .tabIn', css.includes('.tabIn{animation:tabIn'));
  check('CSS: skeleton shimmer .skel', css.includes('.skel{') && css.includes('@keyframes shim'));
  check('CSS: progress bar width transition', css.includes('.prog .bar i{') && css.includes('transition:width .25s linear'));
  check('CSS: nav pop on .on', css.includes('nav button.on{animation:navPop'));

  // ---- run 2: ripple on button press + removal ----
  const r2 = makeDom();
  const d2 = r2.dom.window.document;
  await sleep(300);
  const btnQ = d2.getElementById('tabBtnQueue');
  btnQ.dispatchEvent(new r2.dom.window.MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 50, clientY: 20 }));
  check('Ripple span appears inside pressed tab button', btnQ.querySelectorAll('.rip').length === 1);
  await sleep(600);
  check('Ripple span removed after ~480ms', btnQ.querySelectorAll('.rip').length === 0);
  r2.dom.window.close();

  // ---- run 3: tab switch adds .tabIn to the shown panel ----
  const r3 = makeDom();
  const d3 = r3.dom.window.document;
  await sleep(300);
  d3.getElementById('tabBtnQueue').click();
  check('Queue tab panel gets .tabIn on switch', d3.getElementById('tabQueue').classList.contains('tabIn'));
  d3.getElementById('tabBtnSearch').click();
  check('Search tab panel gets .tabIn on switch back', d3.getElementById('tabSearch').classList.contains('tabIn'));
  r3.dom.window.close();

  // ---- run 4: toast uses .show class (slide/fade) ----
  const r4 = makeDom();
  const d4 = r4.dom.window.document;
  await sleep(300);
  r4.dom.window.toast('Kiểm tra toast');
  const t4 = d4.getElementById('toast');
  check('Toast shows .show class when triggered', t4.classList.contains('show') && t4.textContent === 'Kiểm tra toast');
  await sleep(2800);
  check('Toast .show removed after timeout', !t4.classList.contains('show'));
  r4.dom.window.close();

  // ---- run 5: skeleton rows while loading more search results ----
  const r5 = makeDom();
  const d5 = r5.dom.window.document;
  await sleep(300);
  await doSearch(r5, 'datkaa');
  check('Search page 1 renders rows', d5.querySelectorAll('#results .row').length === 3);
  d5.getElementById('bMore').click(); // triggers loadPage() page 2 (TOK2)
  check('2 skeleton rows appear synchronously while page 2 loads',
    d5.querySelectorAll('#results .skel').length === 2);
  await sleep(250);
  check('Skeleton rows removed after page 2 response',
    d5.querySelectorAll('#results .skel').length === 0);
  check('Page 2 appended (dedup: V2 repeat dropped, total 4 rows)',
    d5.querySelectorAll('#results .row').length === 4);
  r5.dom.window.close();

  // ---- run 6: skeleton rows on channel page 2 ----
  const r6 = makeDom();
  const d6 = r6.dom.window.document;
  await sleep(300);
  await doSearch(r6, 'datkaa');
  const chRow6 = d6.querySelector('#results .chrow');
  chRow6.click();
  await sleep(250);
  check('Channel view opens with 2 videos', d6.querySelectorAll('#chResults .row').length === 2);
  d6.getElementById('chMore').click(); // page 2 (CHTOK2)
  check('2 skeleton rows appear while channel page 2 loads',
    d6.querySelectorAll('#chResults .skel').length === 2);
  await sleep(250);
  check('Channel skeleton rows removed after response',
    d6.querySelectorAll('#chResults .skel').length === 0);
  check('Channel page 2 appended (dedup: CV2 repeat dropped, total 3 rows)',
    d6.querySelectorAll('#chResults .row').length === 3);
  r6.dom.window.close();

  // ---- run 7 (REGRESSION): search swipe-right still enqueues, ripple does not break it ----
  const r7 = makeDom();
  const d7 = r7.dom.window.document;
  await sleep(300);
  await doSearch(r7, 'datkaa');
  const sRow = d7.querySelectorAll('#results .swrap .row')[0];
  sRow.dispatchEvent(new r7.dom.window.MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 100, clientY: 50 }));
  check('Ripple appears on search row pointerdown', sRow.querySelectorAll('.rip').length === 1);
  gesture(r7.dom.window, sRow, [[100, 50], [160, 52], [210, 52]]);
  await sleep(400);
  const enq = r7.posts.filter(p => p.url === '/api/enqueue');
  check('Search right-swipe still posts /api/enqueue', enq.length === 1);
  check('Toast shows after swipe-enqueue', d7.getElementById('toast').classList.contains('show'));
  r7.dom.window.close();

  // ---- run 8 (REGRESSION): queue right-swipe still DELETES ----
  const r8 = makeDom();
  const d8 = r8.dom.window.document;
  await sleep(300);
  r8.mockQueue.push(
    { id: 'q1', title: 'Bài một', artist: 'Ca sĩ A', thumb: '', duration: 100 },
    { id: 'q2', title: 'Bài hai', artist: 'Ca sĩ B', thumb: '', duration: 120 });
  d8.getElementById('tabBtnQueue').click();
  await sleep(2800);
  const qRows = d8.querySelectorAll('#queue .swrap .row');
  check('Queue renders 2 rows from mock state', qRows.length === 2);
  r8.posts.length = 0;
  gesture(r8.dom.window, qRows[0], [[100, 50], [160, 52], [210, 52]]);
  await sleep(400);
  const rem = r8.posts.filter(p => p.url === '/api/control' && p.body && p.body.action === 'remove');
  check('Queue right-swipe posts /api/control action=remove (NOT enqueue)',
    rem.length === 1 && r8.posts.filter(p => p.url === '/api/enqueue').length === 0);
  check('Queue row removed after right-swipe', d8.querySelectorAll('#queue .row').length === 1);
  r8.dom.window.close();

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v54: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v54 crashed:', e); process.exit(2); });
