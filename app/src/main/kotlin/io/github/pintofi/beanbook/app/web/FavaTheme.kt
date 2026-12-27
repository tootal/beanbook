package io.github.pintofi.beanbook.app.web

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.pintofi.beanbook.app.ui.theme.LedgerColours

/**
 * Makes Fava's reports look like the rest of the app (docs/ux.md §3).
 *
 * **Re-skinned, never restructured.** Fava themes itself through CSS custom properties and
 * honours an explicit `:root[data-color-scheme=dark|light]`. Almost everything here sets one of
 * *its* variables -- paper, ink, borders, tables, sidebar, header, the diff pair -- so a Fava
 * release that renames one simply stops taking that colour and renders its own. It fails to
 * their design, never to a broken page.
 *
 * **The header is the app's band, not a filled accent.** It used to be painted with the theme's
 * primary, which on a wallpaper-coloured phone was a salmon bar across a dark app (device audit
 * 2026-10-10). Now it is the same tint as the app's own top bar, with ink text, and the accent
 * is kept for links, buttons and the logo -- the way the app itself uses it.
 *
 * **The Reports top bar replaces Fava's own header row.** Fava's logo, breadcrumb, reload
 * button and its floating hamburger/+ buttons either duplicate the native bar above or put a
 * second control in front of it. They are hidden here: the two rules at the left of the app's
 * top bar open Fava's sidebar through [TOGGLE_SIDEBAR] (a one-way script into the page, still
 * no JavaScript bridge), the app's filter button opens a half-screen panel built here that
 * holds Fava's own time/account/filter fields (moving the live `.flex-row`, not recreating it,
 * so suggestions and clear buttons keep working), and New entry in the app opens Fava's own
 * add-transaction view through [OPEN_ADD_TRANSACTION]. On dashboards that print their active
 * range in a time-range pill (the investment trades panel), the pill is hidden in the app and
 * its text is shown as the time field's placeholder inside the filter panel instead.
 *
 * **The few rules that are not variables** are scoped to selectors Fava's own stylesheet uses
 * (`header`, `aside`, `article table`), and only change spacing, radius, wrapping and
 * scrolling -- never what is shown, apart from the redundant header controls above:
 * - phone width: tables scroll inside their own box instead of pushing the page sideways, text
 *   cells wrap (the Errors message column was off screen);
 * - phone width: a filter box's suggestion list becomes the width of the screen, under its own
 *   input, instead of hanging off the right edge with its entries cut off;
 * - type: the device's own sans and monospace, as in the rest of the app;
 * - the sidebar closes itself after one of its links is followed (it stayed open over the page).
 *
 * The script runs inside a `try`: a failure leaves Fava exactly as it would be with no theme.
 */
object FavaTheme {

