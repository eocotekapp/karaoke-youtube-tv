// jsdom panel test for v1.0.63 — real PAGE extracted from source
// (/tmp/v63-page.html, same extractor as v60/v61/v62).
// v1.0.63 = v1.0.62 + (1) enqueue feedback: +Queue button turns
// into a green ✓ for ~1s, the added row pulses green once, and the
// toast says "Đã thêm vào hàng chờ ✓" — same for swipe-right add.
// A failed add (server error or network down) shows a RED error
// toast instead of staying silent. (2) One unified loading
// spinner (.spin, real CSS rotation): search ("Đang tìm…"),
// infinite-scroll load-more (bMore/chMore "Đang tải thêm…"),
// channel open, playlist load, and first panel open (spinner in
// the header status until the first /api/state lands).
// Root cause fixed here: the old #toast rule was preceded by a
// stray "}" (#plTracks{...}}#toast{...), so on the user's iPhone
// the toast rendered as plain unstyled text, cut at the left edge.
// The toast is now centred with left:0/right:0 + margin auto and
// wraps instead of being cut (max-width calc(100vw - 32px)).
// SECURITY: no real secret, client secret or password appears in
// this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v63-page.html', 'utf-8');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }

const video1 = { id: 'dQw4w9WgXcQ', title: 'Test Song Number One With A Very Long Title For Marquee', artist: 'Test Channel', thumb: 'https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg', duration: 185, kind: 'video' };
const video2 = { id: '9bZkp7q19f0', title: 'Second Test Song', artist: 'Other Channel', thumb: 'https://i.ytimg.com/vi/9bZkp7q19f0/hqdefault.jpg', duration: 200, kind: 'video' };

function makeDom(opts) {
  opts = opts || {};
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const jsdomErrors = [];
  const qrState = opts.qr || { pos: 'tr', size: 64, pad: 4 };
  const qualityPref = opts.qualityPref || '1080p60';
  const enqueueMode = opts.enqueue || 'ok'; // 'ok' | 'error' | 'reject'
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
      // updFoot() (which inits qualitySel + the QR controls from
      // /api/state) only runs with an admin token — the real flow
      // unlocks Settings with the password first. Mirror that here.
      try { window.sessionStorage.setItem('adminToken', 'TEST-TOKEN'); } catch (e) { }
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
          obj = { ok: true, state: '1,0,0,0,0,', player: '0,0,0,0,0,', error: '',
            queue: [], current: null, index: 0, volume: 100, playing: false,
            position: 0, duration: 0, pinggyPro: true,
            pinggyUrl: 'https://oculdkcqgo.a.pinggy.link',
            updateState: 'none', autoUpdate: true, updateAvailable: false,
            authSignedIn: false, authAccount: '', authSource: 'none',
            authExpired: false, authHasClient: false,
            videoQuality: '', videoWidth: 0, videoHeight: 0, videoFps: 0,
            videoQualityPref: qualityPref,
            qrPos: qrState.pos, qrSize: qrState.size, qrPad: qrState.pad,
            warpEnabled: false, warpState: 'off', warpIp: '', warpError: '' };
        } else if (up.includes('/api/search')) {
          if (up.includes('continuation=CONT1')) {
            obj = { ok: true, results: [video2], continuation: '' };
          } else {
            obj = { ok: true, results: [video1], continuation: 'CONT1' };
          }
        } else if (up.includes('/api/enqueue')) {
          if (enqueueMode === 'reject') return Promise.reject(new Error('net down'));
          if (enqueueMode === 'error') obj = { error: 'no id' };
          else obj = { player: '0,0,0,0,0,', error: '', queue: [video1], current: null, index: 0, volume: 100, playing: false, position: 0, duration: 0 };
        } else if (up.includes('/api/channel/videos')) {
          obj = { ok: true, results: [video1], continuation: '' };
        } else if (up.includes('/api/playlists')) {
          obj = { playlists: [{ id: 'pl1', name: 'Test Playlist', count: 2 }] };
        } else if (up.includes('/api/playlist?id=')) {
          obj = { ok: true, name: 'Test Playlist', items: [video1, video2] };
        } else if (up.includes('/api/qrsettings')) {
          obj = { ok: true, pos: qrState.pos, size: qrState.size, pad: qrState.pad };
        } else if (up.includes('/api/quality')) {
          obj = { ok: true, quality: (body && body.quality) || qualityPref };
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
    enqueuePosts: () => posts.filter((p) => p.url.includes('/api/enqueue')) };
}

async function doSearchFor(r, q) {
  const d = r.dom.window.document;
  d.getElementById('q').value = q || 'test song';
  r.dom.window.doSearch();
  await sleep(300);
  return d;
}

