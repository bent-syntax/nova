// Runs in the TikTok page in Nova's little phone (Reel.java); reel.py sends it. Only reads and scrolls: never likes, follows, posts, sends or signs in.
// nova.seen([...]) = what the page says about videos it got; nova.seen({now: id, left: seconds}) = what is playing.
(() => {
  if (window.__nova || !window.nova) return; window.__nova = 1; let last = '';
  const short = (s, n) => String(s || '').replace(/\s+/g, ' ').trim().slice(0, n), told = new Set();
  const words = v => { const s = (v.video?.subtitleInfos || []).filter(s => s.Source === 'ASR')[0] || (v.video?.subtitleInfos || [])[0]; if (!s) return Promise.resolve('');
    return Promise.race([real(s.Url).then(r => r.text()), new Promise(r => setTimeout(() => r(''), 4000))]).then(t => short(t.split(/\r?\n/).filter(l => l && !/-->|^WEBVTT|^\d+$/.test(l)).join(' '), 260)).catch(() => ''); };
  const real = window.fetch.bind(window);
  const list = (b, url) => { const L = (b?.itemList || (b?.itemInfo?.itemStruct ? [b.itemInfo.itemStruct] : [])).filter(v => v?.id && !v.isAd && !told.has(v.id)); if (!L.length) return; L.forEach(v => told.add(v.id));
    Promise.all(L.map(v => words(v).then(w => ({ id: v.id, text: short(v.desc, 220), by: short(v.author?.uniqueId, 40), music: v.music?.original ? '' : short(v.music?.title, 50), sec: v.video?.duration || 0, likes: v.stats?.diggCount || 0, lang: v.textLanguage || '', ai: !!(v.aigcLabelType || v.AIGCDescription), follow: /\/following\//.test(url || ''), cover: v.video?.originCover || v.video?.cover || '', said: w })))).then(x => nova.seen(JSON.stringify(x))); };
  for (const k of ['json', 'text']) { const old = Response.prototype[k]; Response.prototype[k] = function () { const p = old.call(this); if (/item_list|item\/detail/.test(this.url)) p.then(b => { try { list(typeof b === 'string' ? JSON.parse(b) : b, this.url); } catch (e) { } }, () => { }); return p; }; }
  const top = v => Math.abs(v.closest('[data-e2e="recommend-list-item-container"]')?.getBoundingClientRect().top || 0);
  const now = () => [...document.querySelectorAll('video')].filter(v => !v.paused && v.readyState > 1).sort((a, b) => top(a) - top(b))[0];
  const idOf = v => { for (let e = v, i = 0; e && i < 9; e = e.parentElement, i++) { const m = /(\d{17,20})/.exec(e.id || ''); if (m) return m[1]; } return (/\/(?:video|photo)\/(\d+)/.exec(location.pathname) || [])[1] || ''; };
  // the playing video is drawn on a layer over the whole page, so the page itself stays as it is and goes on working
  const layer = document.createElement('canvas'), pen = layer.getContext('2d'); layer.style.cssText = 'position:fixed;inset:0;width:100vw;height:100vh;background:#000;z-index:2147483647;margin:0;padding:0;border:0;max-width:none;max-height:none'; layer.popover = 'manual'; let on = null, beat = 0;
  const draw = () => { requestAnimationFrame(draw); layer.style.left = visualViewport.offsetLeft + 'px'; layer.style.top = visualViewport.offsetTop + 'px';   // the page is wider than the little screen and can be shifted
    if (!on || on.paused || !on.videoWidth) return; const W = layer.width = innerWidth * devicePixelRatio, H = layer.height = innerHeight * devicePixelRatio, a = W / on.videoWidth, b = H / on.videoHeight, k = Math.max(a, b) / Math.min(a, b) < 1.25 ? Math.max(a, b) : Math.min(a, b); pen.drawImage(on, (W - on.videoWidth * k) / 2, (H - on.videoHeight * k) / 2, on.videoWidth * k, on.videoHeight * k); };
  requestAnimationFrame(draw);
  setInterval(() => {
    if (document.body && (!layer.isConnected || !layer.matches(':popover-open'))) { document.body.append(layer); try { layer.showPopover(); } catch (e) { } }   // above everything, also above TikTok's own "sign in" window
    for (const v of document.querySelectorAll('video')) v.muted = true;
    on = now() || on; if (!on) return;
    const id = idOf(on); if (id && id !== last) { last = id; try { const d = JSON.parse(document.getElementById('__UNIVERSAL_DATA_FOR_REHYDRATION__').textContent).__DEFAULT_SCOPE__; for (const k in d) if (d[k]?.itemInfo) list(d[k]); } catch (e) { }   // the page of one video
      if (!told.has(id)) { const c = on.closest('[data-e2e="recommend-list-item-container"]') || document, q = k => c.querySelector(`[data-e2e="${k}"]`)?.innerText; if (q('video-desc') || q('browse-video-desc') || q('video-closed-caption')) nova.seen(JSON.stringify([{ id, guess: true, text: short(q('video-desc') || q('browse-video-desc'), 220), by: short((c.querySelector('a[href*="/@"]')?.getAttribute('href') || '').split('@')[1]?.split('/')[0], 40), sec: on.duration || 0, likes: 0, said: short(q('video-closed-caption'), 160) }])); }   // the first videos are in the page itself; the list may still tell more
      nova.seen(JSON.stringify({ now: id, left: Math.round((on.duration || 0) - on.currentTime) })); }
    if (id && ++beat % 8 === 0 && !on.paused && on.videoWidth) { const c = document.createElement('canvas'), k = Math.min(260 / on.videoWidth, 360 / on.videoHeight); c.width = on.videoWidth * k; c.height = on.videoHeight * k;   // a small still: it stays on the laptop until she says something about the video
      try { c.getContext('2d').drawImage(on, 0, 0, c.width, c.height); nova.seen(JSON.stringify({ still: id, jpg: c.toDataURL('image/jpeg', .6).split(',')[1] })); } catch (e) { } }
  }, 300);
  window.novaNext = () => { const L = [...document.querySelectorAll('[data-e2e="recommend-list-item-container"]')], i = L.findIndex(x => on && x.contains(on)); (L[i + 1] || L[0])?.scrollIntoView({ behavior: 'smooth' }); };
  window.novaPlay = play => { if (on) play ? on.play() : on.pause(); };
})();
