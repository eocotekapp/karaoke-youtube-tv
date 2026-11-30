// jsdom panel test for v1.0.62 — real PAGE extracted from source
// (/tmp/v62-page.html, same extractor as v60/v61: Java \uXXXX
// escapes become real chars).
// v1.0.62 = v1.0.61 + (1) 2K playback: "1440p" / "1440p60" options
// in the Settings quality select (HLS track selector picks the
// 2560x1440 variant — proven live 2026-11-30: the VISIONOS master
// manifest carries 2560x1440@60, BANDWIDTH=14050349); default stays
// 1080p60, "auto" still caps at 1080p. The Java side (selector
// params, bitrate caps, progressive fallback to itag 37) is proven
// by the Java harness TestV62 (30/30).
// (2) Floating-QR settings in the Settings tab: position (4
// corners), size slider 32-128dp (default 64, playing = 3/4),
// white-border padding slider 0-16dp (default 4). POSTs go to
// /api/qrsettings with all three values; GET /api/state carries
// qrPos/qrSize/qrPad for init. The Java side (QrOverlayService
// prefs, gravity, shrink ratio) needs a real Context, so it is
// covered here by the endpoint contract, not by the Java harness.
// SECURITY: no real secret, client secret or password appears in
// this file, in the page, or in any test.
const fs = require('fs');
const { JSDOM, VirtualConsole } = require('jsdom');

const html = fs.readFileSync('/tmp/v62-page.html', 'utf-8');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

const results = [];
function check(name, ok) { results.push([ok ? 'PASS' : 'FAIL', name]); }

function makeDom(opts) {
  opts = opts || {};
  const posts = [];
  const gets = [];
  const opened = [];
  const wins = [];
  const jsdomErrors = [];
  const qrState = opts.qr || { pos: 'tr', size: 64, pad: 4 };
  const qualityPref = opts.qualityPref || '1080p60';
  const qrFail = !!opts.qrFail;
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
          obj = { ok: true, state: '1,0,0,0,0,', queue: [], current: null,
            index: 0, volume: 100, pinggyPro: true,
            pinggyUrl: 'https://oculdkcqgo.a.pinggy.link',
            updateState: 'none', autoUpdate: true, updateAvailable: false,
            authSignedIn: false, authAccount: '', authSource: 'none',
            authExpired: false, authHasClient: false,
            videoQuality: '', videoWidth: 0, videoHeight: 0, videoFps: 0,
            videoQualityPref: qualityPref,
            qrPos: qrState.pos, qrSize: qrState.size, qrPad: qrState.pad,
            warpEnabled: false, warpState: 'off', warpIp: '', warpError: '' };
        } else if (up.includes('/api/qrsettings')) {
          if (qrFail) {
            obj = { ok: false, message: 'Cài đặt QR không hợp lệ' };
          } else {
            const pos = (body && body.pos) || qrState.pos;
            const size = parseInt(body && body.size, 10);
            const pad = parseInt(body && body.pad, 10);
            const okPos = ['tl', 'tr', 'bl', 'br'].includes(pos);
            const okSize = !isNaN(size) && size >= 32 && size <= 128;
            const okPad = !isNaN(pad) && pad >= 0 && pad <= 16;
            obj = (okPos && okSize && okPad)
              ? { ok: true, pos, size, pad }
              : { ok: false, message: 'Cài đặt QR không hợp lệ' };
          }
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
    qrPosts: () => posts.filter((p) => p.url.includes('/api/qrsettings')),
    qualityPosts: () => posts.filter((p) => p.url.includes('/api/quality')) };
}