    /**
     * The script that applies the theme.
     *
     * `evaluateJavascript` is the app running its own script *in* the page. It is not a
     * bridge: nothing here exposes an app object to page JavaScript, there is no
     * `addJavascriptInterface` anywhere in this file or its caller, and the rule that forbids
     * one is about the other direction (the project's security rules).
     *
     * Colours come from a [ColorScheme]; the optional filter-panel labels are localized
     * Android string resources. Every interpolated string goes through [jsString], so none of
     * them can close the literal; no ledger text, filename or user input is interpolated here.
     */
    fun script(
        scheme: ColorScheme,
        dark: Boolean,
        ledger: LedgerColours,
        filterTitle: String = "筛选",
        filterClose: String = "关闭筛选",
        filterReset: String = "重置",
        filterApply: String = "确认",
    ): String {
        // Every value comes from the scheme in use, so AMOLED's black paper and raised blacks
        // reach Fava without a case of their own.
        val css = buildString {
            // `:root[data-color-scheme]`, not plain `:root`. Fava sets its dark values on
            // `:root[data-color-scheme=dark]`, which is a more specific selector than `:root`
            // and wins no matter what order the stylesheets are in -- so in dark mode the
            // app's colour was silently ignored. Matching the specificity and relying on source
            // order (this style is appended last) is what applies. FavaThemeTest reads the
            // computed values back out of a real WebView.
            append(":root[data-color-scheme]{")
            variable("background", scheme.background)
            variable("background-darker", scheme.surfaceContainerLow)
            variable("background-darkest", scheme.surfaceContainer)
            variable("background-button", scheme.surfaceContainerHigh)
            variable("border-lighter", scheme.outlineVariant)
            variable("border", scheme.outlineVariant)
            variable("border-darker", scheme.outline)
            variable("text-color", scheme.onSurface)
            variable("text-color-lighter", scheme.onSurface)
            variable("text-color-lightest", scheme.onSurfaceVariant)
            variable("heading-color", scheme.onSurface)
            variable("code-background", scheme.surfaceContainerLow)
            variable("link-color", scheme.primary)
            variable("link-hover-color", scheme.onSurfaceVariant)
            variable("button-background", scheme.primary)
            variable("button-color", scheme.onPrimary)
            variable("button-muted-background", scheme.surfaceContainerHigh)
            variable("button-muted-color", scheme.onSurface)

            // The header as the app's band: the same tint as the top bar, ink on it.
            variable("header-background", scheme.surfaceContainerLow)
            variable("header-color", scheme.onSurface)
            // The filter boxes that sit inside the header, a step up from the band so they
            // read as fields; left alone they were Fava's fixed #3282b3 blue.
            variable("header-placeholder-background", scheme.surfaceContainerHigh)
            variable("header-placeholder-color", scheme.onSurfaceVariant)

            variable("sidebar-background", scheme.surfaceContainerLow)
            variable("sidebar-color", scheme.onSurfaceVariant)
            variable("sidebar-hover-color", scheme.primary)
            variable("sidebar-border", scheme.outlineVariant)
            variable("summary-background", scheme.surfaceContainerLow)
            variable("summary-background-darker", scheme.surfaceContainer)
            variable("table-header-text", scheme.onSurfaceVariant)
            variable("table-header-background", scheme.surfaceContainer)
            variable("table-border", scheme.outlineVariant)
            variable("table-background-even", scheme.surfaceContainerLow)
            variable("treetable-expander", scheme.primary)
            variable("mobile-button-text", scheme.onSurface)
            variable("placeholder-color", scheme.onSurfaceVariant)
            variable("placeholder-background", if (dark) scheme.surfaceContainerHigh else scheme.surfaceContainerLowest)

            // The gain/loss *text* colour, so a difference keeps its colour across the line
            // between the app's own screens and Fava's: green up, carmine
            // down, never red and green alone -- the sign carries the meaning.
            //
            // `--diff-green`/`--diff-red` rather than `--diff-positive`/`--diff-negative`: Fava
            // defines the latter in terms of the former and swaps them for people who prefer the
            // opposite convention, so overriding the source pair keeps that preference working.
            //
            // **This does not reach the charts.** Fava colours them in its JavaScript with a D3
            // scale and no CSS variable behind it; recolouring them would mean reaching into
            // its scripts, which is the coupling this file exists not to have.
            variable("diff-green", ledger.positive)
            variable("diff-red", ledger.negative)

            // The device's own faces, as in the app (Type.kt): Fava bundles Fira, and a report
            // set in another typeface read as another app.
            append("--font-family:system-ui,sans-serif;")
            append("--font-family-monospaced:monospace;")
            append("}")

            // The journal defines its row tint on `.journal` itself.
            append(":root[data-color-scheme] .journal{")
            variable("journal-postings", scheme.surfaceContainerLow)
            variable("journal-hover-highlight", scheme.surfaceContainer)
            append("}")

            // The band meets the page with the app's hairline, not a shadow.
            append("header{box-shadow:none;border-bottom:1px solid ${scheme.outlineVariant.css()};}")
            // Fava's mark, recoloured to sit on the band: it is drawn in fixed white and pale
            // blue, which on a light band was invisible.
            append("header>svg path:first-child{fill:${scheme.onSurface.css()};}")
            append("header>svg path:last-child{fill:${scheme.primary.css()};}")
            // Controls at the app's control radius.
            append("button:not(.unset):not(.round),.button,input,select,textarea{border-radius:10px;}")

            // The dashboard table/chart cards can be a little wider than the phone viewport.
            // Without clipping the root viewport, a horizontal tab swipe first pans that overflow
            // (cropping the page under the finger) before our gesture handler can take over.
            // `clip` prevents viewport panning without making body a scroll container, so inner
            // tables and tab strips with their own overflow-x:auto keep scrolling.
            append("html,body{overflow-x:clip!important;max-width:100%;}body{overscroll-behavior-x:none;}#favaDashboardsApp{overflow-x:clip;background:var(--background,#fafbfb);}")
            // Reports already has a native top bar. Fava's logo, "ledger › report" breadcrumb,
            // reload button and its floating hamburger/+ row all repeat or compete with that
            // bar, so hide them. The filter row itself moves into the app's half-screen
            // filter panel (below); hiding the whole header only happens after that panel's
            // helper script is installed, so a script failure leaves Fava's own filter row
            // usable instead of hiding it with no replacement.
            append(
                "html.bca-reports-chrome header," +
                    ".aside-buttons{display:none!important;}",
            )

            // The investment trades dashboard prints its active time range as a pill above
            // the toolbar. In the app that range lives as the time field's hint inside the
            // filter panel (below), so the pill is redundant and crowds the phone toolbar.
            append("html.bca-reports-chrome [data-trades-time-range]{display:none!important;}")

            // Phone width: Fava's own breakpoint.
            append("@media (width<=767px){")
            append("aside{box-shadow:4px 0 16px ${scheme.scrim.css()}40;}")
            append("article table{display:block;max-width:100%;overflow-x:auto;}")
            append("article td:not(.num){white-space:normal;word-break:break-word;}")
            append("article pre{white-space:pre-wrap;word-break:break-word;}")
            append("}")

            // Half-screen filter panel: the native Reports bar opens it; Fava's own
            // `.flex-row` (time / account / filter inputs, with its suggestion lists and
            // clear buttons) is moved into the panel while open and moved back on close.
            // Keeping the original fields means Fava's query syntax, suggestions and
            // router updates stay exactly the same as before.
            append(
                """
                #bca-filter-overlay{position:fixed;inset:0;z-index:2147483000;display:flex;align-items:flex-end;justify-content:center;}
                #bca-filter-overlay[hidden]{display:none!important;}
                #bca-filter-overlay .bca-filter-scrim{position:absolute;inset:0;background:rgba(0,0,0,.38);opacity:0;transition:opacity .2s ease;touch-action:none;overscroll-behavior:contain;}
                #bca-filter-overlay .bca-filter-sheet{position:relative;width:100%;max-width:560px;max-height:84vh;box-sizing:border-box;display:flex;flex-direction:column;background:var(--background,#fff);color:var(--text-color,#111);border:1px solid var(--border,rgba(0,0,0,.12));border-bottom:0;border-radius:22px 22px 0 0;box-shadow:0 -8px 32px rgba(0,0,0,.2);transform:translateY(100%);transition:transform .22s cubic-bezier(.2,0,0,1);overflow:hidden;overscroll-behavior:contain;}
                #bca-filter-overlay.is-open .bca-filter-scrim{opacity:1;}
                #bca-filter-overlay.is-open .bca-filter-sheet{transform:translateY(0);}
                #bca-filter-overlay .bca-filter-grip{width:36px;height:4px;border-radius:999px;background:var(--border-darker,rgba(0,0,0,.22));margin:8px auto 2px;flex:none;}
                #bca-filter-overlay .bca-filter-head{display:flex;align-items:center;justify-content:space-between;padding:4px 10px 4px 16px;flex:none;}
                #bca-filter-overlay .bca-filter-title{font-size:17px;font-weight:600;line-height:1.3;}
                #bca-filter-overlay .bca-filter-close{width:40px;height:40px;border:0;border-radius:999px;background:transparent;color:var(--text-color-lightest,#667085);font-size:24px;line-height:1;display:flex;align-items:center;justify-content:center;cursor:pointer;padding:0;}
                #bca-filter-overlay .bca-filter-host{flex:1 1 auto;min-height:0;overflow-y:auto;padding:6px 16px 10px;-webkit-overflow-scrolling:touch;overscroll-behavior:contain;}
                #bca-filter-overlay .bca-filter-host > .flex-row{display:flex!important;flex-direction:column!important;align-items:stretch!important;gap:14px!important;width:100%!important;height:auto!important;margin:0!important;padding:0!important;flex:none!important;}
                #bca-filter-overlay .bca-filter-host > .flex-row > span{display:flex!important;flex-direction:column!important;align-items:stretch!important;gap:6px!important;position:relative!important;width:100%!important;max-width:100%!important;min-width:0!important;height:auto!important;margin:0!important;padding:0!important;flex:none!important;}
                #bca-filter-overlay .bca-filter-host > .flex-row > span::before{content:attr(data-bca-label);display:block;font-size:12px;line-height:1.3;font-weight:500;color:var(--text-color-lightest,#667085);}
                #bca-filter-overlay .bca-filter-host input[role="combobox"]{box-sizing:border-box!important;width:100%!important;height:48px!important;padding:0 42px 0 14px!important;margin:0!important;font-size:16px!important;line-height:1.4!important;color:var(--text-color,#111)!important;background:var(--header-placeholder-background,var(--background-button,#eee))!important;border:1px solid var(--border,rgba(0,0,0,.12))!important;border-radius:12px!important;outline:none!important;box-shadow:none!important;appearance:none!important;}
                #bca-filter-overlay .bca-filter-host input[role="combobox"]:focus{border-color:var(--link-color,#3282b3)!important;box-shadow:0 0 0 2px var(--link-color,#3282b3)!important;}
                #bca-filter-overlay .bca-filter-host span > button.muted.round{position:absolute!important;right:6px!important;bottom:6px!important;width:36px!important;height:36px!important;min-width:0!important;margin:0!important;padding:0!important;border:0!important;border-radius:999px!important;background:transparent!important;color:var(--text-color-lightest,#667085)!important;font-size:20px!important;line-height:1!important;display:flex!important;align-items:center!important;justify-content:center!important;cursor:pointer!important;box-shadow:none!important;}
                #bca-filter-overlay .bca-filter-host ul[role="listbox"]{position:absolute!important;left:0!important;right:0!important;top:calc(100% + 6px)!important;bottom:auto!important;width:auto!important;max-width:none!important;max-height:36vh!important;overflow:auto!important;margin:0!important;padding:4px 0!important;z-index:20!important;background:var(--background,#fff)!important;color:var(--text-color,#111)!important;border:1px solid var(--border,rgba(0,0,0,.12))!important;border-radius:12px!important;box-shadow:0 10px 28px rgba(0,0,0,.22)!important;}
                #bca-filter-overlay .bca-filter-host ul[role="listbox"][hidden]{display:none!important;}
                #bca-filter-overlay .bca-filter-host ul[role="listbox"] li{padding:10px 14px!important;font-size:15px!important;line-height:1.4!important;white-space:normal!important;word-break:break-word!important;}
                #bca-filter-overlay .bca-filter-actions{display:flex;gap:10px;padding:10px 16px calc(12px + env(safe-area-inset-bottom,0px));border-top:1px solid var(--border,rgba(0,0,0,.08));flex:none;background:var(--background,#fff);}
                #bca-filter-overlay .bca-filter-actions button{flex:1 1 0;min-height:46px;border-radius:12px;font-size:15px;font-weight:600;cursor:pointer;margin:0;}
                #bca-filter-overlay .bca-filter-reset{background:var(--button-muted-background,#eee);color:var(--button-muted-color,#111);border:1px solid var(--border,rgba(0,0,0,.12));}
                #bca-filter-overlay .bca-filter-apply{background:var(--button-background,#3282b3);color:var(--button-color,#fff);border:1px solid transparent;}
                """.trimIndent(),
            )
        }

        return """
            (function () {
              try {
                var root = document.documentElement;
                root.setAttribute('data-color-scheme', '${if (dark) "dark" else "light"}');
                var style = document.getElementById('$STYLE_ID');
                if (!style) {
                  style = document.createElement('style');
                  style.id = '$STYLE_ID';
                  document.head.appendChild(style);
                }
                style.textContent = ${css.jsString()};
                if (!window.$FILTERS_FLAG) {
                  // The half-screen filter panel. It keeps Fava's own three filter fields
                  // (including suggestions and clear buttons) by moving the existing
                  // `.flex-row` into the panel and moving it back on close. No JS bridge:
                  // the app reaches this only through evaluateJavascript.
                  window.$FILTERS_FLAG = (function () {
                    var home = null;
                    function overlay() { return document.getElementById('bca-filter-overlay'); }
                    function headerForm() {
                      var header = document.querySelector('header');
                      return header ? header.querySelector('.flex-row') : null;
                    }
                    function labelFields(host) {
                      var spans = host.querySelectorAll('.flex-row > span');
                      for (var i = 0; i < spans.length; i++) {
                        var span = spans[i];
                        var input = span.querySelector('input[role="combobox"]');
                        if (!input) continue;
                        var placeholder = input.getAttribute('data-bca-placeholder') ||
                          input.getAttribute('placeholder') || '';
                        var short = placeholder.split(/[（(]/)[0].trim() || placeholder;
                        if (short) span.setAttribute('data-bca-label', short);
                      }
                    }
                    var timeHintObserver = null;
                    var timeHintTimer = null;
                    function timeField(form) {
                      if (!form) return null;
                      var input = form.querySelector('input[role="combobox"][data-key="f t"]');
                      if (input) return input;
                      var inputs = form.querySelectorAll('input[role="combobox"]');
                      for (var i = 0; i < inputs.length; i++) {
                        var original = inputs[i].getAttribute('data-bca-placeholder') ||
                          inputs[i].getAttribute('placeholder') || '';
                        var label = original.split(/[（(]/)[0].trim();
                        if (label === '时间' || label === 'Time') return inputs[i];
                      }
                      return null;
                    }
                    function tradesTimeRange() {
                      var pill = document.querySelector('[data-trades-time-range]');
                      if (!pill) return '';
                      var text = (pill.textContent || '').replace(/\s+/g, ' ').trim();
                      if (!text) return '';
                      var cut = text.indexOf('：');
                      if (cut < 0) cut = text.indexOf(':');
                      if (cut >= 0) text = text.slice(cut + 1).trim();
                      return text;
                    }
                    function applyTimeHint(host) {
                      var input = timeField(host || activeForm());
                      if (!input) return;
                      if (!input.hasAttribute('data-bca-placeholder')) {
                        input.setAttribute('data-bca-placeholder', input.getAttribute('placeholder') || '');
                      }
                      var next = tradesTimeRange() || input.getAttribute('data-bca-placeholder') || '';
                      if ((input.getAttribute('placeholder') || '') !== next) {
                        input.setAttribute('placeholder', next);
                      }
                    }
                    function restoreTimeHint(form) {
                      var input = timeField(form);
                      if (input && input.hasAttribute('data-bca-placeholder')) {
                        input.setAttribute('placeholder', input.getAttribute('data-bca-placeholder'));
                      }
                    }
                    function stopTimeHintWatch() {
                      if (timeHintObserver) { timeHintObserver.disconnect(); timeHintObserver = null; }
                      if (timeHintTimer) { clearTimeout(timeHintTimer); timeHintTimer = null; }
                    }
                    function watchTimeHint() {
                      stopTimeHintWatch();
                      applyTimeHint(activeForm());
                      if (typeof MutationObserver !== 'function') return;
                      timeHintObserver = new MutationObserver(function () {
                        if (timeHintTimer) return;
                        timeHintTimer = setTimeout(function () {
                          timeHintTimer = null;
                          var el = overlay();
                          if (el && !el.hidden) applyTimeHint(activeForm());
                        }, 60);
                      });
                      var pane = document.getElementById('favaDashboardsApp') || document.body;
                      if (pane) timeHintObserver.observe(pane, { childList: true, subtree: true, characterData: true });
                    }
                    function ensure() {
                      var el = overlay();
                      if (el) return el;
                      el = document.createElement('div');
                      el.id = 'bca-filter-overlay';
                      el.hidden = true;
                      el.innerHTML = '<div class="bca-filter-scrim"></div>' +
                        '<section class="bca-filter-sheet" role="dialog" aria-modal="true">' +
                        '<div class="bca-filter-grip"></div>' +
                        '<div class="bca-filter-head"><span class="bca-filter-title"></span>' +
                        '<button type="button" class="bca-filter-close">\u00d7</button></div>' +
                        '<div class="bca-filter-host"></div>' +
                        '<div class="bca-filter-actions">' +
                        '<button type="button" class="bca-filter-reset"></button>' +
                        '<button type="button" class="bca-filter-apply"></button>' +
                        '</div></section>';
                      (document.body || document.documentElement).appendChild(el);
                      el.querySelector('.bca-filter-scrim').addEventListener('click', function () { close(); });
                      el.querySelector('.bca-filter-close').addEventListener('click', function () { close(); });
                      var resetButton = el.querySelector('.bca-filter-reset');
                      // Tapping Reset must not blur the input first: Fava applies on blur, so
                      // focusing Reset would submit the old value right before clearing it.
                      resetButton.addEventListener('mousedown', function (event) { event.preventDefault(); });
                      resetButton.addEventListener('click', function () { reset(); });
                      el.querySelector('.bca-filter-apply').addEventListener('click', function () {
                        blurForm();
                        close();
                      });
                      return el;
                    }
                    function activeForm() {
                      var el = overlay();
                      var host = el ? el.querySelector('.bca-filter-host') : null;
                      var form = host ? host.querySelector('.flex-row') : null;
                      return form || headerForm();
                    }
                    function blurForm() {
                      var form = activeForm();
                      var active = document.activeElement;
                      if (form && active && form.contains(active) && typeof active.blur === 'function') active.blur();
                    }
                    function open() {
                      var el = ensure();
                      if (!el.hidden) return true;
                      var form = headerForm();
                      if (!form) return false;
                      var host = el.querySelector('.bca-filter-host');
                      if (!home || home.parent !== form.parentNode) {
                        home = { parent: form.parentNode, next: form.nextSibling };
                      }
                      host.appendChild(form);
                      labelFields(host);
                      watchTimeHint();
                      el.hidden = false;
                      if (typeof requestAnimationFrame === 'function') {
                        requestAnimationFrame(function () { el.classList.add('is-open'); });
                      } else {
                        el.classList.add('is-open');
                      }
                      return true;
                    }
                    function close() {
                      var el = overlay();
                      if (!el) return false;
                      var host = el.querySelector('.bca-filter-host');
                      var form = host ? host.querySelector('.flex-row') : null;
                      stopTimeHintWatch();
                      if (form) {
                        blurForm();
                        restoreTimeHint(form);
                        if (home && home.parent && home.parent.isConnected) {
                          var next = home.next && home.next.parentNode === home.parent ? home.next : null;
                          home.parent.insertBefore(form, next);
                        } else {
                          var header = document.querySelector('header');
                          if (header) header.insertBefore(form, header.firstChild);
                        }
                      }
                      home = null;
                      el.classList.remove('is-open');
                      el.hidden = true;
                      return true;
                    }
                    function setInputValue(input, value) {
                      var descriptor = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
                      if (descriptor && descriptor.set) descriptor.set.call(input, value);
                      else input.value = value;
                      input.dispatchEvent(new Event('input', { bubbles: true }));
                      input.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    function reset() {
                      var form = activeForm();
                      if (!form) return false;
                      var cleared = false;
                      var buttons = form.querySelectorAll('button.muted.round');
                      for (var i = 0; i < buttons.length; i++) { buttons[i].click(); cleared = true; }
                      var inputs = form.querySelectorAll('input[role="combobox"]');
                      for (var j = 0; j < inputs.length; j++) {
                        if (inputs[j].value) { setInputValue(inputs[j], ''); cleared = true; }
                      }
                      return cleared;
                    }
                    function toggle() {
                      var el = overlay();
                      if (el && !el.hidden) return close();
                      return open();
                    }
                    function labels(config) {
                      var el = ensure();
                      el.querySelector('.bca-filter-title').textContent = config.title;
                      el.querySelector('.bca-filter-close').setAttribute('aria-label', config.close);
                      el.querySelector('.bca-filter-reset').textContent = config.reset;
                      el.querySelector('.bca-filter-apply').textContent = config.apply;
                      return true;
                    }
                    return { open: open, close: close, toggle: toggle, reset: reset, labels: labels };
                  })();
                }
                window.$FILTERS_FLAG.labels({
                  title: ${filterTitle.jsString()},
                  close: ${filterClose.jsString()},
                  reset: ${filterReset.jsString()},
                  apply: ${filterApply.jsString()}
                });
                window.__bcaToggleFilters = function () { return window.$FILTERS_FLAG.toggle(); };
                window.__bcaCloseFilters = function () { return window.$FILTERS_FLAG.close(); };
                root.classList.add('bca-reports-chrome');
                if (!window.$ASIDE_FLAG) {
                  window.$ASIDE_FLAG = true;
                  document.addEventListener('click', function (event) {
                    var link = event.target && event.target.closest ? event.target.closest('aside a') : null;
                    if (!link) return;
                    var toggle = document.querySelector('.aside-buttons.active > button');
                    if (toggle) setTimeout(function () { toggle.click(); }, 0);
                  }, true);
                }
                if (!window.__bcaScrollMemory) {
                  window.__bcaScrollMemory = true;
                  var motionStyle = document.getElementById('bca-tab-motion');
                  if (!motionStyle) {
                    motionStyle = document.createElement('style');
                    motionStyle.id = 'bca-tab-motion';
                    (document.head || document.documentElement).appendChild(motionStyle);
                  }
                  motionStyle.textContent =
                    // Slide only, never fade the whole page through 25% opacity (that read as a
                    // pale loading skeleton after every tab switch). Deliberately avoid the View
                    // Transitions API here: rapid swipes abort overlapping transitions
                    // ("Transition was skipped"), and its snapshot can capture the new bottom
                    // tab before React has rendered the matching dashboard content, leaving
                    // the tab bar and page visibly out of sync.
                    '@keyframes bcaTabInForward{from{transform:translate3d(18px,0,0)}to{transform:none}}' +
                    '@keyframes bcaTabInBack{from{transform:translate3d(-18px,0,0)}to{transform:none}}' +
                    '#favaDashboardsApp>div.bca-tab-enter-forward{animation:bcaTabInForward 160ms cubic-bezier(.22,.82,.26,1) both}' +
                    '#favaDashboardsApp>div.bca-tab-enter-back{animation:bcaTabInBack 160ms cubic-bezier(.22,.82,.26,1) both}' +
                    '@media (prefers-reduced-motion: reduce){#favaDashboardsApp>div.bca-tab-enter-forward,#favaDashboardsApp>div.bca-tab-enter-back{animation:none!important}}';
                  window.__bcaDashboardKey = function (href) {
                    try {
                      var u = new URL(href || location.href, location.href);
                      var d = u.searchParams.get('dashboard');
                      if (d) return 'dashboard:' + d;
                      return u.pathname;
                    } catch (ignored) {
                      return location.pathname + location.search;
                    }
                  };
                  window.__bcaScrollPositions = {};
                  window.__bcaScrollRestore = null;
                  window.__bcaInternalPop = false;
                  window.__bcaRouteKey = window.__bcaDashboardKey(location.href);
                  window.__bcaRememberScroll = function (href) {
                    try {
                      var key = window.__bcaDashboardKey(href || location.href);
                      var y = window.scrollY || (document.documentElement ? document.documentElement.scrollTop : 0) || 0;
                      window.__bcaScrollPositions[key] = Math.max(0, Math.round(y));
                    } catch (ignored) {}
                  };
                  window.__bcaRestoreScroll = function (href) {
                    if (window.__bcaScrollRestore) {
                      try { window.__bcaScrollRestore(); } catch (ignored) {}
                    }
                    var key = window.__bcaDashboardKey(href || location.href);
                    var target = window.__bcaScrollPositions[key] || 0;
                    var started = Date.now();
                    var duration = target > 0 ? 2500 : 150;
                    var done = false;
                    var raf = 0;
                    function cleanup() {
                      document.removeEventListener('touchstart', cancel, true);
                      document.removeEventListener('wheel', cancel, true);
                      document.removeEventListener('keydown', cancel, true);
                    }
                    function stop() {
                      if (done) return;
                      done = true;
                      if (raf && typeof cancelAnimationFrame === 'function') cancelAnimationFrame(raf);
                      cleanup();
                      window.__bcaScrollRestore = null;
                    }
                    function cancel() { stop(); }
                    window.__bcaScrollRestore = cancel;
                    document.addEventListener('touchstart', cancel, {capture: true, passive: true});
                    document.addEventListener('wheel', cancel, {capture: true, passive: true});
                    document.addEventListener('keydown', cancel, {capture: true, passive: true});
                    function step() {
                      if (done) return;
                      var scroller = document.scrollingElement || document.documentElement || document.body;
                      var y = window.scrollY || (scroller ? scroller.scrollTop : 0) || 0;
                      if (target <= 0) {
                        if (y !== 0) window.scrollTo(0, 0);
                      } else {
                        var max = Math.max(0, (scroller ? scroller.scrollHeight : 0) - window.innerHeight);
                        var want = Math.min(target, max);
                        if (Math.abs(y - want) > 1) window.scrollTo(0, want);
                        if (want >= target && Math.abs(y - target) <= 1) { stop(); return; }
                      }
                      if (Date.now() - started >= duration) { stop(); return; }
                      if (typeof requestAnimationFrame === 'function') raf = requestAnimationFrame(step);
                      else setTimeout(step, 50);
                    }
                    if (typeof requestAnimationFrame === 'function') raf = requestAnimationFrame(step);
                    else step();
                  };
                  function tabDirection(fromHref, toHref) {
                    try {
                      var urls = window.__bcaTabUrls || [];
                      var fromId = '', toId = '';
                      try { fromId = new URL(fromHref || location.href, location.href).searchParams.get('dashboard') || ''; } catch (ignored) {}
                      try { toId = new URL(toHref || location.href, location.href).searchParams.get('dashboard') || ''; } catch (ignored) {}
                      var a = -1, b = -1;
                      for (var i = 0; i < urls.length; i++) {
                        var id = '';
                        try { id = new URL(urls[i], location.href).searchParams.get('dashboard') || ''; } catch (ignored) {}
                        if (id && id === fromId) a = i;
                        if (id && id === toId) b = i;
                      }
                      if (a >= 0 && b >= 0 && a !== b) return b > a ? 1 : -1;
                    } catch (ignored) {}
                    return 0;
                  }
                  window.__bcaTabDirection = tabDirection;
                  window.__bcaAnimateTabEnter = function (fromHref, toHref, direction) {
                    try {
                      if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
                      var dir = direction || tabDirection(fromHref, toHref);
                      if (!dir) return;
                      function apply() {
                        var app = document.getElementById('favaDashboardsApp');
                        var root = app ? app.firstElementChild : null;
                        if (!root) {
                          if (typeof requestAnimationFrame === 'function') requestAnimationFrame(apply);
                          return;
                        }
                        root.classList.remove('bca-tab-enter-forward', 'bca-tab-enter-back');
                        void root.offsetWidth;
                        var cls = dir > 0 ? 'bca-tab-enter-forward' : 'bca-tab-enter-back';
                        root.classList.add(cls);
                        setTimeout(function () { root.classList.remove(cls); }, 220);
                      }
                      if (typeof requestAnimationFrame === 'function') requestAnimationFrame(function () { requestAnimationFrame(apply); });
                      else apply();
                    } catch (ignored) {}
                  };
                  var nativePushState = history.pushState;
                  var nativeReplaceState = history.replaceState;
                  window.__bcaNavigateInPage = function (target, direction) {
                    try {
                      if (!target) return false;
                      if (location.href === target) return true;
                      var from = location.href;
                      var dir = direction || tabDirection(from, target);
                      window.__bcaRememberScroll(from);
                      nativePushState.call(history, history.state, '', target);
                      var event;
                      try {
                        event = new PopStateEvent('popstate');
                      } catch (ignored) {
                        event = document.createEvent('Event');
                        event.initEvent('popstate', true, true);
                      }
                      window.__bcaInternalPop = true;
                      try { window.dispatchEvent(event); } finally { window.__bcaInternalPop = false; }
                      window.__bcaRouteKey = window.__bcaDashboardKey(target);
                      window.__bcaRestoreScroll(target);
                      window.__bcaAnimateTabEnter(from, target, dir);
                      return true;
                    } catch (ignored) {
                      return false;
                    }
                  };
                  function routeChanged(from, to) {
                    if (window.__bcaDashboardKey(from) === window.__bcaDashboardKey(to)) return;
                    window.__bcaRouteKey = window.__bcaDashboardKey(to);
                    window.__bcaRestoreScroll(to);
                    window.__bcaAnimateTabEnter(from, to, 0);
                  }
                  history.pushState = function () {
                    var from = location.href;
                    window.__bcaRememberScroll(from);
                    var result = nativePushState.apply(history, arguments);
                    routeChanged(from, location.href);
                    return result;
                  };
                  history.replaceState = function () {
                    var from = location.href;
                    var result = nativeReplaceState.apply(history, arguments);
                    routeChanged(from, location.href);
                    return result;
                  };
                  window.addEventListener('popstate', function () {
                    if (window.__bcaInternalPop) return;
                    var from = window.__bcaRouteKey || '';
                    var to = location.href;
                    window.__bcaRouteKey = window.__bcaDashboardKey(to);
                    window.__bcaRestoreScroll(to);
                    window.__bcaAnimateTabEnter(from, to, 0);
                  });
                  var scrollSavePending = false;
                  window.addEventListener('scroll', function () {
                    if (window.__bcaScrollRestore || scrollSavePending) return;
                    scrollSavePending = true;
                    var save = function () {
                      scrollSavePending = false;
                      if (!window.__bcaScrollRestore) window.__bcaRememberScroll(location.href);
                    };
                    if (typeof requestAnimationFrame === 'function') requestAnimationFrame(save);
                    else setTimeout(save, 50);
                  }, {passive: true});
                }
              } catch (ignored) {}
            })();
        """.trimIndent()
    }

