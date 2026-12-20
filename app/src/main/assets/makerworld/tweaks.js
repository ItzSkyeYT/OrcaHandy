// OrcaHandy's small changes to MakerWorld's pages, inside the app only. Behind the pause
// switch's "pageTweaks". It changes nothing on MakerWorld itself and sends nothing anywhere:
//  - the site's "Open in Bambu Handy" (the bottom bar's main button, its menu entry) reads "Open in OrcaHandy", and a tap
//    on it runs the site's own "Download 3MF", which the app then takes;
//  - the pop-up that asks to open the Bambu Handy app is closed with its own other button.
// It finds things by the product name ("Bambu Handy", the same in every language) and the site's own parts; when the site
// changes and they aren't there, it does nothing and the site works as it does in a browser.
(function () {
  if (window.__orcaHandyTweaks) return;
  window.__orcaHandyTweaks = true;
  var HANDY = /Bambu\s*Handy/;
  // While the script itself clicks the site's entry, its own catchers let that click through.
  var clicking = false;
  function press(el) { clicking = true; try { el.click(); } finally { clicking = false; } }

  function relabel(el) {
    var walk = document.createTreeWalker(el, NodeFilter.SHOW_TEXT), n;
    while ((n = walk.nextNode())) if (HANDY.test(n.textContent)) n.textContent = n.textContent.replace(HANDY, 'OrcaHandy');
  }

  // The site's own "Download 3MF": in the bottom bar's menu, opened first if it's closed. [main]: the button that was tapped.
  function downloadThreeMf(main) {
    function entry() {
      // Anywhere on the page but the bottom bar's own button: the menu isn't built the same in an app as in a browser.
      var all = Array.prototype.filter.call(document.querySelectorAll('body *'), function (e) { return !(main && main.parentElement && main.parentElement.contains(e)); });
      // Drawn nowhere inside an app (MakerWorld's glitch), but there and pressable.
      var hidden = null;
      for (var i = 0; i < all.length; i++) {
        var e = all[i];
        if (e.children.length !== 0 || !/3MF/.test(e.textContent || '')) continue;
        if (e.getBoundingClientRect().height > 0) return e;
        hidden = hidden || e;
      }
      return hidden;
    }
    var found = entry();
    if (found) { say('pressing the menu\'s 3MF entry'); press(found); return; }
    var toggle = toggleOf(main);
    if (!toggle) { say('no menu found beside the button'); return; }
    say('opening the menu');
    press(toggle);
    var tries = 0, wait = setInterval(function () {
      var e = entry();
      if (e || ++tries > 30) { clearInterval(wait); if (e) { say('pressing the menu\'s 3MF entry'); press(e); } else say('the menu showed no 3MF entry'); }
    }, 100);
  }

  // The ▾ beside the bottom bar's main button: the nearest thing up from it that has an icon of its own, outside the button.
  function toggleOf(main) {
    var box = main && main.parentElement;
    for (var up = 0; box && up < 4; up++, box = box.parentElement) {
      var icons = box.querySelectorAll('svg');
      for (var i = 0; i < icons.length; i++) {
        if (main.contains(icons[i])) continue;
        var t = icons[i];
        while (t.parentElement && t.parentElement !== box && !t.parentElement.contains(main)) t = t.parentElement;
        return t;
      }
    }
    return document.querySelector('.is-stuck .icon-box') || document.querySelector('.icon-box');
  }

  // The whole button around the main button's text: up from it as far as the box that also holds the ▾, not into it. A tap
  // anywhere on the button is ours, a tap on the ▾ the site's.
  // Seen on the emulator: <div><span.primaryButton>text</span><div.icon-box>▾</div></div>, the outer box the green
  // button that takes taps; so that box, with taps on the ▾ left to the site.
  function buttonOf(main) {
    var toggle = toggleOf(main);
    if (!toggle) return main;
    var b = main;
    while (b.parentElement && !b.parentElement.contains(toggle)) b = b.parentElement;
    return b.parentElement || main;
  }

  // Only taps on [el] itself are ours; anything beside it (the ▾ above all) stays the site's.
  function makeOurs(el, main) {
    if (!el || el.getAttribute('data-orca')) return;
    el.setAttribute('data-orca', '1');
    var toggle = main ? toggleOf(main) : null;
    el.addEventListener('click', function (e) {
      if (clicking || (toggle && el !== toggle && toggle.contains(e.target))) return;
      e.preventDefault();
      e.stopImmediatePropagation();
      take(main);
    }, true);
  }

  // Lines for the app's log (logcat OrcaMakerWorld), so a step that fails on a phone says which.
  function say(text, max) { try { if (window.orcaTake) window.orcaTake.postMessage(JSON.stringify({ log: String(text).slice(0, max || 300) })); } catch (e) {} }

  // Once a page: the bottom bar's shape (tags, classes and short texts only), for when a phone's differs from what was seen.
  var described = '';
  function describe(main) {
    if (described === location.pathname) return;
    described = location.pathname;
    var box = main;
    for (var i = 0; i < 3 && box.parentElement; i++) box = box.parentElement;
    function shape(el, depth) {
      if (depth > 6) return '';
      var cls = (el.getAttribute('class') || '').split(' ').slice(0, 2).join('.');
      var kids = Array.prototype.map.call(el.children, function (c) { return shape(c, depth + 1); }).join('');
      var own = el.children.length === 0 ? (el.textContent || '').trim().slice(0, 24) : '';
      return '<' + el.tagName.toLowerCase() + (cls ? '.' + cls : '') + (own ? ' "' + own + '"' : '') + '>' + kids;
    }
    say('bar: ' + shape(box, 0), 1500);
  }

  // The profile shown: the site keeps it in the address (#profileId-123).
  function profileId() {
    var m = /profileId-(\d+)/.exec(location.hash || '');
    return m ? m[1] : null;
  }

  // Our tap: the profile's 3MF the way the site's own download gets it (its address from MakerWorld, asked from this signed-in
  // page), handed to the app; if that doesn't work, the site's own "Download 3MF" in its menu.
  function take(main) {
    var id = profileId();
    if (!id || !window.fetch || !window.orcaTake) { say('no profile in the address; the site\'s menu instead'); downloadThreeMf(main); return; }
    say('asking MakerWorld for profile ' + id + "'s 3MF");
    fetch('/api/v1/design-service/instance/' + id + '/f3mf?type=download', { credentials: 'include' })
      .then(function (r) { return r.json().then(function (j) { return { status: r.status, body: j }; }, function () { return { status: r.status, body: null }; }); })
      .then(function (a) {
        if (a.status === 200 && a.body && a.body.url) {
          say('MakerWorld gave its address');
          window.orcaTake.postMessage(JSON.stringify({ take: a.body.url, name: a.body.name || null }));
        } else {
          say('MakerWorld answered ' + a.status + (a.body && a.body.code !== undefined ? ' code ' + a.body.code : '') + '; the site\'s own download instead');
          sitesOwn(main);
        }
      }, function (e) { say('asking failed: ' + e + '; the site\'s own download instead'); sitesOwn(main); });
  }

  // The site's own download: its button itself when it says "Download 3MF" (the app takes the file it opens), else its menu's entry.
  function sitesOwn(main) {
    var original = main.getAttribute('data-orca-said') || '';
    if (/3MF/.test(original)) { say('pressing the site\'s own Download 3MF'); press(buttonOf(main)); return; }
    downloadThreeMf(main);
  }

  function pass() {
    // The pop-up asking to open the Bambu Handy app: closed with its other button.
    var dialogs = document.querySelectorAll('.MuiDialog-root');
    for (var d = 0; d < dialogs.length; d++) {
      var dialog = dialogs[d];
      if (dialog.getAttribute('data-orca')) continue;
      var buttons = dialog.querySelectorAll('button');
      if (buttons.length !== 2) continue;
      var handy = HANDY.test(buttons[0].textContent || '') ? 0 : HANDY.test(buttons[1].textContent || '') ? 1 : -1;
      if (handy < 0) continue;
      dialog.setAttribute('data-orca', '1');
      buttons[1 - handy].click();
    }
    // The bottom bar's main button: the whole button is ours, its ▾ stays the site's.
    // Whatever it says: "Open in Bambu Handy", or "Download 3MF" once that was picked in its menu (the site remembers it
    // when signed in). Not "Download STL/CAD Files" (a design without profiles): that stays the site's.
    var mains = document.querySelectorAll('.primaryButton');
    for (var m = 0; m < mains.length; m++) {
      var says = mains[m].getAttribute('data-orca-said') || mains[m].textContent || '';
      if (!HANDY.test(says) && !/3MF/.test(says)) continue;
      if (!mains[m].getAttribute('data-orca-said')) mains[m].setAttribute('data-orca-said', says);
      relabel(mains[m]);
      if (/3MF/.test(says) && !HANDY.test(says)) mains[m].querySelectorAll('span').forEach(function (t) { if (t.children.length === 0 && /3MF/.test(t.textContent)) t.textContent = 'Open in OrcaHandy'; });
      describe(mains[m]);
      makeOurs(buttonOf(mains[m]), mains[m]);
    }
    // Its menu's entry.
    var spans = document.querySelectorAll('.MuiPopper-root span, .MuiPopper-root div');
    for (var s = 0; s < spans.length; s++) {
      var el = spans[s];
      // The entry itself, not a box that also holds "Download 3MF".
      if (el.children.length > 2 || !HANDY.test(el.textContent || '') || /3MF/i.test(el.textContent || '')) continue;
      relabel(el);
      makeOurs(rowOf(el), document.querySelector('.primaryButton'));
    }
  }

  // The menu entry's own row: up from its text, but never as far as what also holds "Download 3MF".
  function rowOf(el) {
    var row = el;
    while (row.parentElement && !/3MF/i.test(row.parentElement.textContent || '') && !row.parentElement.classList.contains('MuiPopper-root')) row = row.parentElement;
    return row;
  }

  var queued = false;
  function soon() {
    if (queued) return;
    queued = true;
    requestAnimationFrame(function () { queued = false; try { pass(); } catch (e) {} });
  }
  function start() {
    soon();
    new MutationObserver(soon).observe(document.documentElement, { childList: true, subtree: true });
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
})();
