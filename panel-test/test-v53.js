// jsdom panel test for v1.0.53 — real PAGE extracted from source
// (round-trip verified string-identical after re-injection).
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

const html = fs.readFileSync('/tmp/v53-page.html', 'utf-8');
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
  // ---- run 1: chips + mixed results (video + channel rows) ----
  const r1 = makeDom();
  const d1 = r1.dom.window.document;
  await sleep(300);
  check('Filter chips present (Tat ca / Video / Kenh)',
    !!d1.getElementById('typeChips')
    && ['all', 'video', 'channel'].every(t => !!d1.querySelector('#typeChips button[data-t="' + t + '"]')));
  check('Chip "Tat ca" is on by default',
    (d1.querySelector('#typeChips button[data-t="all"]').className || '') === 'on');
  await doSearch(r1, 'datkaa');
  const rows1 = d1.querySelectorAll('#results .row');
  check('Search "datkaa" renders 3 rows (2 video + 1 channel)', rows1.length === 3);
  const chRow = d1.querySelector('#results .chrow');
  check('Channel row has .chrow class (round avatar)', !!chRow);
  check('Channel row shows subs + video count',
    chRow && (chRow.textContent || '').includes('962 N người đăng ký')
    && (chRow.textContent || '').includes('75 video'));
  check('Channel row has "Xem kênh" button',
    chRow && (chRow.textContent || '').includes('Xem kênh'));
  check('First search fetch used type=all, no continuation',
    r1.gets.some(u => u.includes('/api/search') && u.includes('type=all') && !u.includes('continuation')));
  check('bMore visible while continuation exists',
    d1.getElementById('bMore').style.display !== 'none');
  check('No credential/token value in page text',
    !(d1.body.textContent || '').includes('e48ab664'));

  // ---- run 2: infinite scroll — page 2 appends, dedups, then stops ----
  const before = d1.querySelectorAll('#results .row').length;
  r1.gets.length = 0;
  d1.getElementById('bMore').click();
  await sleep(250);
  const rows2 = d1.querySelectorAll('#results .row');
  check('Page 2 fetch carried continuation=TOK2',
    r1.gets.some(u => u.includes('/api/search') && u.includes('continuation=TOK2')));
  check('Page 2 appended 1 new row (V2 duplicate dropped)', rows2.length === before + 1);
  check('New row is V3 (no duplicates of V2)',
    (d1.getElementById('results').textContent || '').includes('TÌNH THU SAO HẠ BUỒN'));
  check('bMore hidden when continuation is empty',
    d1.getElementById('bMore').style.display === 'none');

  // ---- run 3: swipe RIGHT on a search row adds to queue (no button) ----
  r1.posts.length = 0;
  const rowV1 = d1.querySelectorAll('#results .swrap .row')[0];
  gesture(r1.dom.window, rowV1, [[100, 50], [150, 52], [200, 52]]);
  await sleep(300);
  const enq = r1.posts.filter(p => p.url === '/api/enqueue' && p.body && p.body.id === 'v1');
  check('Swipe right on search row posts /api/enqueue id=v1 exactly once', enq.length === 1);
  check('Swipe right shows toast "Đã thêm vào hàng chờ"',
    (d1.getElementById('toast').textContent || '').includes('Đã thêm vào hàng chờ'));
  check('Queue badge shows 1 after swipe-enqueue',
    d1.getElementById('qBdg').textContent === '1'
    && d1.getElementById('qBdg').style.display !== 'none');
  check('Search row still present after swipe-enqueue (not deleted)',
    d1.querySelectorAll('#results .row').length === rows2.length);

  // ---- run 4: vertical-dominant motion does NOT enqueue (scroll intact) ----
  r1.posts.length = 0;
  const rowV3 = d1.querySelectorAll('#results .swrap .row')[2];
  gesture(r1.dom.window, rowV3, [[100, 50], [104, 90], [106, 130]]);
  await sleep(200);
  check('Vertical swipe does NOT post /api/enqueue',
    r1.posts.filter(p => p.url === '/api/enqueue').length === 0);

  // ---- run 5: swipe LEFT on a search row still opens the playlist sheet ----
  const rowV2 = d1.querySelectorAll('#results .swrap .row')[1];
  gesture(r1.dom.window, rowV2, [[200, 50], [150, 52], [100, 52]]);
  await sleep(250);
  check('Swipe left on search row opens playlist sheet',
    d1.getElementById('plSheet').classList.contains('open'));
  d1.getElementById('plClose').click();

  // ---- run 6: filter chip "Kênh" -> type=channel, only channel rows ----
  d1.querySelector('#typeChips button[data-t="channel"]').click();
  await sleep(250);
  check('Chip "Kênh" becomes on, "Tất cả" off',
    d1.querySelector('#typeChips button[data-t="channel"]').className === 'on'
    && d1.querySelector('#typeChips button[data-t="all"]').className === '');
  check('Channel filter fetch used type=channel',
    r1.gets.some(u => u.includes('/api/search') && u.includes('type=channel')));
  const rowsCh = d1.querySelectorAll('#results .row');
  check('Channel filter renders only the channel row', rowsCh.length === 1
    && !!d1.querySelector('#results .chrow'));
  // chip "Video" -> type=video, no channel rows
  d1.querySelector('#typeChips button[data-t="video"]').click();
  await sleep(250);
  check('Video filter fetch used type=video',
    r1.gets.some(u => u.includes('/api/search') && u.includes('type=video')));
  check('Video filter renders 3 videos, no channel row',
    d1.querySelectorAll('#results .row').length === 3 && !d1.querySelector('#results .chrow'));
  r1.dom.window.close();

  // ---- run 7: channel view — open, paginate, swipe-enqueue inside, back ----
  const r7 = makeDom();
  const d7 = r7.dom.window.document;
  await sleep(300);
  await doSearch(r7, 'datkaa');
  d7.querySelector('#results .chrow button').click();
  await sleep(250);
  check('Channel view visible after "Xem kênh"',
    d7.getElementById('chView').style.display !== 'none');
  check('Search results hidden while channel view open',
    d7.getElementById('results').style.display === 'none');
  check('Channel header shows name + subs',
    (d7.getElementById('chName').textContent || '') === 'DatKaa Official'
    && (d7.getElementById('chSubs').textContent || '').includes('962 N người đăng ký'));
  check('Channel videos fetch used /api/channel/videos?channelId=ch1',
    r7.gets.some(u => u.includes('/api/channel/videos') && u.includes('channelId=ch1')));
  check('Channel view renders 2 videos',
    d7.querySelectorAll('#chResults .row').length === 2);
  // channel infinite scroll
  r7.gets.length = 0;
  d7.getElementById('chMore').click();
  await sleep(250);
  check('Channel page 2 fetch carried continuation=CHTOK2',
    r7.gets.some(u => u.includes('/api/channel/videos') && u.includes('continuation=CHTOK2')));
  check('Channel page 2 appended 1 new video (CV2 duplicate dropped)',
    d7.querySelectorAll('#chResults .row').length === 3);
  check('Channel chMore hidden when continuation empty',
    d7.getElementById('chMore').style.display === 'none');
  // swipe-enqueue inside channel view
  r7.posts.length = 0;
  const chRow1 = d7.querySelectorAll('#chResults .swrap .row')[0];
  gesture(r7.dom.window, chRow1, [[100, 50], [160, 52], [210, 52]]);
  await sleep(300);
  check('Swipe right on a channel-view row enqueues cv1',
    r7.posts.filter(p => p.url === '/api/enqueue' && p.body && p.body.id === 'cv1').length === 1);
  // back to search
  d7.getElementById('chBack').click();
  await sleep(100);
  check('Back button returns to search results',
    d7.getElementById('chView').style.display === 'none'
    && d7.getElementById('results').style.display !== 'none');
  check('Search results intact after returning from channel view',
    d7.querySelectorAll('#results .row').length === 3);
  r7.dom.window.close();

  // ---- run 8 (REGRESSION): queue tab right-swipe is still DELETE ----
  const r8 = makeDom();
  const d8 = r8.dom.window.document;
  await sleep(300);
  r8.mockQueue.push(
    { id: 'q1', title: 'Bài một', artist: 'Ca sĩ A', thumb: '', duration: 100 },
    { id: 'q2', title: 'Bài hai', artist: 'Ca sĩ B', thumb: '', duration: 120 });
  d8.getElementById('tabBtnQueue').click();
  await sleep(2800); // refresh() polls every 2500ms; wait for a tick after seeding the queue
  const qRows = d8.querySelectorAll('#queue .swrap .row');
  check('Queue renders 2 rows from mock state', qRows.length === 2);
  r8.posts.length = 0;
  gesture(r8.dom.window, qRows[0], [[100, 50], [160, 52], [210, 52]]);
  await sleep(400); // delete waits 170ms then posts remove + refresh
  const rem = r8.posts.filter(p => p.url === '/api/control' && p.body && p.body.action === 'remove');
  check('Queue right-swipe posts /api/control action=remove (NOT enqueue)',
    rem.length === 1 && r8.posts.filter(p => p.url === '/api/enqueue').length === 0);
  check('Queue row removed after right-swipe',
    d8.querySelectorAll('#queue .row').length === 1);
  // queue swipe LEFT still opens playlist sheet
  const qRow2 = d8.querySelectorAll('#queue .swrap .row')[0];
  gesture(r8.dom.window, qRow2, [[200, 50], [150, 52], [100, 52]]);
  await sleep(250);
  check('Queue left-swipe still opens playlist sheet',
    d8.getElementById('plSheet').classList.contains('open'));
  r8.dom.window.close();

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v53: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v53 crashed:', e); process.exit(2); });