    const val STYLE_ID = "bca-theme"

    /** Set once per page, so the sidebar listener is added once however often the theme runs. */
    private const val ASIDE_FLAG = "__bcaAsideCloses"

    /** Set once per page; the filter panel's overlay and listeners survive theme re-runs. */
    private const val FILTERS_FLAG = "__bcaFilters"

    /**
     * Whether Fava is working on a page right now: its header mark carries `loading` while a
     * report is being fetched (Fava's `HeaderIcon`). Read by the app with `evaluateJavascript`,
     * whose result comes back to the app's own callback -- the page is handed nothing.
     *
     * Fava's own loading state only covers what Fava waits for. An extension page swaps in its
     * template first and then lets JavaScript build its contents; for fava-dashboards that is a
     * 6 MB module plus a large dashboard config parsed on the page's main thread, which on a phone
     * can be a minute of work after Fava says it is done. Until that root has rendered something
     * (or while the generic extension article is still empty) the page is still working, so the
     * native progress sign stays up rather than vanishing into a blank page.
     */
    const val BUSY_PROBE =
        "(function(){try{" +
            "var s=document.querySelector('header svg');" +
            "if(s&&s.classList.contains('loading'))return true;" +
            "var app=document.getElementById('favaDashboardsApp');" +
            "if(app&&(app.children.length===0||!app.innerText.trim()))return true;" +
            "if(location.pathname.indexOf('/extension/')!==-1){" +
            "var a=document.querySelector('article');" +
            "if(a&&!a.innerText.trim())return true;}" +
            "return false;}catch(e){return false;}})()"

