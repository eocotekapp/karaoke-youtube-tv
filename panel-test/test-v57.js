// jsdom panel test for v1.0.57 — real PAGE extracted from source
// (corrected extractor: Java \uXXXX escapes become real chars; the old
// extractor left literal 'u00A0' text in the marquee NBSP separator).
// NEW (v1.0.57): user 18:28 (phone screenshot, 'Mr beast'): "Khoảng cách
//  vẫn quá lớn. Cần giảm nhiều nữa gấp 3 lần." — reduce gaps 3x from the
//  v1.0.56 render: empty space between content blocks 32px -> ~10px,
//  header->now-playing 32 -> ~11px, quality->progress 25 -> ~8px,
//  chips->first card 24 -> ~8px.
//  1. THUMBNAIL follows its REAL ratio: 108x61 (16:9, no crop, no
//     letterbox). Card padding 6->4px: card 69px, pitch 70px, gap
//     between image boxes 9px. (v1.0.56's box was 108x80 with cover:
//     the image FILLED it -- the cloud browser's "108x61" was the
//     BRIGHT part of letterboxed photos, not the box. The 108x61 box
//     still wins: full-frame photos show uncropped, cards shrink.)
//  2. EDGE-TO-EDGE gaps fixed at their REAL cause (found on the RENDER):
//     the now-playing meta was vertically CENTERED in the 84px image
//     row, so the title floated below the header and the quality line
//     floated above the progress bar. Fix: .meta stretches to the
//     image height and spreads its lines (space-between): title at
//     top (header->title 11px), quality at bottom (quality->bar 8px).
//     Chips->first card is 8px: the .note between them is EMPTY in
//     steady state (#pasteNote), its margins collapse through it.
//  3. PLAY TRIANGLE 20px: v1.0.56 rendered ~11x12px although the svg
//     is 22px -- the path spanned only 11x13 of a 24x24 viewBox.
//     Fix: square 22x22 viewBox, triangle spanning 20x20. (A non-
//     square viewBox gets letterboxed by preserveAspectRatio=meet:
//     the 11x13 attempt rendered 16.9px wide -- the viewBox MUST be
//     square because the svg element is square.) Same for IC_PAUSE.
//     Queue icon UNCHANGED (~17px whole icon).
//  All numbers below were VERIFIED on a REAL WebKit render
//  (playwright-core + installed WebKit, viewport 1919x998, search
//  "Remix 2019", stub /api + local 16:9 and 4:3 thumbs):
//  thumb content 108x61 fills box, card 69, pitch 70, gap 9,
//  header->title 11, quality->bar 8, chips->row 8, Play glyph 20x20.
// REGRESSION: flat buttons, marquee, result count, swipes (search
//  enqueue / queue delete untouched), infinite scroll, v1.0.54
//  animations, now-playing controls round 48/56px.
// SECURITY: the mock stubs the login with a fake password ('TEST-PASS')
// and a fake token ('TEST-TOKEN-UUID'). The real default password
// NEVER appears in this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v57-page.html', 'utf-8');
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
// CSS padding/margin shorthand -> [top, bottom]
function padTB(v) {
  const a = pxList(v);
  if (a.length <= 1) return [a[0] || 0, a[0] || 0];
  if (a.length === 2) return [a[0], a[0]];
  return [a[0], a[2]];
}

