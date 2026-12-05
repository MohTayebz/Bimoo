/* حجز نقاط الرقمنة — جسر تطبيق Android: ميكروفون/تعرف على الكلام، نطق، حفظ الملفات، طباعة PDF */
(function () {
  var N = window.NoqatiNative;
  if (!N) return;
  window.__NOQATI_APP__ = true;
  var listeners = {}, seq = 0;
  window.NoqatiBridge = {
    emit: function (id, type, data) {
      var l = listeners[id];
      if (l) { try { l(type, data); } catch (e) { console.error(e); } }
    }
  };

  // ---------- التعرف على الكلام ----------
  function NativeSR() {
    this.lang = "ar-DZ"; this.interimResults = true; this.maxAlternatives = 5;
    this.continuous = false; this.processLocally = false; this._id = null;
  }
  function makeEvent(arr, isFinal) {
    var res = arr.map(function (t) { return { transcript: t, confidence: 0.9 }; });
    res.isFinal = isFinal;
    return { resultIndex: 0, results: [res] };
  }
  NativeSR.prototype.start = function () {
    var me = this, id = "sr" + (++seq), ended = false;
    me._id = id;
    listeners[id] = function (type, data) {
      if (type === "start") { me.onstart && me.onstart({}); me.onaudiostart && me.onaudiostart({}); }
      else if (type === "speechstart") { me.onspeechstart && me.onspeechstart({}); }
      else if (type === "partial") { if (me.interimResults && data && data.length) me.onresult && me.onresult(makeEvent(data, false)); }
      else if (type === "final") { if (data && data.length) me.onresult && me.onresult(makeEvent(data, true)); }
      else if (type === "error") { me.onerror && me.onerror({ error: data }); }
      else if (type === "end") {
        if (ended) return;
        ended = true; delete listeners[id];
        me.onend && me.onend({});
      }
    };
    if (N.speechStart2) N.speechStart2(id, me.lang || "ar-DZ", me.engine || "offline", !!me.processLocally);
    else N.speechStart(id, me.lang || "ar-DZ", !!me.processLocally);
  };
  NativeSR.prototype.stop = function () { N.speechStop(); };
  NativeSR.prototype.abort = function () {
    var id = this._id;
    N.speechCancel();
    setTimeout(function () { window.NoqatiBridge.emit(id, "end", null); }, 0);
  };
  window.SpeechRecognition = NativeSR;
  window.webkitSpeechRecognition = NativeSR;

  // ---------- النطق ----------
  function Utterance(text) {
    this.text = text || ""; this.lang = "ar-SA"; this.rate = 1; this.pitch = 1; this.volume = 1; this.voice = null;
  }
  var synth = {
    speaking: false, pending: false, paused: false, onvoiceschanged: null,
    getVoices: function () {
      try {
        var i = JSON.parse(N.ttsInfo());
        if (i.ready) return [{ name: i.arabic ? "صوت Android العربي" : "صوت Android", lang: i.arabic ? "ar-SA" : "ar", localService: true, "default": true, voiceURI: "android" }];
      } catch (e) {}
      return [];
    },
    speak: function (u) {
      var me = this;
      if (!u || !String(u.text || "").trim() || u.volume === 0) { setTimeout(function () { u && u.onend && u.onend({}); }, 0); return; }
      var id = "tts" + (++seq);
      me.speaking = true;
      listeners[id] = function (type) {
        if (type === "start") { u.onstart && u.onstart({}); return; }
        delete listeners[id];
        me.speaking = false;
        if (type === "error") u.onerror && u.onerror({ error: "synthesis-failed" });
        u.onend && u.onend({});
      };
      N.ttsSpeak(id, String(u.text), (u.voice && u.voice.lang && u.voice.lang !== "ar") ? u.voice.lang : (u.lang || "ar-SA"), Number(u.rate) || 1);
    },
    cancel: function () {
      N.ttsStop();
      this.speaking = false;
      Object.keys(listeners).forEach(function (k) { if (k.indexOf("tts") === 0 && k !== "tts-voices") window.NoqatiBridge.emit(k, "end", null); });
    },
    pause: function () {}, resume: function () {}
  };
  listeners["tts-voices"] = function () { if (typeof synth.onvoiceschanged === "function") synth.onvoiceschanged({}); };
  try { Object.defineProperty(window, "speechSynthesis", { value: synth, configurable: true, writable: true }); } catch (e) { window.speechSynthesis = synth; }
  window.SpeechSynthesisUtterance = Utterance;

  // ---------- حفظ الملفات (Excel / JSON) ----------
  function blobToBase64(blob, cb) {
    var r = new FileReader();
    r.onload = function () { cb(String(r.result).split(",")[1] || ""); };
    r.readAsDataURL(blob);
  }
  var origClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    var a = this;
    if (a.download && /^(blob:|data:)/.test(a.href)) {
      var name = a.download;
      fetch(a.href).then(function (r) { return r.blob(); }).then(function (b) {
        blobToBase64(b, function (s) { N.saveFile(name, b.type || "application/octet-stream", s); });
      }).catch(function (e) { N.toast("تعذر حفظ الملف"); });
      return;
    }
    return origClick.apply(this, arguments);
  };

  // ---------- PDF: صفحة الطباعة ← طباعة Android (حفظ بتنسيق PDF) ----------
  var origOpen = window.open;
  window.open = function (url) {
    if (url && /^blob:/.test(String(url))) {
      fetch(url).then(function (r) { return r.blob(); }).then(function (b) {
        if (/html/.test(b.type)) b.text().then(function (t) { N.printHtml(t, "حجز نقاط الرقمنة - كشف النقاط"); });
        else blobToBase64(b, function (s) { N.saveFile("noqati_file", b.type, s); });
      });
      return { close: function () {}, focus: function () {}, closed: false };
    }
    return origOpen ? origOpen.apply(window, arguments) : null;
  };

  // لا حاجة لـ Service Worker داخل التطبيق
  try { if (navigator.serviceWorker) navigator.serviceWorker.register = function () { return Promise.reject(new Error("app")); }; } catch (e) {}
})();