    /**
     * Clicks Fava's own sidebar toggle, the button its header hides on Reports.
     *
     * Fava's `AsideWithButton` keeps the open state in the component and toggles both the
     * drawer and its overlay from that button's click handler, so a programmatic click is the
     * same action the button itself took -- no bridge, no page-side API, and it also closes
     * the drawer when it is already open. Runs through `evaluateJavascript` only.
     */
    const val TOGGLE_SIDEBAR =
        "(function(){try{" +
            "var button=document.querySelector('.aside-buttons > button');" +
            "if(!button)return false;" +
            "button.click();return true;}catch(e){return false;}})()"

    /** Opens or closes the half-screen filter panel built by [script]. */
    const val TOGGLE_FILTERS =
        "(function(){try{" +
            "return window.__bcaToggleFilters?window.__bcaToggleFilters():false;" +
            "}catch(e){return false;}})()"

    /** Closes the filter panel if it is open; used when leaving the Reports tab. */
    const val CLOSE_FILTERS =
        "(function(){try{" +
            "return window.__bcaCloseFilters?window.__bcaCloseFilters():false;" +
            "}catch(e){return false;}})()"

    /**
     * Opens Fava's own "Add transaction" view, the same one its + button used to open.
     *
     * Fava's `.aside-buttons` links are hidden by this theme but remain live in the DOM;
     * clicking the `#add-transaction` link is exactly what the Fava + button does. Falls back
     * to setting the hash if Fava ever removes the link. Runs through `evaluateJavascript`
     * only -- no bridge.
     */
    const val OPEN_ADD_TRANSACTION =
        "(function(){try{" +
            "if(window.__bcaCloseFilters)window.__bcaCloseFilters();" +
            "var link=document.querySelector('.aside-buttons a[href=\"#add-transaction\"]');" +
            "if(link){link.click();return true;}" +
            "location.hash='add-transaction';return true;" +
            "}catch(e){return false;}})()"

