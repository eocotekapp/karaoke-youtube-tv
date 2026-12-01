// jsdom panel test for v1.0.64 — real PAGE extracted from source
// (/tmp/v64-page.html, panel-test/extract_page.py).
// v1.0.64 = v1.0.63 + three.js VFX (UMD 0.160.0 inlined, no CDN):
// (1) one fixed #vfx canvas behind the content (pointer-events:none),
// 320 3D particles with per-particle phase, parallax on scroll,
// equalizer bars behind the now-playing card (time-driven when
// playing, frozen when paused), aurora glow behind the header,
// confetti burst from the +Queue button on enqAdd success;
// (2) tab switches stagger result cards 30-80ms apart (row-in,
// transform+opacity only, ease-out cubic-bezier(.23,1,.32,1));
// (3) a "Hiệu ứng 3D" toggle in Settings (default ON, localStorage),
// WebGL failure falls back to the flat panel, prefers-reduced-motion
// defaults the effects OFF.
// jsdom has NO WebGL/canvas, so here the VFX init must fail SOFTLY
// (no page error, panel fully usable) — real pixels are proven by
// the WebKit render test (/tmp/v64-visual.js), not by jsdom.
// NOTE: jsdom logs "Not implemented: HTMLCanvasElement.getContext"
// when three.js probes for WebGL — that is a jsdom environment gap,
// not a page bug, so it is filtered from jsdomErrors (see below).
// SECURITY: no real secret, client secret or password appears in
// this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v64-page.html', 'utf-8');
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
  const queue = opts.queue || [];
  const vc = new VirtualConsole();
  vc.forwardTo(console);
  vc.on('jsdomError', (e) => {
    const m = String((e && e.message) || e);
    if (m.includes('Could not parse CSS stylesheet')) return;
    if (m.includes('Not implemented: HTMLCanvasElement')) return; // jsdom has no canvas/WebGL
    jsdomErrors.push(m);
  });
  const dom = new JSDOM(html, {
    url: 'http://127.0.0.1:8792/panel',
    runScripts: 'dangerously',
    pretendToBeVisual: true,
    virtualConsole: vc,
    beforeParse(window) {
      window.confirm = () => true;
      window.prompt = () => null;
      try { window.sessionStorage.setItem('adminToken', 'TEST-TOKEN'); } catch (e) { }
      if (opts.vfxPref !== undefined) {
        try { window.localStorage.setItem('vfx3d', opts.vfxPref); } catch (e) { }
      }
      if (opts.reducedMotion) {
        window.matchMedia = (q) => ({
          matches: String(q).includes('prefers-reduced-motion'),
          media: q, addListener() {}, removeListener() {},
          addEventListener() {}, removeEventListener() {},
        });
      }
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
            queue, current: queue.length ? queue[0] : null, index: 0, volume: 100,
            playing: !!opts.playing, position: 0, duration: 0, pinggyPro: true,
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
  // ---- run 1: three.js loads, VFX fails soft without WebGL, panel works ----
  {
    const r = makeDom();
    const w = r.dom.window;
    const d = w.document;
    await sleep(300);
    check('(1) three.js UMD loaded (THREE global, REVISION 160)',
      !!w.THREE && String(w.THREE.REVISION) === '160');
    check('(1) #vfx canvas exists in the page',
      !!d.getElementById('vfx'));
    check('(1) VFX stays off without WebGL (vfxReady false), no crash',
      w.vfxReady === false);
    check('(1) Panel still works: header status becomes "Chưa phát"',
      d.getElementById('hdrStatusTxt').textContent === 'Chưa phát');
    check('(1) No page JS errors at load (canvas gap filtered)',
      r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- run 2: Settings toggle defaults ON, persists in localStorage ----
  {
    const r = makeDom();
    const w = r.dom.window;
    const d = w.document;
    await sleep(300);
    w.showTab('settings');
    const btn = d.getElementById('vfxTgl');
    const st = d.getElementById('vfxState');
    check('(2) Toggle exists in Settings',
      !!btn && !!st);
    check('(2) Default is ON (no saved pref): button says "Tắt hiệu ứng 3D"',
      btn.textContent === 'Tắt hiệu ứng 3D' && st.textContent === 'Đang bật');
    btn.click();
    check('(2) Clicking turns it OFF: localStorage vfx3d=0, button flips',
      w.localStorage.getItem('vfx3d') === '0'
      && btn.textContent === 'Bật hiệu ứng 3D'
      && st.textContent === 'Đã tắt');
    check('(2) Canvas is hidden when effects are off',
      d.getElementById('vfx').style.display === 'none');
    btn.click();
    check('(2) Clicking again turns it back ON: localStorage vfx3d=1',
      w.localStorage.getItem('vfx3d') === '1'
      && btn.textContent === 'Tắt hiệu ứng 3D');
    r.dom.window.close();
  }

  // ---- run 3: saved pref OFF survives reload ----
  {
    const r = makeDom({ vfxPref: '0' });
    const w = r.dom.window;
    const d = w.document;
    await sleep(300);
    w.showTab('settings');
    check('(3) Saved vfx3d=0 loads with effects OFF',
      d.getElementById('vfxTgl').textContent === 'Bật hiệu ứng 3D'
      && d.getElementById('vfxState').textContent === 'Đã tắt');
    r.dom.window.close();
  }

  // ---- run 4: prefers-reduced-motion defaults the effects OFF ----
  {
    const r = makeDom({ reducedMotion: true });
    const w = r.dom.window;
    const d = w.document;
    await sleep(300);
    w.showTab('settings');
    check('(4) prefers-reduced-motion loads with effects OFF',
      d.getElementById('vfxTgl').textContent === 'Bật hiệu ứng 3D'
      && d.getElementById('vfxState').textContent === 'Đã tắt');
    r.dom.window.close();
  }

  // ---- run 5: enqAdd still works + vfxBurst is safe without a renderer ----
  {
    const r = makeDom();
    const d = await doSearchFor(r);
    const row = d.querySelector('#results .row');
    const btn = d.querySelector('#results .flat.enq');
    btn.click();
    await sleep(300);
    const toast = d.getElementById('toast');
    check('(5) Enqueue still posts /api/enqueue once (v63 intact)',
      r.enqueuePosts().length === 1);
    check('(5) Toast still shows "Đã thêm vào hàng chờ ✓"',
      toast.textContent.includes('Đã thêm vào hàng chờ ✓')
      && toast.classList.contains('show'));
    check('(5) Button still turns into a green ✓',
      btn.classList.contains('enq-ok') && btn.innerHTML === '✓');
    check('(5) Row still pulses once',
      row.classList.contains('enq-pulse'));
    check('(5) vfxBurst with no renderer throws nothing (no jsdom errors)',
      r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- run 6: tab switch staggers cards 30-80ms apart ----
  {
    const r = makeDom({ queue: [video1, video2] });
    const w = r.dom.window;
    const d = w.document;
    await sleep(400); // let refresh() render the queue
    w.showTab('queue');
    const kids = d.getElementById('queue').children;
    const delays = [];
    let allRowIn = kids.length === 2;
    for (let i = 0; i < kids.length; i++) {
      if (!kids[i].classList.contains('row-in')) allRowIn = false;
      delays.push(kids[i].style.animationDelay);
    }
    check('(6) Queue rows get .row-in on tab switch',
      allRowIn);
    check('(6) Stagger delays are 0ms, 45ms (30-80ms apart)',
      delays[0] === '0ms' && delays[1] === '45ms');
    await doSearchFor(r);
    w.showTab('search');
    const res = d.getElementById('results').children;
    check('(6) Search rows get .row-in on tab switch',
      res.length === 1 && res[0].classList.contains('row-in')
      && res[0].style.animationDelay === '0ms');
    r.dom.window.close();
  }

  // ---- run 7: CSS rules — canvas layering, stagger easing, reduced motion ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(200);
    const css = d.querySelector('style').textContent;
    check('(7) #vfx is fixed full-screen behind content, never blocks touch',
      css.includes('#vfx{position:fixed;inset:0;width:100%;height:100%;z-index:0;pointer-events:none;display:block}'));
    check('(7) .wrap sits above the canvas (position:relative;z-index:1)',
      css.includes('.wrap{max-width:640px;margin:0 auto;position:relative;z-index:1}'));
    check('(7) row-in uses ease-out cubic-bezier(.23,1,.32,1), 0.24s, transform+opacity only',
      css.includes('.row-in{animation:rowIn .24s cubic-bezier(.23,1,.32,1) backwards}')
      && css.includes('@keyframes rowIn{from{opacity:0;transform:translateY(8px)}to{opacity:1;transform:none}}'));
    check('(7) VFX module defines the toggle + burst + layout hooks',
      typeof r.dom.window.vfxStart === 'function'
      && typeof r.dom.window.vfxBurst === 'function'
      && typeof r.dom.window.vfxSetOn === 'function'
      && typeof r.dom.window.staggerRows === 'function');
    const mainJs = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].map((m) => m[1])[1] || '';
    check('(7) vfxStart guards on missing THREE / failed WebGL (fallback)',
      mainJs.includes("typeof THREE==='undefined'")
      && mainJs.includes("catch(e){cv.style.display='none';return}"));
    check('(7) DPR capped at 1.5, single renderer, pause on tab hide',
      mainJs.includes('Math.min(window.devicePixelRatio||1,1.5)')
      && mainJs.includes("document.addEventListener('visibilitychange'"));
    check('(7) Animation driven by elapsed time, per-particle phase arrays',
      mainJs.includes('vfxTime+=dt') && mainJs.includes('B.ph[i]'));
    check('(7) Equalizer freezes when paused (only updates if vfxPlaying)',
      mainJs.includes('if(vfxHasCurrent&&vfxPlaying)'));
    r.dom.window.close();
  }

  // ---- run 8: regressions — v63 toast/spinner, v62 2K+QR, v61 device flow ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const css = d.querySelector('style').textContent;
    const q = d.getElementById('qualitySel');
    const qVals = q ? Array.from(q.options).map((o) => o.value) : [];
    check('(8) qualitySel still has 1440p + 1440p60 (v62 2K untouched)',
      qVals.includes('1440p') && qVals.includes('1440p60'));
    check('(8) qrPosSel still has all 4 corners (v62 QR untouched)',
      d.getElementById('qrPosSel')
      && ['tl', 'tr', 'bl', 'br'].every((v) => Array.from(d.getElementById('qrPosSel').options).map((o) => o.value).includes(v)));
    check('(8) Device button #authDeviceLogin still exists (v61 flow untouched)',
      !!d.getElementById('authDeviceLogin')
      && d.getElementById('authDeviceLogin').textContent.includes('Đăng nhập bằng mã TV'));
    check('(8) Toast rule intact (centred pill, v63 fix)',
      css.includes('#toast{position:fixed;left:0;right:0;margin-left:auto;margin-right:auto'));
    check('(8) Spinner rule intact (.spin + spn keyframes)',
      css.includes('@keyframes spn{to{transform:rotate(360deg)}}'));
    check('(8) Result cards still 108x61 thumbs / 69px rows (untouched)',
      css.includes('.row img{width:108px;height:61px'));
    check('(8) No page JS errors at load', r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v64: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v64 crashed:', e); process.exit(2); });