(async () => {
  // ---- run 1: new controls exist with the right ranges/defaults ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const q = d.getElementById('qualitySel');
    const qVals = q ? Array.from(q.options).map((o) => o.value) : [];
    check('(1) qualitySel has 1440p + 1440p60 (2K) options',
      qVals.includes('1440p') && qVals.includes('1440p60'));
    check('(1) qualitySel still has all old options (auto..1080p60)',
      ['auto', '144p', '240p', '360p', '480p', '720p', '1080p', '1080p60']
        .every((v) => qVals.includes(v)));
    check('(1) 2K options are labelled 2K',
      Array.from(q.options).some((o) => o.value === '1440p' && o.textContent.includes('2K'))
      && Array.from(q.options).some((o) => o.value === '1440p60' && o.textContent.includes('2K')));
    const pos = d.getElementById('qrPosSel');
    const posVals = pos ? Array.from(pos.options).map((o) => o.value) : [];
    check('(1) qrPosSel has all 4 corners (tl/tr/bl/br)',
      ['tl', 'tr', 'bl', 'br'].every((v) => posVals.includes(v)));
    check('(1) qrPosSel defaults to tr (top-right, as before)',
      pos && pos.value === 'tr');
    const sz = d.getElementById('qrSizeRange');
    check('(1) qrSizeRange is 32..128 step 4, default 64',
      !!sz && sz.min === '32' && sz.max === '128' && sz.step === '4' && sz.value === '64');
    check('(1) qrSizeVal shows 64dp at load',
      d.getElementById('qrSizeVal').textContent === '64dp');
    const pd = d.getElementById('qrPadRange');
    check('(1) qrPadRange is 0..16 step 1, default 4',
      !!pd && pd.min === '0' && pd.max === '16' && pd.step === '1' && pd.value === '4');
    check('(1) qrPadVal shows 4dp at load',
      d.getElementById('qrPadVal').textContent === '4dp');
    check('(1) No page JS errors at load', r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- run 2: updFoot inits all controls from /api/state ----
  {
    const r = makeDom({ qr: { pos: 'bl', size: 96, pad: 8 }, qualityPref: '1440p60' });
    const d = r.dom.window.document;
    await sleep(600); // updFoot runs at load
    check('(2) qualitySel init from videoQualityPref=1440p60',
      d.getElementById('qualitySel').value === '1440p60');
    check('(2) qrPosSel init from qrPos=bl',
      d.getElementById('qrPosSel').value === 'bl');
    check('(2) qrSizeRange + label init from qrSize=96',
      d.getElementById('qrSizeRange').value === '96'
      && d.getElementById('qrSizeVal').textContent === '96dp');
    check('(2) qrPadRange + label init from qrPad=8',
      d.getElementById('qrPadRange').value === '8'
      && d.getElementById('qrPadVal').textContent === '8dp');
    r.dom.window.close();
  }

  // ---- run 3: quality 1440p posts /api/quality ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const q = d.getElementById('qualitySel');
    q.value = '1440p';
    q.dispatchEvent(new r.dom.window.Event('change', { bubbles: true }));
    await sleep(300);
    check('(3) 1440p posts /api/quality {quality:1440p}',
      r.qualityPosts().some((p) => p.body && p.body.quality === '1440p'));
    check('(3) Toast confirms the saved quality',
      (d.getElementById('toast').textContent || '').includes('Đã lưu chất lượng: 1440p'));
    r.dom.window.close();
  }

  // ---- run 4: QR position change posts all three values ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const pos = d.getElementById('qrPosSel');
    pos.value = 'bl';
    pos.dispatchEvent(new r.dom.window.Event('change', { bubbles: true }));
    await sleep(300);
    const p = r.qrPosts()[0];
    check('(4) Position change posts /api/qrsettings',
      r.qrPosts().length >= 1);
    check('(4) Post carries pos=bl + current size=64 + pad=4',
      !!p && p.body && p.body.pos === 'bl' && p.body.size === '64' && p.body.pad === '4');
    check('(4) Toast confirms the QR was saved',
      (d.getElementById('toast').textContent || '').includes('Đã lưu mã QR'));
    r.dom.window.close();
  }

  // ---- run 5: QR size slider updates the label live, posts on change ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const sz = d.getElementById('qrSizeRange');
    sz.value = '96';
    sz.dispatchEvent(new r.dom.window.Event('input', { bubbles: true }));
    check('(5) Size input updates the label live (no POST yet)',
      d.getElementById('qrSizeVal').textContent === '96dp'
      && r.qrPosts().length === 0);
    sz.dispatchEvent(new r.dom.window.Event('change', { bubbles: true }));
    await sleep(300);
    check('(5) Size change posts size=96 (pos/pad unchanged)',
      r.qrPosts().some((p) => p.body && p.body.size === '96'
        && p.body.pos === 'tr' && p.body.pad === '4'));
    r.dom.window.close();
  }

  // ---- run 6: QR pad slider, edge value 0 is posted (not dropped) ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    const pd = d.getElementById('qrPadRange');
    pd.value = '0';
    pd.dispatchEvent(new r.dom.window.Event('input', { bubbles: true }));
    check('(6) Pad input updates the label live to 0dp',
      d.getElementById('qrPadVal').textContent === '0dp');
    pd.dispatchEvent(new r.dom.window.Event('change', { bubbles: true }));
    await sleep(300);
    check('(6) Pad change posts pad=0 (0 is a valid value, not dropped as falsy)',
      r.qrPosts().some((p) => p.body && p.body.pad === '0'));
    r.dom.window.close();
  }

  // ---- run 7: failed save shows the server error toast ----
  {
    const r = makeDom({ qrFail: true });
    const d = r.dom.window.document;
    await sleep(300);
    const pos = d.getElementById('qrPosSel');
    pos.value = 'br';
    pos.dispatchEvent(new r.dom.window.Event('change', { bubbles: true }));
    await sleep(300);
    check('(7) Failed save toasts the server message',
      (d.getElementById('toast').textContent || '').includes('Cài đặt QR không hợp lệ'));
    r.dom.window.close();
  }

  // ---- run 8: regressions — v61 device flow + old quality intact ----
  {
    const r = makeDom();
    const d = r.dom.window.document;
    await sleep(300);
    check('(8) Device button #authDeviceLogin still exists (v61 flow untouched)',
      !!d.getElementById('authDeviceLogin')
      && d.getElementById('authDeviceLogin').textContent.includes('Đăng nhập bằng mã TV'));
    check('(8) Web Google button #authLogin still exists (web flow untouched)',
      !!d.getElementById('authLogin')
      && d.getElementById('authLogin').textContent.includes('Đăng nhập bằng Google'));
    check('(8) #deviceRow + #deviceStatusRow hidden at load',
      d.getElementById('deviceRow').style.display === 'none'
      && d.getElementById('deviceStatusRow').style.display === 'none');
    check('(8) Default quality is still 1080p60 (2K is opt-in, not the default)',
      d.getElementById('qualitySel').value === '1080p60');
    check('(8) No page JS errors at load', r.jsdomErrors.length === 0);
    r.dom.window.close();
  }

  // ---- summary ----
  let pass = 0, fail = 0;
  for (const [s, name] of results) { if (s === 'PASS') pass++; else { fail++; console.log('FAIL:', name); } }
  console.log(`test-v62: ${pass} PASS, ${fail} FAIL (${results.length} checks)`);
  process.exit(fail ? 1 : 0);
})().catch((e) => { console.error('test-v62 crashed:', e); process.exit(2); });