    /**
     * Switches between dashboards of the already-loaded fava-dashboards extension without
     * reloading the document.
     *
     * FavaDashboards is a single-page app (TanStack Router); changing its `dashboard` query
     * through `history.pushState` plus a `popstate` event lets its router show another
     * dashboard while keeping the already-parsed config in memory. A full `loadUrl` would
     * send the WebView back through the multi-megabyte bundle and its runtime TypeScript
     * compilation on every tab switch.
     */
    fun navigateInPage(targetUrl: String): String = """
        (function () {
          try {
            var target = ${targetUrl.jsString()};
            if (location.href === target) return true;
            if (window.__bcaNavigateInPage) return window.__bcaNavigateInPage(target, 0);
            history.pushState(history.state, '', target);
            var event;
            try {
              event = new PopStateEvent('popstate');
            } catch (ignored) {
              event = document.createEvent('Event');
              event.initEvent('popstate', true, true);
            }
            window.dispatchEvent(event);
            return true;
          } catch (ignored) {
            return false;
          }
        })()
    """.trimIndent()

    /**
     * Installs the horizontal swipe gesture between the custom dashboard tabs.
     *
     * The WebView only receives the ordered tab URLs; the gesture stays inside the page and
     * switches through the same in-page router as a tap. Inputs, tables and horizontally
     * scrollable strips keep their own gesture, and a vertical drag never switches tabs.
     */
    fun tabSwipeScript(urls: List<String>): String {
        val list = urls.joinToString(",") { it.jsString() }
        return """
            (function () {
              try {
                window.__bcaTabUrls = [$list];
                if (window.__bcaTabSwipeCleanup) {
                  try { window.__bcaTabSwipeCleanup(); } catch (ignored) {}
                }
                var tabs = window.__bcaTabUrls;
                var SLOP = 6;
                var startX = 0, startY = 0, startTime = 0, tracking = false, locked = false;
                var dragStartX = 0, dragRoot = null, dragOffset = 0, dragIndex = -1;
                var settleTimer = 0, navTimer = 0;
                var moveSamples = [];
                var savedTransform = '', savedTransition = '', savedWillChange = '', savedUserSelect = '';
                function motionAllowed() {
                  try {
                    return !(window.matchMedia &&
                      window.matchMedia('(prefers-reduced-motion: reduce)').matches);
                  } catch (ignored) { return true; }
                }
                function dashboardOf(href) {
                  try { return new URL(href, location.href).searchParams.get('dashboard') || ''; }
                  catch (ignored) { return ''; }
                }
                function currentIndex() {
                  var current = dashboardOf(location.href);
                  if (!current) return -1;
                  for (var i = 0; i < tabs.length; i++) {
                    if (dashboardOf(tabs[i]) === current) return i;
                  }
                  return -1;
                }
                function dashboardRoot() {
                  var app = document.getElementById('favaDashboardsApp');
                  return app ? app.firstElementChild : null;
                }
                function blockedTarget(node) {
                  if (!node || !node.closest) return false;
                  return !!node.closest('input,textarea,select,[contenteditable="true"],[data-bca-no-swipe],.fd-investment-tabs,.fd-expense-tabs,.MuiTabs-root,[role="tablist"]');
                }
                function inHorizontalScroller(node) {
                  var n = node;
                  while (n && n.nodeType === 1 && n !== document.documentElement) {
                    if (blockedTarget(n)) return true;
                    try {
                      var style = getComputedStyle(n);
                      if ((style.overflowX === 'auto' || style.overflowX === 'scroll') && n.scrollWidth > n.clientWidth + 2) return true;
                    } catch (ignored) {}
                    n = n.parentElement;
                  }
                  return false;
                }
                function targetFor(dx) {
                  var index = dragIndex >= 0 ? dragIndex : currentIndex();
                  if (index < 0) return -1;
                  var next = dx < 0 ? index + 1 : index - 1;
                  return next >= 0 && next < tabs.length ? next : -1;
                }
                function cancelTimers() {
                  if (settleTimer) { clearTimeout(settleTimer); settleTimer = 0; }
                  if (navTimer) { clearTimeout(navTimer); navTimer = 0; }
                }
                function clearRootStyle() {
                  if (dragRoot) {
                    try {
                      dragRoot.style.transform = savedTransform;
                      dragRoot.style.transition = savedTransition;
                      dragRoot.style.willChange = savedWillChange;
                      dragRoot.style.webkitUserSelect = savedUserSelect;
                      dragRoot.style.userSelect = savedUserSelect;
                    } catch (ignored) {}
                  }
                  dragRoot = null;
                  dragOffset = 0;
                  dragIndex = -1;
                }
                function beginDrag() {
                  cancelTimers();
                  dragRoot = dashboardRoot();
                  dragOffset = 0;
                  dragIndex = currentIndex();
                  if (!dragRoot) return;
                  savedTransform = dragRoot.style.transform || '';
                  savedTransition = dragRoot.style.transition || '';
                  savedWillChange = dragRoot.style.willChange || '';
                  savedUserSelect = dragRoot.style.userSelect || '';
                  if (dragRoot.classList) {
                    dragRoot.classList.remove('bca-tab-enter-forward', 'bca-tab-enter-back');
                  }
                  dragRoot.style.transition = 'none';
                  dragRoot.style.willChange = 'transform';
                  dragRoot.style.userSelect = 'none';
                  dragRoot.style.webkitUserSelect = 'none';
                }
                function setOffset(dx) {
                  if (!dragRoot) return;
                  var width = document.documentElement.clientWidth || window.innerWidth || 390;
                  var max = Math.max(120, width * 0.78);
                  var sign = dx < 0 ? -1 : 1;
                  var magnitude = Math.abs(dx);
                  var target = targetFor(dx);
                  if (target < 0) magnitude *= 0.22;
                  if (magnitude > max) magnitude = max + (magnitude - max) * 0.16;
                  dragOffset = sign * magnitude;
                  dragRoot.style.transform = 'translate3d(' + dragOffset.toFixed(1) + 'px,0,0)';
                }
                function settleBack() {
                  var el = dragRoot;
                  if (!el) return;
                  if (!motionAllowed() || Math.abs(dragOffset) < 1) {
                    clearRootStyle();
                    return;
                  }
                  el.style.transition = 'transform 200ms cubic-bezier(.22,.82,.26,1)';
                  el.style.transform = 'translate3d(0,0,0)';
                  settleTimer = setTimeout(function () {
                    settleTimer = 0;
                    clearRootStyle();
                  }, 220);
                }
                function navigateTo(next, dir, dx, dy, velocity) {
                  var target = tabs[next];
                  try {
                    console.log('BeanbookTiming ' + JSON.stringify({
                      kind: 'tab-swipe', action: 'navigate', index: next, dir: dir,
                      dx: Math.round(dx), dy: Math.round(dy),
                      v: velocity ? Math.round(velocity * 1000) / 1000 : 0
                    }));
                  } catch (ignored) {}
                  var el = dragRoot;
                  var commit = function () {
                    if (el) {
                      try {
                        el.style.transform = savedTransform;
                        el.style.transition = savedTransition;
                        el.style.willChange = savedWillChange;
                        el.style.userSelect = savedUserSelect;
                        el.style.webkitUserSelect = savedUserSelect;
                      } catch (ignored) {}
                    }
                    var ok = false;
                    if (window.__bcaNavigateInPage) {
                      ok = !!window.__bcaNavigateInPage(target, dir);
                    }
                    if (!ok) { dragOffset = 0; settleBack(); return; }
                    dragRoot = null;
                    dragOffset = 0;
                    dragIndex = -1;
                  };
                  if (el && motionAllowed()) {
                    var width = document.documentElement.clientWidth || window.innerWidth || 390;
                    var exit = Math.min(width * 0.28, 96 + Math.abs(dx) * 0.2);
                    var exitX = dir > 0 ? -exit : exit;
                    el.style.transition = 'transform 90ms cubic-bezier(.2,.7,.2,1)';
                    el.style.transform = 'translate3d(' + exitX.toFixed(1) + 'px,0,0)';
                    navTimer = setTimeout(function () {
                      navTimer = 0;
                      commit();
                    }, 85);
                  } else {
                    commit();
                  }
                }
                function onStart(e) {
                  if (!e.touches || e.touches.length !== 1) { tracking = false; locked = false; return; }
                  var t = e.touches[0];
                  if (blockedTarget(e.target) || inHorizontalScroller(e.target)) { tracking = false; locked = false; return; }
                  if (navTimer) {
                    clearTimeout(navTimer); navTimer = 0;
                    if (dragRoot) clearRootStyle();
                  }
                  if (settleTimer) {
                    clearTimeout(settleTimer); settleTimer = 0;
                    clearRootStyle();
                  }
                  startX = t.clientX;
                  startY = t.clientY;
                  startTime = Date.now();
                  tracking = true;
                  locked = false;
                  dragRoot = null;
                  dragOffset = 0;
                  dragIndex = -1;
                  moveSamples = [{ x: t.clientX, t: startTime }];
                }
                function rememberSample(x, time) {
                  moveSamples.push({ x: x, t: time });
                  while (moveSamples.length > 2 && time - moveSamples[0].t > 120) moveSamples.shift();
                }
                function recentVelocity(endX, endTime) {
                  if (moveSamples.length === 0) return 0;
                  var first = moveSamples[0];
                  var last = moveSamples[moveSamples.length - 1];
                  if (endTime - last.t > 90) return 0;
                  var dt = endTime - first.t;
                  if (dt <= 0) return 0;
                  return (endX - first.x) / dt;
                }
                function onMove(e) {
                  if (!tracking || !e.touches || e.touches.length !== 1) return;
                  var t = e.touches[0], rawDx = t.clientX - startX, rawDy = t.clientY - startY;
                  var now = Date.now();
                  if (!locked) {
                    if (Math.abs(rawDx) < SLOP && Math.abs(rawDy) < SLOP) return;
                    if (Math.abs(rawDy) > Math.abs(rawDx)) { tracking = false; return; }
                    if (inHorizontalScroller(e.target)) { tracking = false; return; }
                    locked = true;
                    // Remove only the dead-zone slop, never discard the motion that crossed it:
                    // a fast flick whose first move already travelled 30px must still follow the
                    // finger and still count as a swipe when it lifts immediately.
                    dragStartX = startX + (rawDx < 0 ? -SLOP : SLOP);
                    startTime = now;
                    beginDrag();
                  }
                  if (e.cancelable) e.preventDefault();
                  rememberSample(t.clientX, now);
                  setOffset(t.clientX - dragStartX);
                }
                function onEnd(e) {
                  if (!tracking) return;
                  var t = e.changedTouches && e.changedTouches[0];
                  if (!t) { tracking = false; locked = false; settleBack(); return; }
                  var now = Date.now();
                  var rawDx = t.clientX - startX, rawDy = t.clientY - startY;
                  tracking = false;
                  if (!locked) return;
                  locked = false;
                  if (Math.abs(rawDy) > Math.abs(rawDx) * 1.2) { settleBack(); return; }
                  var dx = dragOffset;
                  var v = Math.abs(recentVelocity(t.clientX, now));
                  var next = targetFor(dx);
                  var farEnough = Math.abs(dx) >= 44 || (Math.abs(dx) >= 20 && v >= 0.32);
                  if (next < 0 || !farEnough) { settleBack(); return; }
                  navigateTo(next, dx < 0 ? 1 : -1, rawDx, rawDy, v);
                }
                function onCancel() {
                  tracking = false;
                  locked = false;
                  settleBack();
                }
                document.addEventListener('touchstart', onStart, {capture: true, passive: true});
                document.addEventListener('touchmove', onMove, {capture: true, passive: false});
                document.addEventListener('touchend', onEnd, {capture: true, passive: true});
                document.addEventListener('touchcancel', onCancel, {capture: true, passive: true});
                window.__bcaTabSwipeCleanup = function () {
                  cancelTimers();
                  clearRootStyle();
                  document.removeEventListener('touchstart', onStart, true);
                  document.removeEventListener('touchmove', onMove, true);
                  document.removeEventListener('touchend', onEnd, true);
                  document.removeEventListener('touchcancel', onCancel, true);
                };
                return true;
              } catch (ignored) {
                return false;
              }
            })()
        """.trimIndent()
    }

    private fun StringBuilder.variable(name: String, colour: Color) {
        append("--").append(name).append(':').append(colour.css()).append(';')
    }

    /** `#rrggbb`, dropping alpha: CSS custom properties here are opaque colours. */
    private fun Color.css(): String = "#%06x".format(toArgb() and 0xFFFFFF)

    /** A JavaScript string literal for trusted app-generated CSS or a localized label. */
    private fun String.jsString(): String =
        "'" + replace("\\", "\\\\").replace("'", "\\'").replace("\n", "") + "'"
}
