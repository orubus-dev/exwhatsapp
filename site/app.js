/* exwa.pages.dev — no build, no deps, no trackers. */
(() => {
  'use strict';

  const $ = (id) => document.getElementById(id);

  /* Major releases carry a name; patches are plain numbers. */
  const RELEASE_NAMES = { '0.2.0': 'Astral' };

  /* Honest byte formatting. */
  const fmtBytes = (n) => {
    if (!Number.isFinite(n) || n <= 0) return null;
    if (n >= 1048576) {
      const mb = n / 1048576;
      return (mb >= 100 ? Math.round(mb) : Math.round(mb * 10) / 10) + ' MB';
    }
    if (n >= 1024) return Math.round(n / 1024) + ' KB';
    return n.toLocaleString('en-US') + ' B';
  };

  /* Release notes historically end with "<bytes> B" — read it when
     the manifest has no explicit size field. */
  const parseSize = (notes) => {
    if (typeof notes !== 'string') return null;
    const m = notes.match(/([\d][\d,]*)\s*B(?![A-Za-z])/);
    if (!m) return null;
    const n = Number(m[1].replace(/,/g, ''));
    return Number.isFinite(n) && n > 0 ? n : null;
  };

  /* ---------------- live version card ---------------- */

  const loadOta = async () => {
    const version = $('ota-version');
    const sha = $('ota-sha');
    const size = $('ota-size');
    const apk = $('ota-apk');
    const all = $('ota-release');
    const status = $('ota-status');
    const body = $('ota-body');
    const fallback = $('ota-fallback');
    if (!version || !status) return;

    try {
      const res = await fetch('ota/latest.json', { cache: 'no-store' });
      if (!res.ok) throw new Error('HTTP ' + res.status);
      const m = await res.json();

      const v = String(m.version || '');
      version.textContent = v
        ? 'v' + v + (RELEASE_NAMES[v] ? ' — ' + RELEASE_NAMES[v] : '')
        : '—';

      const hash = String(m.sha256 || '');
      sha.textContent = hash;
      sha.disabled = !hash;

      const raw = typeof m.sizeBytes === 'number' ? m.sizeBytes
        : typeof m.size === 'number' ? m.size
        : parseSize(m.notes);
      size.textContent = fmtBytes(raw) || '—';

      if (typeof m.url === 'string' && m.url.indexOf('https://') === 0) {
        apk.href = m.url;
      } else {
        apk.href = 'https://github.com/orubus-dev/exwhatsapp/releases/latest';
      }
      if (v) {
        all.href = 'https://github.com/orubus-dev/exwhatsapp/releases/tag/v' + v;
      } else {
        all.href = 'https://github.com/orubus-dev/exwhatsapp/releases/latest';
      }

      status.textContent = 'live';
      status.classList.add('ok');
    } catch (err) {
      body.hidden = true;
      fallback.hidden = false;
      const why = err && err.message ? err.message : 'offline';
      fallback.textContent =
        'The OTA manifest could not be reached right now (' + why + '). ' +
        'Downloads always work on GitHub releases.';
      status.textContent = 'offline';
    }
  };

  /* ---------------- copy sha256 ---------------- */

  const bindCopy = () => {
    const btn = $('ota-sha');
    if (!btn) return;
    let t;
    btn.addEventListener('click', async () => {
      const text = (btn.textContent || '').trim();
      if (!text || text === '—') return;
      let ok = false;
      try {
        await navigator.clipboard.writeText(text);
        ok = true;
      } catch (e) {
        /* clipboard unavailable — leave the hash as-is */
      }
      if (!ok) return;
      btn.classList.add('copied');
      btn.textContent = 'copied to clipboard';
      clearTimeout(t);
      t = setTimeout(() => {
        btn.classList.remove('copied');
        btn.textContent = text;
      }, 1400);
    });
  };

  /* ---------------- scroll reveals ---------------- */

  const bindReveal = () => {
    const els = document.querySelectorAll('.reveal');
    if (!('IntersectionObserver' in window) ||
        (window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches)) {
      els.forEach((el) => el.classList.add('in'));
      return;
    }
    const io = new IntersectionObserver((entries) => {
      for (const en of entries) {
        if (en.isIntersecting) {
          en.target.classList.add('in');
          io.unobserve(en.target);
        }
      }
    }, { threshold: 0.12, rootMargin: '0px 0px -8% 0px' });
    els.forEach((el) => io.observe(el));
  };

  /* ---------------- boot ---------------- */

  const year = $('year');
  if (year) year.textContent = String(new Date().getFullYear());

  bindReveal();
  bindCopy();
  loadOta();
})();