(async () => {
  // ---- run 1: first panel open shows a header spinner, then hides it ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    const spin = d.getElementById('hdrSpin');
    const txt = d.getElementById('hdrStatusTxt');
    check('(1) Header spinner visible at first load (before /api/state lands)',
      !!spin && spin.style.display !== 'none');
    check('(1) Header status says "Đang tải…" at first load',
      txt && txt.textContent === 'Đang tải…');
    await sleep(300);
    check('(1) Header spinner hidden after the first /api/state',
      spin.style.display === 'none');
    check('(1) Header status becomes "Chưa phát" after the first /api/state',
      txt.textContent === 'Chưa phát');
    check('(1) No page JS errors at load', r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- run 2: search shows a spinning "Đang tìm…" row, then results ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(200);
    d.getElementById('q').value = 'test song';
    r.dom.window.doSearch();
    const res = d.getElementById('results');
    check('(2) Search shows a loadrow with a real .spin element + "Đang tìm…"',
      !!res.querySelector('.loadrow .spin')
      && res.textContent.includes('Đang tìm…'));
    check('(2) No plain ".empty Đang tìm…" anymore',
      !res.querySelector('.empty'));
    await sleep(300);
    check('(2) Results render after the search (1 row, spinner gone)',
      res.querySelectorAll('.row').length === 1
      && !res.querySelector('.loadrow'));
    check('(2) "Xem thêm" button appears (continuation exists)',
      d.getElementById('bMore').style.display !== 'none'
      && d.getElementById('bMore').textContent.includes('Xem thêm kết quả'));
    r.dom.window.close();
  }

  // ---- run 3: +Queue success — green ✓ button, row pulse, ✓ toast ----
  {
    const r = makeDom();
    const d = await doSearchFor(r);
    const row = d.querySelector('#results .row');
    const btn = d.querySelector('#results .flat.enq');
    btn.click();
    await sleep(300);
    const toast = d.getElementById('toast');
    check('(3) Enqueue posts /api/enqueue once',
      r.enqueuePosts().length === 1);
    check('(3) Toast shows "Đã thêm vào hàng chờ ✓" with .show',
      toast.textContent.includes('Đã thêm vào hàng chờ ✓')
      && toast.classList.contains('show'));
    check('(3) Toast is NOT the error style',
      !toast.classList.contains('err'));
    check('(3) +Queue button turns into a green ✓ (enq-ok)',
      btn.classList.contains('enq-ok') && btn.innerHTML === '✓');
    check('(3) Added row pulses once (enq-pulse)',
      row.classList.contains('enq-pulse'));
    await sleep(1100);
    check('(3) Button restores the queue icon ~1s later',
      !btn.classList.contains('enq-ok') && btn.innerHTML.includes('<svg'));
    await sleep(1800);
    check('(3) Toast auto-hides after ~2.6s',
      !toast.classList.contains('show'));
    r.dom.window.close();
  }

  // ---- run 4: +Queue server error — red toast, button restores, not silent ----
  {
    const r = makeDom({ enqueue: 'error' });
    const d = await doSearchFor(r);
    const btn = d.querySelector('#results .flat.enq');
    btn.click();
    await sleep(300);
    const toast = d.getElementById('toast');
    check('(4) Server error shows the red error toast',
      toast.textContent.includes('Không thêm được vào hàng chờ')
      && toast.classList.contains('show')
      && toast.classList.contains('err'));
    await sleep(1100);
    check('(4) Button restores the queue icon after the failed add',
      !btn.classList.contains('enq-ok') && btn.innerHTML.includes('<svg'));
    r.dom.window.close();
  }

  // ---- run 5: +Queue network failure — red toast, not silent ----
  {
    const r = makeDom({ enqueue: 'reject' });
    const d = await doSearchFor(r);
    const btn = d.querySelector('#results .flat.enq');
    btn.click();
    await sleep(300);
    const toast = d.getElementById('toast');
    check('(5) Network failure shows the red error toast',
      toast.textContent.includes('Không thêm được vào hàng chờ')
      && toast.classList.contains('show')
      && toast.classList.contains('err'));
    r.dom.window.close();
  }

  // ---- run 6: swipe-right add — same ✓ toast + row pulse ----
  {
    const r = makeDom();
    const d = await doSearchFor(r);
    const row = d.querySelector('#results .row');
    const PE = r.dom.window.PointerEvent;
    row.dispatchEvent(new PE('pointerdown', { bubbles: true, clientX: 100, clientY: 50, pointerId: 1 }));
    row.dispatchEvent(new PE('pointermove', { bubbles: true, clientX: 200, clientY: 50, pointerId: 1 }));
    row.dispatchEvent(new PE('pointerup', { bubbles: true, clientX: 200, clientY: 50, pointerId: 1 }));
    await sleep(300);
    const toast = d.getElementById('toast');
    check('(6) Swipe-right add posts /api/enqueue',
      r.enqueuePosts().length === 1);
    check('(6) Swipe add shows the ✓ toast',
      toast.textContent.includes('Đã thêm vào hàng chờ ✓')
      && toast.classList.contains('show'));
    check('(6) Swiped row pulses once',
      row.classList.contains('enq-pulse'));
    r.dom.window.close();
  }

  // ---- run 7: infinite scroll load-more shows a spinner in bMore ----
  {
    const r = makeDom();
    const d = await doSearchFor(r);
    const bMore = d.getElementById('bMore');
    bMore.click();
    check('(7) Load-more shows a spinner inside bMore + "Đang tải thêm…"',
      !!bMore.querySelector('.spin')
      && bMore.textContent.includes('Đang tải thêm…'));
    await sleep(300);
    check('(7) Second page renders (2 rows) and bMore hides (no more pages)',
      d.querySelectorAll('#results .row').length === 2
      && bMore.style.display === 'none');
    r.dom.window.close();
  }

  // ---- run 8: channel open + load-more show spinners ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(200);
    r.dom.window.openChannel({ id: 'UCtest123', title: 'Test Channel', thumb: 'https://example.com/a.jpg', subs: '1,2K người đăng ký', videoCount: '10 video' });
    const chRes = d.getElementById('chResults');
    check('(8) Channel open shows a loadrow spinner + "Đang tải video…"',
      !!chRes.querySelector('.loadrow .spin')
      && chRes.textContent.includes('Đang tải video…'));
    await sleep(300);
    check('(8) Channel videos render after load',
      chRes.querySelectorAll('.row').length === 1);
    r.dom.window.close();
  }

  // ---- run 9: playlist tab + detail + sheet all show spinners ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(200);
    r.dom.window.showTab('pl');
    const plists = d.getElementById('plists');
    check('(9) Playlist tab shows a loadrow spinner while loading',
      !!plists.querySelector('.loadrow .spin')
      && plists.textContent.includes('Đang tải…'));
    await sleep(300);
    const plBtn = d.querySelector('#plists .plrow');
    check('(9) Playlist list renders after load', !!plBtn);
    plBtn.click();
    const plTracks = d.getElementById('plTracks');
    check('(9) Playlist detail shows a loadrow spinner while loading',
      !!plTracks.querySelector('.loadrow .spin')
      && plTracks.textContent.includes('Đang tải…'));
    await sleep(300);
    check('(9) Playlist tracks render after load',
      plTracks.querySelectorAll('.row').length === 2);
    r.dom.window.openPl(video1);
    const plList = d.getElementById('plList');
    check('(9) Add-to-playlist sheet shows a loadrow spinner while loading',
      !!plList.querySelector('.loadrow .spin')
      && plList.textContent.includes('Đang tải…'));
    await sleep(300);
    check('(9) Playlist sheet renders the playlist choices',
      plList.querySelectorAll('.plrow').length >= 1);
    r.dom.window.close();
  }

  // ---- run 10: toast CSS cannot clip at 390px (rule-level checks) ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(200);
    const css = d.querySelector('style').textContent;
    check('(10) No stray "}" before #toast (the iPhone bug)',
      css.includes('#plTracks{padding:0 8px}#toast{'));
    check('(10) Toast is centred by margin auto, not left:50%+translate',
      css.includes('#toast{position:fixed;left:0;right:0;margin-left:auto;margin-right:auto')
      && !css.includes('translate(-50%'));
    check('(10) Toast max-width leaves 16px each side at 390px',
      css.includes('max-width:calc(100vw - 32px)'));
    check('(10) Toast wraps instead of cutting long text',
      css.includes('white-space:normal'));
    check('(10) Toast has a slide-up/fade-in transform + transition',
      css.includes('transform:translateY(8px)')
      && css.includes('#toast.show{opacity:1;visibility:visible;transform:translateY(0)}'));
    check('(10) Error toast has the red .err rule',
      css.includes('#toast.err{background:#3a1d22;border-color:#ff3b57'));
    check('(10) .spin is a real rotating animation (spn keyframes)',
      css.includes('@keyframes spn{to{transform:rotate(360deg)}}')
      && css.includes('animation:spn .7s linear infinite'));
    r.dom.window.close();
  }

  // ---- run 11: regressions — v62 2K + QR, v61 device flow intact ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const q = d.getElementById('qualitySel');
    const qVals = q ? Array.from(q.options).map((o) => o.value) : [];
    check('(11) qualitySel still has 1440p + 1440p60 (v62 2K untouched)',
      qVals.includes('1440p') && qVals.includes('1440p60'));
    check('(11) qualitySel default is still 1080p60',
      q && q.value === '1080p60');
    const pos = d.getElementById('qrPosSel');
    check('(11) qrPosSel still has all 4 corners (v62 QR untouched)',
      pos && ['tl', 'tr', 'bl', 'br'].every((v) => Array.from(pos.options).map((o) => o.value).includes(v)));
    check('(11) Device button #authDeviceLogin still exists (v61 flow untouched)',
      !!d.getElementById('authDeviceLogin')
      && d.getElementById('authDeviceLogin').textContent.includes('Đăng nhập bằng mã TV'));
    check('(11) Result cards still 108x61 thumbs / 69px rows (untouched)',
      d.querySelector('style').textContent.includes('.row img{width:108px;height:61px'));
    check('(11) No page JS errors at load', r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v63: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v63 crashed:', e); process.exit(2); });
