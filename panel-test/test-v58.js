// jsdom panel test for v1.0.58 — real PAGE extracted from source
// (corrected extractor: Java \uXXXX escapes become real chars).
// User 2026-11-29 (v1.0.57, phone): 4 fixes in ONE build. CARDS FROZEN
// ("các card như hiện tại là ổn nhất rồi đừng đụng chỉnh lung tung nữa"):
// card 69px, padding 4px, gap ~9px, thumb 108x61 — all re-asserted here.
//  1. MARQUEE BUG (title only scrolls when the user does NOT touch the
//     page; any touch/scroll stops it permanently). Root causes (code
//     read): (a) swipe handler added .mq-pause on EVERY pointerdown on
//     a row (even a vertical-scroll start), and a missed pointerup/
//     pointercancel left it stuck; (b) fitMarquee re-ran on EVERY
//     resize (iPhone toolbar show/hide fires resize) and could drop
//     .mq-on on a transient measurement. Fixes: .mq-pause is added
//     ONLY once a horizontal swipe is CONFIRMED (pointermove:
//     |dx|>12 and |dx|>|dy|); removed on pointerup, pointercancel AND
//     page scroll; fitMarquee never tears down a running .mq-on (on
//     force/resize it only recomputes --mq-dur when the cached _w1
//     still exceeds clientWidth); resize handler re-measures ONLY when
//     window.innerWidth really changed (rzW guard).
//  2. TITLE SMALLER: .row .t 14px -> 12px (result rows only;
//     .now .t stays 15px). fitMarquee measures at the new size.
//  3. BUTTONS ONTO THE CHANNEL LINE: the 2 flat buttons (Play red +
//     queue grey) sit on the same row as the "Kênh · thời lượng" line,
//     title marquee full-width above, card stays 69px. Fix: .row .acts
//     gains align-self:flex-end in the unchanged 3-column flex row
//     [img][inf][acts] (row is align-items:center, content box 61px;
//     acts 44px tall bottom-aligned -> button centre ~39px vs .a line
//     centre ~38.7px, within ~1px). Tap area 36x44 unchanged.
//  4. INFINITE SCROLL — PANEL SIDE: loadPage's !s.ok branch set
//     searchDone=true PERMANENTLY + hid "Xem thêm kết quả" on ANY
//     failed page, so one failed continuation page killed pagination
//     forever (the .catch branch correctly did NOT set searchDone).
//     Fix: !s.ok on a NON-first page no longer sets searchDone —
//     keeps continuation, restores "Xem thêm kết quả" for manual
//     retry, next sentinel trigger retries. First page keeps the old
//     error display. Same fix in loadChPage (chDone/chMore).
//  4b. INFINITE SCROLL — BACKEND (root cause, proven separately by
//     the Java harness SearchParseHarness 13/13 on the REAL InnerTube
//     response): the box's /api/search?q=Mr+beast returned 21 results
//     with continuation '' because the InnerTube search parser CRASHED
//     with NPE in channelFromElement (attributedTitle is null for the
//     MrBeast/MrBeast Gaming element-format channel cards — the field
//     is a plain-string "title") and fell back to Invidious (20
//     results, no continuation). Fix: null-guards in YoutubeApi
//     (channelFromElement, nextContinuation, bestThumb/bestSource,
//     continuation loops, videoTabParams, parseBrowseVideos).
//     The panel-side retry (this file) covers the case where a page
//     fetch itself fails; the backend fix covers the missing
//     continuation. jsdom cannot test the Java backend — see harness.
// SECURITY: the mock stubs the login with a fake password ('TEST-PASS')
// and a fake token ('TEST-TOKEN-UUID'). The real default password
// NEVER appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v58-page.html', 'utf-8');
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
  // v1.0.58: fail-once injection for the retry tests (per-dom state).
  // failOnce: a page-2 fetch returns {ok:false} exactly once, then
  // succeeds — the v1.0.57 bug was that ONE such failure killed
  // pagination forever (searchDone=true + button hidden).
  const failOnce = {};
  if (opts && opts.failOnce) { failOnce['all|TOK2'] = 1; failOnce['ch1|CHTOK2'] = 1; }
  if (opts && opts.failFirst) { failOnce['all|'] = 1; }
  if (opts && opts.failFirstCh) { failOnce['ch1|'] = 1; }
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
          if (failOnce[key] > 0) { failOnce[key]--; obj = { ok: false, error: 'Lỗi thử (' + key + ')' }; }
          else {
            const pg = SEARCH_PAGES[key];
            obj = pg ? { ok: true, results: pg.results, continuation: pg.continuation, type: q.type || 'all' }
                     : { ok: true, results: [], continuation: '', type: q.type || 'all' };
          }
        } else if (up.includes('/api/channel/videos')) {
          const q = qOf(up);
          const key = (q.channelId || '') + '|' + (q.continuation || '');
          if (failOnce[key] > 0) { failOnce[key]--; obj = { ok: false, error: 'Lỗi thử kênh (' + key + ')' }; }
          else {
            const pg = CH_PAGES[key];
            obj = pg ? { ok: true, channel: pg.channel, results: pg.results, continuation: pg.continuation }
                     : { ok: false, error: 'Không lấy được video của kênh' };
          }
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

// stub layout widths in jsdom (no layout engine): scrollWidth/clientWidth
function stubW(el, sw, cw) {
  Object.defineProperty(el, 'scrollWidth', { value: sw, configurable: true });
  Object.defineProperty(el, 'clientWidth', { value: cw, configurable: true });
}

// extract one CSS rule body for a selector from the page <style>
function ruleBody(css, sel) {
  const esc = sel.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const m = css.match(new RegExp(esc + '\\{([^}]*)\\}'));
  return m ? m[1] : null;
}
function pxList(v) {
  return (v || '').trim().split(/\s+/).map(x => parseInt(x, 10) || 0);
}

(async () => {
  const pageText = fs.readFileSync('/tmp/v58-page.html', 'utf-8');
  const css = pageText.slice(pageText.indexOf('<style>') + 7, pageText.indexOf('</style>'));

  // ---- run 1: static checks for the 4 v1.0.58 fixes ----
  // (2) title 12px, now-playing title untouched at 15px
  const rowT = ruleBody(css, '.row .t');
  check('(2) Result title .row .t is 12px', rowT && rowT.includes('font-size:12px'));
  check('(2) Result title still 1 line, no "..." truncation', rowT && rowT.includes('white-space:nowrap') && !rowT.includes('ellipsis'));
  const nowT = ruleBody(css, '.now .t');
  check('(2) Now-playing title .now .t stays 15px (untouched)', nowT && nowT.includes('font-size:15px'));
  // (3) buttons onto the channel line: .acts bottom-aligned in the
  // unchanged 3-column flex row; buttons still flat 36x44
  const acts = ruleBody(css, '.row .acts');
  check('(3) .row .acts bottom-aligned with the channel line (align-self:flex-end)',
    acts && acts.includes('align-self:flex-end'));
  check('(3) .row .acts still inline-flex, 6px between icons, tap area kept',
    acts && acts.includes('display:inline-flex') && acts.includes('gap:6px'));
  const row = ruleBody(css, '.row');
  check('(3) Row is still the 3-column flex row (display:flex, align-items:center)',
    row && row.includes('display:flex') && row.includes('align-items:center'));
  const flatBtn = ruleBody(css, '.row button.flat');
  check('(3) Result buttons still flat 36x44, no circle', flatBtn
    && flatBtn.includes('width:36px') && flatBtn.includes('height:44px')
    && flatBtn.includes('border:0') && flatBtn.includes('background:transparent')
    && !flatBtn.includes('border-radius:50%'));
  // (1) marquee: exactly ONE add('mq-pause') in the whole page, and it
  // lives in addSwipe's pointermove (horizontal-confirmed), NOT in
  // pointerdown. The v1.0.57 bug: pointerdown added it on EVERY row
  // touch, and a missed pointerup/pointercancel stuck it forever.
  const pauseAdds = (pageText.match(/classList\.add\('mq-pause'\)/g) || []).length;
  check('(1) Exactly ONE classList.add(\'mq-pause\') in the whole page', pauseAdds === 1);
  const swipeFn = pageText.slice(pageText.indexOf('function addSwipe'), pageText.indexOf('function fitMarquee'));
  check('(1) The single mq-pause add is in addSwipe\'s pointermove (mode=1)',
    swipeFn.includes('mode=1;d.classList.add(\'mq-pause\')'));
  const downSlice = swipeFn.slice(swipeFn.indexOf('pointerdown'), swipeFn.indexOf('pointermove'));
  check('(1) pointerdown does NOT add mq-pause (touch alone never pauses)',
    !downSlice.includes('mq-pause'));
  check('(1) pointermove confirms horizontal first (|dx|>12 and |dx|>|dy|)',
    swipeFn.includes('Math.abs(mx)>12&&Math.abs(mx)>Math.abs(my)'));
  check('(1) pointermove vertical path removes mq-pause and gives up (act=false)',
    swipeFn.includes('Math.abs(my)>12){act=false;swiping=false;d.classList.remove(\'mq-pause\')'));
  check('(1) pointerup AND pointercancel both call end() (which removes mq-pause)',
    swipeFn.includes("d.addEventListener('pointerup',end);d.addEventListener('pointercancel',end)"));
  check('(1) Page scroll removes every stuck .mq-pause (throttled scroll handler)',
    pageText.includes("querySelectorAll('.mq-pause')") && pageText.includes('classList.remove(\'mq-pause\')'));
  // (1) fitMarquee never tears down a running marquee: on force/resize
  // it only recomputes --mq-dur from the CACHED _w1 (no reset to
  // single text, no live scrollWidth measurement that can read a
  // transient value mid-reflow).
  const fitFn = pageText.slice(pageText.indexOf('function fitMarquee'), pageText.indexOf('function fitAll'));
  check('(1) fitMarquee: running marquee + still overflowing -> force only recomputes --mq-dur (no teardown)',
    fitFn.includes('if(force){var dur0=Math.min(20,Math.max(6,(s._w1||0)/40/0.7))'));
  check('(1) fitMarquee uses the CACHED single-text width _w1, not a live scrollWidth read',
    fitFn.includes('(s._w1||0)>t.clientWidth+1') && fitFn.includes('s._w1=w1'));
  check('(1) fitMarquee has NO old "drop .mq-on on force" path',
    !fitFn.includes('if(!force&&t.classList.contains(\'mq-on\'))'));
  // (1) resize handler: re-measures ONLY when innerWidth really changed
  check('(1) Resize handler tracks rzW=window.innerWidth and returns early when width unchanged',
    pageText.includes('rzW=window.innerWidth') && pageText.includes('if(w===rzW)return'));
  // (4) loadPage / loadChPage: non-first-page !s.ok must NOT set
  // searchDone/chDone and must restore the "Xem thêm" button.
  check('(4) loadPage non-first !s.ok: restores "Xem thêm kết quả", does NOT set searchDone=true',
    pageText.includes("else{$('bMore').style.display='';$('bMore').textContent='Xem thêm kết quả'}")
    && !/else\{\$\('bMore'\)\.style\.display='';[^}]*searchDone=true/.test(pageText));
  check('(4) loadPage first-page !s.ok still sets searchDone=true + hides button + shows error',
    pageText.includes("if(first){searchDone=true;$('bMore').style.display='none'"));
  check('(4) loadChPage non-first !s.ok: restores "Xem thêm video", does NOT set chDone=true',
    pageText.includes("else{$('chMore').style.display='';$('chMore').textContent='Xem thêm video'}")
    && !/else\{\$\('chMore'\)\.style\.display='';[^}]*chDone=true/.test(pageText));
  check('(4) loadChPage first-page !s.ok still sets chDone=true + hides button + shows error',
    pageText.includes("if(first){chDone=true;$('chMore').style.display='none'"));
  // marquee CSS unchanged
  check('Marquee keyframes + .mq-on/.mq-pause rules kept',
    css.includes('@keyframes mqA') && css.includes('.mq-on .mq{animation:mqA')
    && css.includes('.mq-pause .mq') && css.includes('animation-play-state:paused'));

  // ---- run 2: marquee survives touch + vertical scroll + resize ----
  const r2 = makeDom();
  const d2 = r2.dom.window.document;
  const w2 = r2.dom.window;
  await sleep(300);
  await doSearch(r2, 'datkaa');
  const rows2 = d2.querySelectorAll('#results .swrap .row');
  check('Search renders 2 video rows', rows2.length === 2);
  const sRow = rows2[0];
  const tLong = sRow.querySelector('.t');
  const spLong = tLong.querySelector('.mq');
  stubW(tLong, 500, 200);
  Object.defineProperty(spLong, 'scrollWidth', { value: 1000, configurable: true });
  w2.fitMarquee(tLong);
  check('Long title marquees at 12px (.mq-on, duplicated text, dur 6-20s)',
    tLong.classList.contains('mq-on')
    && spLong.textContent.split('ĐÓN ĐAU VÔ CÙNG').length - 1 === 2
    && (() => { const v = tLong.style.getPropertyValue('--mq-dur'); const n = parseFloat(v); return v.endsWith('s') && n >= 6 && n <= 20; })());
  // (1a) pointerdown alone must NOT pause (v1.0.57 bug: it did)
  sRow.dispatchEvent(new w2.MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 100, clientY: 50 }));
  check('(1) pointerdown alone does NOT add .mq-pause', !sRow.classList.contains('mq-pause'));
  sRow.dispatchEvent(new w2.MouseEvent('pointerup', { bubbles: true, cancelable: true, clientX: 100, clientY: 50 }));
  check('(1) .mq-on survives a bare tap', tLong.classList.contains('mq-on'));
  // (1b) vertical scroll gesture: no pause, marquee keeps running
  gesture(w2, sRow, [[100, 50], [102, 120], [102, 200]]);
  await sleep(100);
  check('(1) Vertical scroll gesture does NOT add .mq-pause', !sRow.classList.contains('mq-pause'));
  check('(1) .mq-on survives the vertical scroll', tLong.classList.contains('mq-on'));
  // (1c) confirmed horizontal swipe: pauses DURING, resumes on release
  sRow.dispatchEvent(new w2.MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 100, clientY: 50 }));
  sRow.dispatchEvent(new w2.MouseEvent('pointermove', { bubbles: true, cancelable: true, clientX: 130, clientY: 52 }));
  check('(1) Confirmed horizontal swipe (dx=30) pauses the marquee DURING the swipe',
    sRow.classList.contains('mq-pause'));
  sRow.dispatchEvent(new w2.MouseEvent('pointerup', { bubbles: true, cancelable: true, clientX: 130, clientY: 52 }));
  await sleep(100);
  check('(1) pointerup removes .mq-pause (marquee resumes immediately)',
    !sRow.classList.contains('mq-pause') && tLong.classList.contains('mq-on'));
  // (1d) pointercancel also removes it (the v1.0.57 "missed end event" stuck case)
  sRow.dispatchEvent(new w2.MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 100, clientY: 50 }));
  sRow.dispatchEvent(new w2.MouseEvent('pointermove', { bubbles: true, cancelable: true, clientX: 130, clientY: 52 }));
  check('(1) Horizontal swipe pauses again (setup for cancel)', sRow.classList.contains('mq-pause'));
  sRow.dispatchEvent(new w2.MouseEvent('pointercancel', { bubbles: true, cancelable: true, clientX: 130, clientY: 52 }));
  await sleep(100);
  check('(1) pointercancel removes .mq-pause', !sRow.classList.contains('mq-pause'));
  // (1e) a STUCK .mq-pause is cleared by page scroll (safety net)
  sRow.classList.add('mq-pause');
  w2.dispatchEvent(new w2.Event('scroll'));
  await sleep(300);
  check('(1) Page scroll clears a stuck .mq-pause', !sRow.classList.contains('mq-pause'));
  check('(1) .mq-on still running after the scroll', tLong.classList.contains('mq-on'));
  // (1f) force re-measure with a TRANSIENT small scrollWidth must NOT
  // kill the running marquee (the v1.0.57 resize bug: it re-measured
  // live scrollWidth mid-reflow and dropped .mq-on).
  Object.defineProperty(tLong, 'scrollWidth', { value: 150, configurable: true });
  w2.fitMarquee(tLong, true);
  check('(1) fitMarquee(force) with transient scrollWidth=150 keeps .mq-on (cached _w1=500 wins)',
    tLong.classList.contains('mq-on') && spLong.textContent.split('ĐÓN ĐAU VÔ CÙNG').length - 1 === 2);
  // (1g) resize with the SAME width must not refit at all (rzW guard):
  // plant a distinctive --mq-dur; a refit would recompute it to 17.9s.
  tLong.style.setProperty('--mq-dur', '19.9s');
  w2.dispatchEvent(new w2.Event('resize'));
  await sleep(300);
  check('(1) Same-width resize does NOT refit (--mq-dur stays 19.9s)',
    tLong.style.getPropertyValue('--mq-dur') === '19.9s' && tLong.classList.contains('mq-on'));
  // (1h) resize with a CHANGED width refits but KEEPS the running marquee
  Object.defineProperty(w2, 'innerWidth', { value: 800, configurable: true });
  w2.dispatchEvent(new w2.Event('resize'));
  await sleep(300);
  check('(1) Changed-width resize refits (--mq-dur recomputed to 17.9s) but keeps .mq-on',
    tLong.style.getPropertyValue('--mq-dur') === '17.9s' && tLong.classList.contains('mq-on'));
  // (1i) legit stop: when it truly fits, force re-measure still stops it
  Object.defineProperty(tLong, 'clientWidth', { value: 600, configurable: true });
  w2.fitMarquee(tLong, true);
  check('(1) Force re-measure when it truly fits still stops the marquee (single text)',
    !tLong.classList.contains('mq-on') && spLong.textContent === 'ĐÓN ĐAU VÔ CÙNG');
  // short title never marquees
  const tShort = rows2[1].querySelector('.t');
  const spShort = tShort.querySelector('.mq');
  stubW(tShort, 100, 200);
  w2.fitMarquee(tShort);
  check('Short title stays still, no .mq-on, single text',
    !tShort.classList.contains('mq-on') && spShort.textContent === 'HẠ CÒN VƯƠNG NẮNG');
  r2.dom.window.close();

  // ---- run 3: title 12px in the live DOM + buttons on the channel line ----
  const r3 = makeDom();
  const d3 = r3.dom.window.document;
  const w3 = r3.dom.window;
  await sleep(300);
  await doSearch(r3, 'datkaa');
  const rows3 = d3.querySelectorAll('#results .swrap .row');
  const tEl = rows3[0].querySelector('.t');
  check('(2) Computed title font-size is 12px in the live DOM',
    w3.getComputedStyle(tEl).fontSize === '12px');
  const npT = d3.getElementById('npTitle');
  check('(2) Computed now-playing title font-size stays 15px',
    w3.getComputedStyle(npT).fontSize === '15px');
  check('(3) Row children order still IMG, .inf, .acts (3-column structure, buttons NOT inside .inf)',
    (() => { const kids = [...rows3[0].children].map(e => e.tagName + '.' + (e.className || '').split(' ')[0]); return kids.join(',') === 'IMG.,DIV.inf,SPAN.acts'; })());
  const aLine = rows3[0].querySelector('.inf .a');
  check('(3) Channel line (.a) exists in .inf, buttons are its row-mates in .acts',
    !!aLine && aLine.textContent.includes('DatKaa Official') && !!rows3[0].querySelector('.acts'));
  const actsEl = rows3[0].querySelector('.acts');
  const flatBtns = actsEl ? actsEl.querySelectorAll('button') : [];
  check('(3) Cluster still has exactly 2 flat buttons', flatBtns.length === 2
    && flatBtns[0].classList.contains('flat') && flatBtns[0].classList.contains('go')
    && flatBtns[1].classList.contains('flat') && flatBtns[1].classList.contains('enq'));
  // buttons still work after the re-alignment
  r3.posts.length = 0;
  flatBtns[1].click();
  await sleep(200);
  check('(3) Flat queue button still posts /api/enqueue', r3.posts.some(p => p.url === '/api/enqueue'));
  r3.posts.length = 0;
  flatBtns[0].click();
  await sleep(200);
  check('(3) Flat Play button still posts /api/playnow', r3.posts.some(p => p.url === '/api/playnow'));
  // horizontal swipe still enqueues (marquee pause does not break swipe)
  r3.posts.length = 0;
  gesture(w3, rows3[1], [[100, 50], [160, 52], [210, 52]]);
  await sleep(400);
  check('Right-swipe still enqueues (marquee changes do not break swipe)',
    r3.posts.filter(p => p.url === '/api/enqueue').length === 1);
  r3.dom.window.close();

  // ---- run 4: infinite scroll RETRIES after a failed page (panel side) ----
  const r4 = makeDom(null, { failOnce: true });
  const d4 = r4.dom.window.document;
  await sleep(300);
  await doSearch(r4, 'datkaa');
  check('(4) Page 1 loads 2 video rows + channel, "Xem thêm" visible (continuation TOK2)',
    d4.querySelectorAll('#results .swrap .row').length === 2
    && d4.querySelector('#results .chrow')
    && d4.getElementById('bMore').style.display !== 'none');
  check('(4) Count = "3 kết quả" after page 1', d4.getElementById('resCount').textContent === '3 kết quả');
  d4.getElementById('bMore').click(); // page 2 fails once ({ok:false})
  await sleep(250);
  check('(4) Failed page 2: video rows stay 2 (not cleared, no error page)',
    d4.querySelectorAll('#results .swrap .row').length === 2);
  check('(4) Failed page 2: "Xem thêm kết quả" STILL VISIBLE (v1.0.57 hid it forever)',
    d4.getElementById('bMore').style.display !== 'none'
    && d4.getElementById('bMore').textContent === 'Xem thêm kết quả');
  check('(4) Failed page 2: count stays "3 kết quả"', d4.getElementById('resCount').textContent === '3 kết quả');
  d4.getElementById('bMore').click(); // retry: now succeeds
  await sleep(250);
  check('(4) Retry loads page 2: 3 video rows (dedup), count "4 kết quả", button hidden (no more pages)',
    d4.querySelectorAll('#results .swrap .row').length === 3
    && d4.getElementById('resCount').textContent === '4 kết quả'
    && d4.getElementById('bMore').style.display === 'none');
  // channel page: same retry pattern
  d4.querySelector('#results .chrow').click();
  await sleep(250);
  check('(4) Channel page 1 loads 2 results, "Xem thêm video" visible',
    d4.querySelectorAll('#chResults .swrap .row').length === 2
    && d4.getElementById('chMore').style.display !== 'none');
  d4.getElementById('chMore').click(); // channel page 2 fails once
  await sleep(250);
  check('(4) Failed channel page 2: results stay 2, "Xem thêm video" STILL VISIBLE',
    d4.querySelectorAll('#chResults .swrap .row').length === 2
    && d4.getElementById('chMore').style.display !== 'none'
    && d4.getElementById('chMore').textContent === 'Xem thêm video');
  d4.getElementById('chMore').click(); // retry: succeeds
  await sleep(250);
  check('(4) Channel retry loads page 2: 3 results (dedup), button hidden',
    d4.querySelectorAll('#chResults .swrap .row').length === 3
    && d4.getElementById('chMore').style.display === 'none');
  d4.getElementById('chBack').click();
  await sleep(250);
  check('(4) Back to search: count back to "4 kết quả" (deduped total kept)',
    d4.getElementById('resCount').textContent === '4 kết quả');
  r4.dom.window.close();

  // ---- run 4b: first-page failure still shows the error (unchanged behaviour) ----
  const r4b = makeDom(null, { failFirst: true });
  const d4b = r4b.dom.window.document;
  await sleep(300);
  await doSearch(r4b, 'datkaa');
  check('(4) First-page failure: error shown in results, "Xem thêm" hidden',
    d4b.querySelector('#results .empty') && d4b.querySelector('#results .empty').textContent.includes('Lỗi thử (all|)')
    && d4b.getElementById('bMore').style.display === 'none');
  await doSearch(r4b, 'datkaa'); // a fresh search must work again (doSearch resets searchDone)
  check('(4) A fresh search after the first-page failure works (2 video rows + channel)',
    d4b.querySelectorAll('#results .swrap .row').length === 2 && !!d4b.querySelector('#results .chrow'));
  r4b.dom.window.close();

  // ---- run 5: card freeze (v1.0.57 geometry untouched) + key regressions ----
  const rowImg = ruleBody(css, '.row img');
  check('FREEZE: thumb 108x61 (true 16:9)', rowImg && rowImg.includes('width:108px') && rowImg.includes('height:61px'));
  const rowPad = pxList(row ? (row.match(/padding:([^;]*)/) || [])[1] : '');
  check('FREEZE: card padding 4px top+bottom (= 69px with 61px thumb)',
    rowPad[0] === 4 && rowPad[2] === 4 && rowPad[0] + 61 + rowPad[2] === 69);
  check('FREEZE: row right padding 4px, left 8px', rowPad[1] === 4 && rowPad[3] === 8);
  const skelBody = ruleBody(css, '.skel') || '';
  check('FREEZE: skeleton height 69px', skelBody.includes('height:69px'));
  const nowImg = ruleBody(css, '.now img');
  check('FREEZE: now-playing image 84x84', nowImg && nowImg.includes('width:84px') && nowImg.includes('height:84px'));
  const ctlBtn = ruleBody(css, '.ctl button');
  check('FREEZE: control buttons still round 48x48', ctlBtn && ctlBtn.includes('width:48px') && ctlBtn.includes('height:48px') && ctlBtn.includes('border-radius:50%'));
  const ctlMain = ruleBody(css, '.ctl button.main');
  check('FREEZE: pause button still 56x56', ctlMain && ctlMain.includes('width:56px') && ctlMain.includes('height:56px'));
  // now-playing marquee still works at the new title size
  const r5 = makeDom({ current: { id: 'np1', title: 'ĐÔNG PHAI MỜ DÁNG AI (QT BEATZ REMIX) | DATKAA OFFICIAL', artist: 'DatKaa Official', thumb: '', duration: 213 }, duration: 213, position: 20, playing: true });
  const d5 = r5.dom.window.document;
  const w5 = r5.dom.window;
  await sleep(300);
  const npT5 = d5.getElementById('npTitle');
  stubW(npT5, 520, 240);
  Object.defineProperty(npT5.querySelector('.mq'), 'scrollWidth', { value: 1040, configurable: true });
  w5.fitMarquee(npT5);
  check('REGRESSION: now-playing long title still marquees', npT5.classList.contains('mq-on'));
  // queue right-swipe still DELETES (untouched behaviour)
  r5.mockQueue.push(
    { id: 'q1', title: 'Bài một', artist: 'Ca sĩ A', thumb: '', duration: 100 },
    { id: 'q2', title: 'Bài hai', artist: 'Ca sĩ B', thumb: '', duration: 120 });
  d5.getElementById('tabBtnQueue').click();
  await sleep(2800);
  const qRows = d5.querySelectorAll('#queue .swrap .row');
  check('REGRESSION: queue renders 2 rows', qRows.length === 2);
  r5.posts.length = 0;
  gesture(w5, qRows[0], [[100, 50], [160, 52], [210, 52]]);
  await sleep(400);
  check('REGRESSION: queue right-swipe still posts remove (NOT enqueue)',
    r5.posts.filter(p => p.url === '/api/control' && p.body && p.body.action === 'remove').length === 1
    && r5.posts.filter(p => p.url === '/api/enqueue').length === 0);
  r5.dom.window.close();

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v58: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v58 crashed:', e); process.exit(2); });