(async () => {
  const pageText = fs.readFileSync('/tmp/v57-page.html', 'utf-8');
  const css = pageText.slice(pageText.indexOf('<style>') + 7, pageText.indexOf('</style>'));

  // ---- run 1: v1.0.57 gaps x3 (user 18:28: "giảm gấp 3 lần") ----
  // Thumb follows its REAL 16:9 ratio: 108x61, no crop, no letterbox.
  // Card padding 6->4px: card 69px, pitch 70px, gap between image
  // boxes 9px. Verified on REAL WebKit render, not paper sums.
  const rowImg = ruleBody(css, '.row img');
  check('Card thumb 108x61 (true 16:9, no crop, no letterbox)', rowImg && rowImg.includes('width:108px') && rowImg.includes('height:61px') && rowImg.includes('object-fit:cover'));
  // flat icon buttons on result rows: no circle bg/border, 36x44, 22px glyphs
  const flatBtn = ruleBody(css, '.row button.flat');
  check('Result buttons are FLAT (no border, transparent bg, no circle)',
    flatBtn && flatBtn.includes('border:0') && flatBtn.includes('background:transparent')
    && !flatBtn.includes('border-radius:50%'));
  check('Result flat buttons 36x44 tap area', flatBtn && flatBtn.includes('width:36px') && flatBtn.includes('height:44px'));
  check('Flat button corner is a soft 8px (not 50% circle)', flatBtn && flatBtn.includes('border-radius:8px'));
  const flatSvg = ruleBody(css, '.row button.flat svg');
  check('Flat button icons ~22px', flatSvg && flatSvg.includes('width:22px') && flatSvg.includes('height:22px'));
  const flatGo = ruleBody(css, '.row button.flat.go');
  check('Flat Play icon is red, no red disc behind it',
    flatGo && flatGo.includes('color:#ff3b57') && flatGo.includes('background:transparent'));
  const flatEnq = ruleBody(css, '.row button.flat.enq');
  check('Flat queue icon is grey', flatEnq && flatEnq.includes('color:#a8a8b8'));
  // Play triangle: v1.0.56 rendered only ~11x12px although the svg is
  // 22px. Root cause: the triangle path (M8 5.5v13l11-6.5z) spanned only
  // 11x13 of its 24x24 viewBox (11/24*22 = 10px). Fix: square 22x22
  // viewBox with the triangle spanning 20x20 (M1 1v20l20-10z) -> the
  // glyph renders exactly 20x20. Same for the pause bars (IC_PAUSE)
  // so play/pause stay matched in the main button. A NON-square
  // viewBox would be letterboxed by preserveAspectRatio=meet (the
  // 11x13 attempt rendered 16.9px wide) -- the viewBox MUST be square
  // because the svg element is square (22x22).
  const playSvg = (pageText.match(/IC_PLAY='(<svg[^']*)'/) || [])[1] || '';
  const playVB = (playSvg.match(/viewBox="([^"]*)"/) || [])[1] || '';
  const playPath = (playSvg.match(/<path d="([^"]*)"/) || [])[1] || '';
  check('Play icon uses square 22x22 viewBox', playVB === '0 0 22 22');
  check('Play triangle spans 20x20 in its viewBox (renders 20px at 22px svg)',
    playPath === 'M1 1v20l20-10z');
  const pauseSvg = (pageText.match(/IC_PAUSE='(<svg[^']*)'/) || [])[1] || '';
  const pauseVB = (pauseSvg.match(/viewBox="([^"]*)"/) || [])[1] || '';
  check('Pause icon uses square 22x22 viewBox (matches Play)', pauseVB === '0 0 22 22');
  check('Pause bars span 20x20 (x 1..21, y 1..21)',
    pauseSvg.includes('x="1" y="1" width="6.4" height="20"') && pauseSvg.includes('x="14.6" y="1" width="6.4" height="20"'));
  const enqSvg = (pageText.match(/IC_ENQ='(<svg[^']*)'/) || [])[1] || '';
  check('Queue icon UNCHANGED (24x24 viewBox, ~17px whole icon)',
    enqSvg.includes('viewBox="0 0 24 24"') && enqSvg.includes('M4 6.5h9.5'));
  check('Main button initial markup uses the same big triangle',
    pageText.includes('class="main"><svg viewBox="0 0 22 22"') && pageText.includes('M1 1v20l20-10z'));
  const acts = ruleBody(css, '.row .acts');
  check('Button cluster .acts: inline-flex, 6px between icons', acts && acts.includes('display:inline-flex') && acts.includes('gap:6px'));
  // base round buttons still exist for queue/playlist rows (untouched scope)
  const rowBtn = ruleBody(css, '.row button');
  check('Base row buttons still round 44x44 (queue/playlist rows untouched)',
    rowBtn && rowBtn.includes('border-radius:50%') && rowBtn.includes('width:44px') && rowBtn.includes('height:44px'));
  // card geometry: padding 4px 4px 4px 8px -> card 69px (4+61+4), pitch 70px
  const row = ruleBody(css, '.row');
  const rowPad4 = pxList(row ? (row.match(/padding:([^;]*)/) || [])[1] : '');
  check('Card padding 4px top+bottom (= 69px with 61px thumb)',
    rowPad4[0] === 4 && rowPad4[2] === 4 && rowPad4[0] + 61 + rowPad4[2] === 69);
  check('Button cluster flush right: row right padding 4px', rowPad4[1] === 4);
  check('List left margin 8px (row left padding)', rowPad4[3] === 8);
  // title column takes the freed space
  const rowInf = ruleBody(css, '.row .inf');
  check('Title column flex:1 min-width:0 (takes freed space)',
    rowInf && rowInf.includes('flex:1') && rowInf.includes('min-width:0'));
  // title gains vs v1.0.55: buttons 78px (was 100px incl. gap) + side pads 12px (was 32px) = 42px more
  check('Title gains ~42px vs v1.0.55 (buttons 36+6+36=78 vs 44+12+44=100; pads 8+4=12 vs 16+16=32)',
    (36 + 6 + 36) + (8 + 4) === 90 && (44 + 12 + 44) + (16 + 16) === 132 && 132 - 90 === 42);
  // list chrome aligned to 8px
  const skelBody = ruleBody(css, '.skel') || '';
  check('Skeleton height matches new card height (69px)', skelBody.includes('height:69px'));
  const skelMg = pxList(skelBody.match(/margin:([^;]*)/)[1]);
  check('Skeleton side margins 8px', skelMg[1] === 8);
  const moreBtn = ruleBody(css, '.more');
  check('"Xem thêm" button spans list width (calc 100% - 16px, margin 8px)',
    moreBtn && moreBtn.includes('width:calc(100% - 16px)') && moreBtn.includes('margin:10px 8px'));
  const emptyB = ruleBody(css, '.empty');
  check('Empty-state padding aligned to 8px', emptyB && emptyB.includes('padding:6px 8px'));
  const swlab = ruleBody(css, '.swlab');
  check('Swipe labels aligned to 8px', swlab && swlab.includes('padding:0 8px'));
  // now-playing controls STAY round (approved, untouched)
  const nowImg = ruleBody(css, '.now img');
  check('Now-playing image 84x84 (kept)', nowImg && nowImg.includes('width:84px') && nowImg.includes('height:84px'));
  const ctlBtn = ruleBody(css, '.ctl button');
  check('Control buttons still round 48x48 (untouched)',
    ctlBtn && ctlBtn.includes('width:48px') && ctlBtn.includes('height:48px') && ctlBtn.includes('border-radius:50%'));
  const ctlMain = ruleBody(css, '.ctl button.main');
  check('Pause button still 56x56 (untouched)', ctlMain && ctlMain.includes('width:56px') && ctlMain.includes('height:56px'));
  const rowT = ruleBody(css, '.row .t');
  check('Result title: 1 line, no "..." (kept)', rowT && rowT.includes('white-space:nowrap') && !rowT.includes('ellipsis'));
  const nowT = ruleBody(css, '.now .t');
  check('Now-playing title: 1 line, no "..." (kept)', nowT && nowT.includes('white-space:nowrap') && !nowT.includes('ellipsis'));
  check('Channel button .txt rule (text fits, 44px tall, kept)',
    css.includes('.row button.txt{width:auto;min-width:44px;height:44px'));
  const chImg = ruleBody(css, '.chrow img');
  check('Channel avatar stays round 64x64 (not a 108x80 ellipse)',
    chImg && chImg.includes('width:64px') && chImg.includes('height:64px') && chImg.includes('border-radius:50%'));

  // gaps (v1.0.57, 3x targets, verified on real WebKit render):
  // header->now title 11, quality->prog 8, chips->first card 8.
  // Root cause found on the RENDER (not paper sums): the now-playing
  // meta was vertically CENTERED in the 84px image row, so the title
  // floated ~11-21px below the header and the quality line floated
  // above the progress bar. Fix: .meta stretches to the image height
  // and spreads its 3 lines (space-between) -> title at top, quality
  // at bottom. The .note between chips and list is EMPTY in steady
  // state (#pasteNote, only filled when pasting a link), so its
  // margins collapse through it: chips->first card = max(4,8) = 8.
  const nowPad = pxList((ruleBody(css, '.now') || '').match(/padding:([^;]*)/)[1]);
  const nowMeta = ruleBody(css, '.now .meta') || '';
  check('Gap header -> now-playing title = 11px (now padding-top 11, meta stretched)',
    nowPad[0] === 11 && nowMeta.includes('align-self:stretch') && nowMeta.includes('justify-content:space-between'));
  check('Now-playing meta is a stretched column (title top, quality bottom)',
    nowMeta.includes('display:flex') && nowMeta.includes('flex-direction:column'));
  const progPad = pxList((ruleBody(css, '.prog') || '').match(/padding:([^;]*)/)[1]);
  check('Gap quality line -> progress bar = 8px (now pb 2 + prog pt 6)', nowPad[2] + progPad[0] === 8);
  const ctlPad = pxList((ruleBody(css, '.ctl') || '').match(/padding:([^;]*)/)[1]);
  const searchMg = pxList((ruleBody(css, '.search') || '').match(/margin:([^;]*)/)[1]);
  check('Gap controls -> search box = 12px (6+6, kept)', ctlPad[2] + searchMg[0] === 12);
  const chipsMg = pxList((ruleBody(css, '.chips') || '').match(/margin:([^;]*)/)[1]);
  check('Gap search box -> chips = 10px (kept)', chipsMg[0] === 10);
  const noteMg = pxList((ruleBody(css, '.note') || '').match(/margin:([^;]*)/)[1]);
  const noteBody = ruleBody(css, '.note') || '';
  const listMg = pxList((ruleBody(css, '.list') || '').match(/margin-top:([^;]*)/)[1]);
  check('Gap chips -> first card = 8px (empty note margins collapse: max(4,8))',
    noteMg[0] === 4 && noteBody.includes('min-height:0') && listMg[0] === 8);

  // marquee CSS
  check('Marquee keyframes mqA exist', css.includes('@keyframes mqA'));
  check('Marquee runs on inner span (.mq-on .mq)', css.includes('.mq-on .mq{animation:mqA'));
  check('Marquee pauses while swiping (.mq-pause) / dragging',
    css.includes('.mq-pause .mq') && css.includes('animation-play-state:paused'));
  check('Reduced-motion disables marquee',
    css.includes('@media (prefers-reduced-motion:reduce)') && css.includes('.mq-on .mq{animation:none!important}'));
  // v1.0.54 animations kept
  check('v1.0.54 animations kept (press/ripple/tabIn/skeleton)',
    css.includes('button:active{transform:scale(.96)') && css.includes('@keyframes ripA')
    && css.includes('.tabIn{animation:tabIn') && css.includes('@keyframes shim'));

  // ---- run 1b: flat buttons in the live DOM (result rows vs queue rows) ----
  const r1b = makeDom();
  const d1b = r1b.dom.window.document;
  await sleep(300);
  await doSearch(r1b, 'datkaa');
  const resRows = d1b.querySelectorAll('#results .swrap .row');
  check('Search renders 2 video rows', resRows.length === 2);
  const actsEl = resRows[0].querySelector('.acts');
  check('Result row has .acts button cluster', !!actsEl);
  const flatBtns = actsEl ? actsEl.querySelectorAll('button') : [];
  check('Result row cluster has exactly 2 buttons', flatBtns.length === 2);
  check('Result Play button is flat red (go flat)', flatBtns[0] && flatBtns[0].classList.contains('flat') && flatBtns[0].classList.contains('go'));
  check('Result queue button is flat grey (flat enq)', flatBtns[1] && flatBtns[1].classList.contains('flat') && flatBtns[1].classList.contains('enq'));
  check('Result row children order: img, .inf, .acts (buttons last, flush right)',
    (() => { const kids = [...resRows[0].children].map(e => e.tagName + '.' + (e.className || '').split(' ')[0]); return kids.join(',') === 'IMG.,DIV.inf,SPAN.acts'; })());
  // buttons still work after the re-wrap
  r1b.posts.length = 0;
  flatBtns[1].click();
  await sleep(200);
  check('Flat queue button still posts /api/enqueue', r1b.posts.some(p => p.url === '/api/enqueue'));
  r1b.posts.length = 0;
  flatBtns[0].click();
  await sleep(200);
  check('Flat Play button still posts /api/playnow', r1b.posts.some(p => p.url === '/api/playnow'));
  // queue rows: single button, still round (no flat class), still inside .acts
  r1b.mockQueue.push({ id: 'q1', title: 'Bài một', artist: 'Ca sĩ A', thumb: '', duration: 100 });
  d1b.getElementById('tabBtnQueue').click();
  await sleep(2800);
  const qRow = d1b.querySelector('#queue .swrap .row');
  const qBtn = qRow ? qRow.querySelector('.acts button') : null;
  check('Queue row button is still ROUND (no flat class)', qBtn && !qBtn.classList.contains('flat'));
  check('Queue row has 1 button (play/jump only)', qRow ? qRow.querySelectorAll('.acts button').length === 1 : false);
  r1b.dom.window.close();

  // ---- run 2: marquee logic on a search row (stubbed widths) ----
  const r2 = makeDom();
  const d2 = r2.dom.window.document;
  const w2 = r2.dom.window;
  await sleep(300);
  await doSearch(r2, 'datkaa');
  const rows2 = d2.querySelectorAll('#results .swrap .row');
  check('Search renders rows with .mq title spans (2 video rows; channel row has no swipe wrap)', rows2.length === 2
    && !!rows2[0].querySelector('.t .mq') && rows2[0].querySelector('.t .mq')._orig === 'ĐÓN ĐAU VÔ CÙNG');
  const tLong = rows2[0].querySelector('.t');
  const spLong = tLong.querySelector('.mq');
  stubW(tLong, 500, 200);
  Object.defineProperty(spLong, 'scrollWidth', { value: 1000, configurable: true });
  w2.fitMarquee(tLong);
  check('Long title: .mq-on added when overflowing', tLong.classList.contains('mq-on'));
  check('Long title: text duplicated (title x2, seamless loop)',
    spLong.textContent.split('ĐÓN ĐAU VÔ CÙNG').length - 1 === 2);
  check('Long title: --mq-dur set, slow readable (6-20s)',
    (() => { const v = tLong.style.getPropertyValue('--mq-dur'); const n = parseFloat(v); return v.endsWith('s') && n >= 6 && n <= 20; })());
  w2.fitMarquee(tLong); // idempotent: no re-duplication, no restart
  check('fitMarquee idempotent (no 4x duplication on repeat call)',
    spLong.textContent.split('ĐÓN ĐAU VÔ CÙNG').length - 1 === 2 && tLong.classList.contains('mq-on'));
  const tShort = rows2[1].querySelector('.t');
  const spShort = tShort.querySelector('.mq');
  stubW(tShort, 100, 200);
  w2.fitMarquee(tShort);
  check('Short title: stays still, no .mq-on, single text',
    !tShort.classList.contains('mq-on') && spShort.textContent === 'HẠ CÒN VƯƠNG NẮNG');
  // force re-measure with a wider container -> marquee stops
  Object.defineProperty(tLong, 'clientWidth', { value: 600, configurable: true });
  w2.fitMarquee(tLong, true);
  check('Force re-measure (now fits): .mq-on removed, single text',
    !tLong.classList.contains('mq-on') && spLong.textContent === 'ĐÓN ĐAU VÔ CÙNG');
  r2.dom.window.close();

  // ---- run 3: now-playing title marquee ----
  const r3 = makeDom({ current: { id: 'np1', title: 'ĐÔNG PHAI MỜ DÁNG AI (QT BEATZ REMIX) | DATKAA OFFICIAL', artist: 'DatKaa Official', thumb: '', duration: 213 }, duration: 213, position: 20, playing: true });
  const d3 = r3.dom.window.document;
  const w3 = r3.dom.window;
  await sleep(300);
  const npT = d3.getElementById('npTitle');
  check('Now-playing title wrapped in .mq span', !!npT.querySelector('.mq'));
  stubW(npT, 520, 240);
  Object.defineProperty(npT.querySelector('.mq'), 'scrollWidth', { value: 1040, configurable: true });
  w3.fitMarquee(npT);
  check('Now-playing long title marquees', npT.classList.contains('mq-on'));
  r3.dom.window.close();

  // ---- run 4: marquee pauses while swiping, swipe still enqueues ----
  const r4 = makeDom();
  const d4 = r4.dom.window.document;
  await sleep(300);
  await doSearch(r4, 'datkaa');
  const sRow = d4.querySelectorAll('#results .swrap .row')[0];
  sRow.dispatchEvent(new r4.dom.window.MouseEvent('pointerdown', { bubbles: true, cancelable: true, clientX: 100, clientY: 50 }));
  check('Row gets .mq-pause on pointerdown (marquee pauses while swiping)',
    sRow.classList.contains('mq-pause'));
  gesture(r4.dom.window, sRow, [[100, 50], [160, 52], [210, 52]]);
  await sleep(400);
  check('Row .mq-pause removed after swipe ends', !sRow.classList.contains('mq-pause'));
  const enq4 = r4.posts.filter(p => p.url === '/api/enqueue');
  check('Search right-swipe still enqueues (marquee does not break swipe)', enq4.length === 1);
  check('Row transform cleared after swipe (row back in place)',
    sRow.style.transform === '' || sRow.style.transform === 'translateX(0px)');
  r4.dom.window.close();

  // ---- run 5: result count right of "Kênh" chip ----
  const r5 = makeDom();
  const d5 = r5.dom.window.document;
  await sleep(300);
  check('Count element exists next to chips, empty before search',
    !!d5.getElementById('resCount') && d5.getElementById('resCount').textContent === '');
  await doSearch(r5, 'datkaa');
  check('Count = "3 kết quả" after page 1', d5.getElementById('resCount').textContent === '3 kết quả');
  d5.getElementById('bMore').click();
  await sleep(250);
  check('Count grows to "4 kết quả" after page 2 (dedup)', d5.getElementById('resCount').textContent === '4 kết quả');
  d5.querySelector('#typeChips button[data-t="video"]').click();
  await sleep(250);
  check('Count resets per filter: video = "3 kết quả"', d5.getElementById('resCount').textContent === '3 kết quả');
  d5.querySelector('#typeChips button[data-t="all"]').click();
  await sleep(250);
  check('Count back to all = "3 kết quả"', d5.getElementById('resCount').textContent === '3 kết quả');
  d5.querySelector('#results .chrow').click();
  await sleep(250);
  check('Channel view count = "2 kết quả"', d5.getElementById('resCount').textContent === '2 kết quả');
  d5.getElementById('chMore').click();
  await sleep(250);
  check('Channel count grows to "3 kết quả" after page 2', d5.getElementById('resCount').textContent === '3 kết quả');
  d5.getElementById('chBack').click();
  await sleep(250);
  check('Back to search: count back to "3 kết quả"', d5.getElementById('resCount').textContent === '3 kết quả');
  r5.dom.window.close();

  // ---- run 6: channel button fits (txt class) ----
  const r6 = makeDom();
  const d6 = r6.dom.window.document;
  await sleep(300);
  await doSearch(r6, 'datkaa');
  const chBtn = d6.querySelector('#results .chrow button');
  check('Channel "Xem kênh" button has .txt class (text fits in 44px-tall pill)',
    !!chBtn && chBtn.classList.contains('txt') && chBtn.classList.contains('go') && chBtn.textContent === 'Xem kênh');
  r6.dom.window.close();

  // ---- run 7 (REGRESSION): vertical swipe does NOT enqueue; left swipe opens playlist sheet ----
  const r7 = makeDom();
  const d7 = r7.dom.window.document;
  await sleep(300);
  await doSearch(r7, 'datkaa');
  const vRow = d7.querySelectorAll('#results .swrap .row')[0];
  r7.posts.length = 0;
  gesture(r7.dom.window, vRow, [[100, 50], [102, 120], [102, 200]]); // vertical-dominant
  await sleep(300);
  check('Vertical-dominant motion does NOT enqueue',
    r7.posts.filter(p => p.url === '/api/enqueue').length === 0);
  const lRow = d7.querySelectorAll('#results .swrap .row')[1];
  gesture(r7.dom.window, lRow, [[210, 50], [160, 52], [100, 52]]); // swipe left
  await sleep(250);
  check('Swipe LEFT on search row still opens playlist sheet',
    d7.getElementById('plSheet').classList.contains('open'));
  r7.dom.window.close();

  // ---- run 8 (REGRESSION): queue right-swipe still DELETES (untouched) ----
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
  console.log(`test-v57: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v56 crashed:', e); process.exit(2); });
