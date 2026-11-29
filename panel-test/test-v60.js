// jsdom panel test for v1.0.60 — real PAGE extracted from source
// (corrected extractor: Java \uXXXX escapes become real chars).
// v1.0.60 = v1.0.59 + THREE changes:
//  (6) Shorts filter is SERVER-SIDE ONLY (YoutubeApi.searchPage /
//      searchInvidious, durationMs <= 180000 primary + reel/reelWatch/
//      shorts//badge/overlay signals; top-up to 10 items/page). The
//      panel renders whatever /api/search returns and must NOT filter:
//      run 7 asserts a raw Shorts item IS rendered when the mock
//      returns it, and a filtered page renders exactly its rows with
//      the count matching. Proven server-side by TestV60 (54/54).
//  (7) Queue-tab marquee: the v1.0.59 panel called fitAll(q) only
//      while the queue tab was display:none (all measurements 0, no
//      .mq-on ever) and showTab never re-fit. v1.0.60 fits the visible
//      tab's box in showTab AND skips the 2.5s refresh rebuild when
//      the queue signature (ids+index) is unchanged — without the
//      skip, every refresh would restart the marquee (WebKit repro:
//      it moved only ~0.5s per 2.5s cycle, never past ~-24px of a
//      ~340px journey). Run 6 asserts: .mq-on after opening the tab,
//      SAME DOM node + .mq-on across an explicit refresh AND a real
//      2.5s interval tick, rebuild DOES happen when the queue changes.
//  (8) Log token swap (LogUploader): not testable in jsdom (no log
//      endpoint in the panel); verified in the dex (new token 2x,
//      old tokens 0x — see the build report).
// v1.0.59 notes kept below (all re-asserted).
// v1.0.59 = v1.0.58 + the demo-v2 row restructure (title UP + title
// FULL-WIDTH). User 2026-11-29 20:07 (phone, comparing the CURRENT
// panel with his demo, same-scale crops): the BUTTONS were ALREADY
// right ("nút nó đặt ở dưới cùng hàng với tên kênh rồi") — the
// problem is the TITLE, two points (NOT the font size — 12px stays;
// a 14px change made by an earlier builder was CANCELLED by the
// user, the title size was never the issue):
//  (a) TITLE TOO LOW: it sat mid-card (~19px from the card's top
//      edge) because .inf (~30px: title + channel) was vertically
//      centred in the 61px content box. In the demo the title is
//      pushed UP, ~10px from the card's top edge.
//  (b) TITLE BLOCKED BY THE BUTTONS: the 3-column layout
//      [img][inf][acts] confined the title to the text column, so
//      the marquee stopped ~90px short of the card's right edge.
//      In the demo the title runs full-width to the right edge,
//      PASSING ABOVE the 2 buttons (they sit on the channel line
//      below, so they never block it).
// Fix (demo v2, .sub row in .inf): line 1 is the title, full-width;
// line 2 is .sub = flex row [channel name + 2 buttons] with
// align-items:center, so the button centres still coincide with
// the channel line centre (kept, re-asserted). The 44px buttons
// make .sub 44px tall, so .inf is ~58px in the 61px content box
// and the title lands ~5px from the card's top edge (<=10px, demo
// ~10px) while the card stays 69px. Title stays 12px;
// .now .t stays 15px. NOTHING else changes (card 69px frozen,
// marquee, buttons, infinite scroll all re-asserted).
// v1.0.58 history (kept, all re-asserted below): marquee pause only
// on confirmed horizontal swipe (never on pointerdown), resize
// never drops a running .mq-on; title 14px -> 12px; buttons onto
// the channel line; infinite scroll retries a failed page instead
// of dying (panel side) + the InnerTube NPE backend fix (parser
// null-guards; proven by the Java harness 13/13, not testable in
// jsdom). CARDS FROZEN: card 69px, padding 4px, thumb 108x61.
// SECURITY: the mock stubs the login with a fake password ('TEST-PASS')
// and a fake token ('TEST-TOKEN-UUID'). The real default password
// NEVER appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v60-page.html', 'utf-8');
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
  // v1.0.60: allow a test to override the canned search/channel pages
  // (run 7: raw Shorts page vs server-filtered page).
  const searchPages = (opts && opts.searchPages) || SEARCH_PAGES;
  const chPages = (opts && opts.chPages) || CH_PAGES;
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
            const pg = searchPages[key];
            obj = pg ? { ok: true, results: pg.results, continuation: pg.continuation, type: q.type || 'all' }
                     : { ok: true, results: [], continuation: '', type: q.type || 'all' };
          }
        } else if (up.includes('/api/channel/videos')) {
          const q = qOf(up);
          const key = (q.channelId || '') + '|' + (q.continuation || '');
          if (failOnce[key] > 0) { failOnce[key]--; obj = { ok: false, error: 'Lỗi thử kênh (' + key + ')' }; }
          else {
            const pg = chPages[key];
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
  const pageText = fs.readFileSync('/tmp/v60-page.html', 'utf-8');
  const css = pageText.slice(pageText.indexOf('<style>') + 7, pageText.indexOf('</style>'));

  // ---- run 1: static checks for the 4 v1.0.58 fixes ----
  // (2) title 12px, now-playing title untouched at 15px
  const rowT = ruleBody(css, '.row .t');
  check('(2) Result title .row .t is 12px', rowT && rowT.includes('font-size:12px'));
  check('(2) Title is NOT 14px (the cancelled 14px change must not come back)',
    rowT && !rowT.includes('font-size:14px'));
  check('(2) Result title still 1 line, no "..." truncation', rowT && rowT.includes('white-space:nowrap') && !rowT.includes('ellipsis'));
  const nowT = ruleBody(css, '.now .t');
  check('(2) Now-playing title .now .t stays 15px (untouched)', nowT && nowT.includes('font-size:15px'));
  // (5) NEW in v1.0.59: demo-v2 row — title full-width on line 1,
  // .sub flex row [channel + buttons] on line 2. Buttons are NOT
  // re-aligned (they were already right); the .sub row keeps them
  // on the channel line by construction (align-items:center).
  const sub = ruleBody(css, '.row .sub');
  check('(5) .row .sub is a flex row, align-items:center, 6px gap',
    sub && sub.includes('display:flex') && sub.includes('align-items:center') && sub.includes('gap:6px'));
  const subA = ruleBody(css, '.row .sub .a');
  check('(5) .row .sub .a: no top margin, flex:1 + min-width:0 (ellipsis still works)',
    subA && subA.includes('margin-top:0') && subA.includes('flex:1') && subA.includes('min-width:0'));
  const subActs = ruleBody(css, '.row .sub .acts');
  check('(5) .row .sub .acts centred in the sub row (align-self:center)',
    subActs && subActs.includes('align-self:center'));
  // (3) buttons onto the channel line (kept from v1.0.58): the base
  // .row .acts rule is retained; the effective centring now comes
  // from .sub (above). Buttons still flat 36x44.
  const acts = ruleBody(css, '.row .acts');
  check('(3) .row .acts base rule retained (inline-flex, 6px gap)',
    acts && acts.includes('display:inline-flex') && acts.includes('gap:6px'));
  check('(5) itemRow builds .sub and appends .acts into it (no direct d.appendChild(acts))',
    pageText.includes("d.querySelector('.sub').appendChild(acts)") && !pageText.includes('d.appendChild(acts)'));
  const row = ruleBody(css, '.row');
  check('(5) Row is still the flex row (display:flex, align-items:center) — now 2 children [img][inf]',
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
  // (7) v1.0.60 queue marquee: showTab fits the visible tab's box;
  // refresh skips the rebuild when the queue signature is unchanged.
  check("(7) showTab fits the visible tab's box (search: results+chResults; queue: queue)",
    pageText.includes("if(w==='search'){fitAll($('results'));fitAll($('chResults'))}else if(w==='queue'){fitAll($('queue'))}"));
  check('(7) refresh builds a queue signature (ids+index) and skips the rebuild when it matches',
    pageText.includes('q.dataset.qSig!==qSig') && pageText.includes("map(function(it){return it.id})"));
  // (6) no panel-side Shorts filter: the only 'shorts' in the page is
  // extractId's URL pattern (paste-a-link accepts youtube.com/shorts/);
  // no reelItemRenderer / isShorts / durationMs filter code anywhere.
  check('(6) Panel has NO Shorts filter (no reelItemRenderer/isShorts/durationMs refs)',
    !pageText.includes('reelItemRenderer') && !pageText.includes('isShorts')
    && !pageText.includes('durationMs'));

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
  check('(5) Row children are now IMG + .inf only (buttons moved inside .inf, demo v2)',
    (() => { const kids = [...rows3[0].children].map(e => e.tagName + '.' + (e.className || '').split(' ')[0]); return kids.join(',') === 'IMG.,DIV.inf'; })());
  const infEl = rows3[0].querySelector('.inf');
  check('(5) .inf children are [.t title, .sub] in order (title is line 1, full-width)',
    (() => { const kids = [...infEl.children].map(e => e.tagName + '.' + (e.className || '').split(' ')[0]); return kids.join(',') === 'DIV.t,DIV.sub'; })());
  const subEl = rows3[0].querySelector('.sub');
  check('(5) .sub children are [.a channel, .acts buttons] in order',
    (() => { const kids = [...subEl.children].map(e => e.tagName + '.' + (e.className || '').split(' ')[0]); return kids.join(',') === 'DIV.a,SPAN.acts'; })());
  check('(5) Title (.t) is a direct child of .inf and comes before .sub (full-width line 1)',
    tEl.parentElement === infEl && tEl.nextElementSibling === subEl);
  const aLine = rows3[0].querySelector('.sub .a');
  check('(5) Channel line (.a) lives in .sub next to the buttons',
    !!aLine && aLine.textContent.includes('DatKaa Official') && !!rows3[0].querySelector('.sub .acts'));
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
  check('(5) Queue rows use the same .sub structure (buttons inside .sub, on the channel line)',
    [...qRows].every(r => r.querySelector('.sub .acts') && r.querySelector('.sub .a')));
  r5.posts.length = 0;
  gesture(w5, qRows[0], [[100, 50], [160, 52], [210, 52]]);
  await sleep(400);
  check('REGRESSION: queue right-swipe still posts remove (NOT enqueue)',
    r5.posts.filter(p => p.url === '/api/control' && p.body && p.body.action === 'remove').length === 1
    && r5.posts.filter(p => p.url === '/api/enqueue').length === 0);
  r5.dom.window.close();

  // ---- run 6 (v1.0.60): queue-tab marquee ----
  const r6 = makeDom();
  const d6 = r6.dom.window.document;
  const w6 = r6.dom.window;
  await sleep(300);
  r6.mockQueue.push(
    { id: 'q1', title: 'Bài Một Với Tiêu Đề Rất Dài Để Kiểm Tra Hàng Chờ Marquee', artist: 'Ca sĩ A', thumb: '', duration: 100 },
    { id: 'q2', title: 'Bài Hai', artist: 'Ca sĩ B', thumb: '', duration: 120 });
  w6.refresh();
  await sleep(250);
  const qRows6 = d6.querySelectorAll('#queue .swrap .row');
  check('(7) Queue renders 2 rows (built while the tab was hidden)', qRows6.length === 2);
  const qt0 = qRows6[0].querySelector('.t');
  check('(7) REPRO: queue title has NO .mq-on while the tab was hidden (the v1.0.59 bug)',
    !qt0.classList.contains('mq-on'));
  // stub visible-tab measurements (jsdom has no layout engine)
  stubW(qt0, 500, 200);
  Object.defineProperty(qt0.querySelector('.mq'), 'scrollWidth', { value: 1000, configurable: true });
  const qt1 = qRows6[1].querySelector('.t');
  stubW(qt1, 100, 200);
  d6.getElementById('tabBtnQueue').click();
  await sleep(200);
  check('(7) Opening the queue tab attaches .mq-on to the long title (showTab fit)',
    qt0.classList.contains('mq-on')
    && qt0.querySelector('.mq').textContent.split('Bài Một').length - 1 === 2
    && (() => { const v = qt0.style.getPropertyValue('--mq-dur'); const n = parseFloat(v); return v.endsWith('s') && n >= 6 && n <= 20; })());
  check('(7) Short queue title stays still (no .mq-on)',
    !qt1.classList.contains('mq-on'));
  // explicit refresh with an UNCHANGED queue must NOT rebuild the rows
  const qt0Node = qt0;
  w6.refresh();
  await sleep(250);
  const qRows6b = d6.querySelectorAll('#queue .swrap .row');
  check('(7) Explicit refresh with unchanged queue keeps the SAME .t node (no rebuild)',
    qRows6b[0].querySelector('.t') === qt0Node);
  check('(7) .mq-on survives the explicit refresh', qt0Node.classList.contains('mq-on'));
  // a real 2.5s interval tick must not rebuild either
  await sleep(2600);
  const qRows6c = d6.querySelectorAll('#queue .swrap .row');
  check('(7) A real 2.5s refresh tick keeps the SAME .t node + .mq-on',
    qRows6c[0].querySelector('.t') === qt0Node && qt0Node.classList.contains('mq-on'));
  // but a CHANGED queue MUST rebuild
  r6.mockQueue.push({ id: 'q3', title: 'Bài Ba', artist: 'Ca sĩ C', thumb: '', duration: 90 });
  w6.refresh();
  await sleep(250);
  const qRows6d = d6.querySelectorAll('#queue .swrap .row');
  check('(7) Changed queue (enqueue) rebuilds: 3 rows, new .t node',
    qRows6d.length === 3 && qRows6d[0].querySelector('.t') !== qt0Node);
  // ...and the rebuilt long title marquees again once fitted
  const qt0New = qRows6d[0].querySelector('.t');
  stubW(qt0New, 500, 200);
  Object.defineProperty(qt0New.querySelector('.mq'), 'scrollWidth', { value: 1000, configurable: true });
  d6.getElementById('tabBtnQueue').click();
  await sleep(200);
  check('(7) Rebuilt long title marquees again after showTab fit',
    qt0New.classList.contains('mq-on'));
  r6.dom.window.close();

  // ---- run 7 (v1.0.60): Shorts contract — panel renders what the server returns ----
  const SH1 = { id: 'sh1', kind: 'video', title: 'Short 25 Giây', artist: 'MrBeast', thumb: 'https://i.ytimg.com/vi/sh1/hqdefault.jpg', duration: 25, durationMs: 25000, durationText: '0:25' };
  const SH2 = { id: 'sh2', kind: 'video', title: 'Short Gần Ba Phút', artist: 'MrBeast', thumb: 'https://i.ytimg.com/vi/sh2/hqdefault.jpg', duration: 172, durationMs: 172000, durationText: '2:52' };
  const SHCH = { id: 'shch', kind: 'video', title: 'Short Của Kênh 45 Giây', artist: 'DatKaa Official', thumb: 'https://i.ytimg.com/vi/shch/hqdefault.jpg', duration: 45, durationMs: 45000, durationText: '0:45' };
  // 7a: server-FILTERED page (what the new server returns): 2 videos + 1 channel, then page 2
  const r7a = makeDom(null, { searchPages: {
    'all|': { results: [V1, CH1, V2], continuation: 'TOK2' },
    'all|TOK2': { results: [V3], continuation: '' } } });
  const d7a = r7a.dom.window.document;
  await sleep(300);
  await doSearch(r7a, 'mr beast');
  check('(6) Filtered page renders 2 video rows + 1 channel, count "3 kết quả"',
    d7a.querySelectorAll('#results .swrap .row').length === 2 && !!d7a.querySelector('#results .chrow')
    && d7a.getElementById('resCount').textContent === '3 kết quả');
  d7a.getElementById('bMore').click();
  await sleep(250);
  check('(6) Page 2 merges: 3 video rows, count "4 kết quả"',
    d7a.querySelectorAll('#results .swrap .row').length === 3
    && d7a.getElementById('resCount').textContent === '4 kết quả');
  r7a.dom.window.close();
  // 7b: RAW page (control — as if the server had NOT filtered): the
  // panel must render the Shorts items too, proving filtering is
  // server-side only (the real server filter is proven by TestV60).
  const r7b = makeDom(null, { searchPages: {
    'all|': { results: [V1, SH1, CH1, SH2, V2], continuation: '' } } });
  const d7b = r7b.dom.window.document;
  await sleep(300);
  await doSearch(r7b, 'mr beast');
  check('(6) CONTROL: raw page renders ALL 4 videos incl. 2 Shorts (panel does NOT filter)',
    d7b.querySelectorAll('#results .swrap .row').length === 4
    && d7b.getElementById('resCount').textContent === '5 kết quả');
  check('(6) CONTROL: Shorts titles ARE in the DOM when the server returns them',
    (d7b.getElementById('results').textContent || '').includes('Short 25 Giây')
    && (d7b.getElementById('results').textContent || '').includes('Short Gần Ba Phút'));
  r7b.dom.window.close();
  // 7c: channel page is NOT filtered (search-only scope): a 0:45 video renders
  const r7c = makeDom(null, { chPages: {
    'ch1|': { channel: CH1, results: [CV1, SHCH, CV2], continuation: '' } } });
  const d7c = r7c.dom.window.document;
  await sleep(300);
  await doSearch(r7c, 'datkaa');
  d7c.querySelector('#results .chrow').click();
  await sleep(250);
  check('(6) Channel page renders 3 videos incl. the 0:45 Short (channel NOT filtered)',
    d7c.querySelectorAll('#chResults .swrap .row').length === 3
    && (d7c.getElementById('chResults').textContent || '').includes('Short Của Kênh 45 Giây'));
  r7c.dom.window.close();

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v60: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v60 crashed:', e); process.exit(2); });
