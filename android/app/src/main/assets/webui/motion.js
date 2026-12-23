/* MiniMotion — 本地轻量动画工具（无外部依赖、无 CDN）
 * 提供错峰入场与数字滚动；写在本项目内，随 WebUI 静态资源一起分发。 */
(function (global) {
  'use strict';

  function stagger(items, step) {
    if (!items || !items.length) return;
    var list = Array.isArray(items) ? items : Array.prototype.slice.call(items);
    list.forEach(function (el, i) {
      el.style.setProperty('--motion-delay', (i * (step == null ? 55 : step)) + 'ms');
      el.classList.add('motion-in');
    });
  }

  function countUp(el, target, duration) {
    if (!el) return;
    var end = Number(target) || 0;
    var start = 0;
    var dur = duration == null ? 620 : duration;
    var t0 = null;
    function frame(ts) {
      if (t0 === null) t0 = ts;
      var p = Math.min(1, (ts - t0) / dur);
      var eased = 1 - Math.pow(1 - p, 3);
      el.textContent = Math.round(start + (end - start) * eased);
      if (p < 1) requestAnimationFrame(frame);
    }
    el.textContent = '0';
    requestAnimationFrame(frame);
  }

  function bar(el, percent) {
    if (!el) return;
    var p = Math.max(0, Math.min(100, Number(percent) || 0));
    requestAnimationFrame(function () {
      requestAnimationFrame(function () { el.style.width = p + '%'; });
    });
  }

  global.MiniMotion = { stagger: stagger, countUp: countUp, bar: bar };
})(window);
