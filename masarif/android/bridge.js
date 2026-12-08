// Connects the web page to Android features that a WebView does not provide.
(function () {
  if (!window.Android) return;

  window.print = function () { Android.printPage(); };

  var nativeClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    var name = this.getAttribute('download');
    if (!name || !/^(blob|data):/.test(this.href)) return nativeClick.call(this);
    fetch(this.href).then(function (r) { return r.blob(); }).then(function (blob) {
      var reader = new FileReader();
      reader.onload = function () {
        Android.saveFile(name, blob.type || 'application/octet-stream', String(reader.result).split(',')[1]);
      };
      reader.readAsDataURL(blob);
    });
  };

  var waiting = [];
  function AppNotification(title, opts) { Android.notify(title, (opts && opts.body) || ''); }
  Object.defineProperty(AppNotification, 'permission', { get: function () { return Android.notificationPermission(); } });
  AppNotification.requestPermission = function () {
    return new Promise(function (resolve) { waiting.push(resolve); Android.requestNotificationPermission(); });
  };
  window.__notifResult = function () {
    waiting.splice(0).forEach(function (resolve) { resolve(Android.notificationPermission()); });
  };
  window.Notification = AppNotification;

  // Phone back button: close the top window first, then leave the treasury screen.
  window.__back = function () {
    var lock = document.getElementById('pinLockScreen');
    if (!lock.classList.contains('hidden')) return false;
    var open = Array.prototype.slice.call(document.querySelectorAll('.modal-backdrop.open'));
    if (open.length) {
      open.sort(function (a, b) { return (+getComputedStyle(a).zIndex) - (+getComputedStyle(b).zIndex); });
      open[open.length - 1].classList.remove('open');
      return true;
    }
    if (!document.getElementById('treasuryScreen').classList.contains('hidden')) {
      document.getElementById('btnBackFromTreasury').click();
      return true;
    }
    return false;
  };
})();
