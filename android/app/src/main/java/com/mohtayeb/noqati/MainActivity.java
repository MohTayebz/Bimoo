package com.mohtayeb.noqati;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.webkit.WebViewAssetLoader;

import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONArray;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.SpeechService;
import org.vosk.android.StorageService;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;

/**
 * حجز نقاط الرقمنة — غلاف Android للأداة: WebView + ميكروفون + تعرف على الكلام + نطق + ملفات + طباعة PDF.
 */
public class MainActivity extends Activity {
    private static final String START_URL = "https://appassets.androidplatform.net/assets/index.html";
    private static final int REQ_FILE = 1001;
    private static final int REQ_AUDIO = 1002;
    private static final int REQ_CAMERA = 1003;
    private static final int REQ_NOTIFY = 1004;

    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ValueCallback<Uri[]> fileCallback;
    private Uri cameraUri;
    private PermissionRequest pendingWebPermission;

    private SpeechRecognizer recognizer;
    private String speechId = null;

    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean ttsArabic = false;

    private WebView printView;
    private boolean activityPaused = false;

    // التعرف المدمج بدون إنترنت (Vosk + نموذج عربي داخل التطبيق)
    private Model voskModel;
    private String voskState = "loading";
    private SpeechService voskService;
    private String voskId = null;
    private static final String GRAMMAR_WORDS =
        "صفر واحد واحدة وحدة اثنين اثنان زوج جوج ثلاثة ثلاث تلاتة تلاثة أربعة اربعة اربع ربعة خمسة خمس ستة ست سبعة سبع ثمانية ثمنية تمنية ثمان تسعة تسع عشرة عشر "
      + "عشرين خمسين سبعين خمسة وعشرين و ونص نص نصف النص ربع وربع الربع ثلاث ارباع أرباع الا إلا غير فاصلة فاصل "
      + "التالي تالي تجاوز السابق رجوع ارجع اعد أعد عاود كرر غائب غايب امسح احذف صحح خطأ غلط توقف قف وقف خلاص انتهى كلها الكل "
      + "zero un une deux trois quatre cinq six sept huit neuf dix et demi virgule suivant";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 21) getWindow().setStatusBarColor(0xFF1E4B8F);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setTextZoom(100);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("appassets.androidplatform.net".equals(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                ui.post(() -> {
                    if (hasPerm(Manifest.permission.RECORD_AUDIO)) {
                        request.grant(request.getResources());
                    } else {
                        pendingWebPermission = request;
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback, FileChooserParams params) {
                return openFileChooser(callback, params);
            }
        });

        web.addJavascriptInterface(new Bridge(), "NoqatiNative");

        tts = new TextToSpeech(this, status -> {
            ttsReady = status == TextToSpeech.SUCCESS;
            if (ttsReady) {
                try {
                    int r = tts.isLanguageAvailable(new Locale("ar"));
                    ttsArabic = r >= TextToSpeech.LANG_AVAILABLE;
                } catch (Exception e) { ttsArabic = false; }
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { emit(id, "start", "null"); }
                    @Override public void onDone(String id) { emit(id, "end", "null"); }
                    @Override public void onError(String id) { emit(id, "error", "null"); }
                    @Override public void onStop(String id, boolean interrupted) { emit(id, "end", "null"); }
                });
                emit("tts-voices", "voices", "null");
            }
        });

        // الأذونات في طلب واحد: Android يتجاهل طلباً ثانياً أثناء عرض الأول
        boolean needNotify = Build.VERSION.SDK_INT >= 33 && !hasPerm(Manifest.permission.POST_NOTIFICATIONS);
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            requestPermissions(needNotify
                    ? new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}
                    : new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
        } else if (needNotify) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }

        // إشعارات التحديث: كل الهواتف تشترك في الموضوع noqati
        FirebaseMessaging.getInstance().subscribeToTopic("noqati");

        initVosk();

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(START_URL);
    }

    // ------------------------------------------------------------------ أدوات
    private boolean hasPerm(String p) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void emit(final String id, final String type, final String jsonPayload) {
        ui.post(() -> {
            if (web == null) return;
            String js = "window.NoqatiBridge&&NoqatiBridge.emit(" + JSONObject.quote(id) + "," + JSONObject.quote(type) + "," + jsonPayload + ")";
            web.evaluateJavascript(js, null);
        });
    }

    private void toast(final String msg) {
        ui.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show());
    }

    private boolean isOnline() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) { return true; }
    }

    // ------------------------------------------------------------------ اختيار الملفات والكاميرا
    private boolean openFileChooser(ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        fileCallback = callback;
        cameraUri = null;

        boolean imagesOnly = true;
        String[] accept = params.getAcceptTypes();
        if (accept == null || accept.length == 0) imagesOnly = false;
        else for (String a : accept) {
            if (a == null || a.trim().isEmpty() || !a.trim().startsWith("image/")) { imagesOnly = false; break; }
        }

        try {
            if (params.isCaptureEnabled() && imagesOnly) {
                if (!hasPerm(Manifest.permission.CAMERA)) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
                    fileCallback.onReceiveValue(null);
                    fileCallback = null;
                    toast("اسمح للتطبيق باستعمال الكاميرا ثم اضغط «التقاط صورة» مرة أخرى");
                    return true;
                }
                startActivityForResult(cameraIntent(), REQ_FILE);
                return true;
            }

            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType(imagesOnly ? "image/*" : "*/*");
            if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            Intent chooser = Intent.createChooser(pick, "اختر ملفاً");
            if (imagesOnly && hasPerm(Manifest.permission.CAMERA)) {
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cameraIntent()});
            }
            startActivityForResult(chooser, REQ_FILE);
            return true;
        } catch (Exception e) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = null;
            toast("تعذر فتح منتقي الملفات");
            return false;
        }
    }

    private Intent cameraIntent() throws Exception {
        File dir = new File(getCacheDir(), "camera");
        if (!dir.exists()) dir.mkdirs();
        File f = new File(dir, "photo_" + System.currentTimeMillis() + ".jpg");
        cameraUri = FileProvider.getUriForFile(this, "com.mohtayeb.noqati.files", f);
        Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        cam.putExtra(MediaStore.EXTRA_OUTPUT, cameraUri);
        cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return cam;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE || fileCallback == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK) {
            if (data != null && data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                result = new Uri[n];
                for (int i = 0; i < n; i++) result[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data != null && data.getData() != null) {
                result = new Uri[]{data.getData()};
            } else if (cameraUri != null) {
                result = new Uri[]{cameraUri};
            }
        }
        fileCallback.onReceiveValue(result);
        fileCallback = null;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQ_AUDIO && pendingWebPermission != null) {
            if (granted) pendingWebPermission.grant(pendingWebPermission.getResources());
            else pendingWebPermission.deny();
            pendingWebPermission = null;
        }
        if (requestCode == REQ_AUDIO && !granted) toast("بدون إذن الميكروفون لن يعمل الإدخال بالصوت");
    }

    // ------------------------------------------------------------------ النموذج العربي المدمج (بدون إنترنت)
    private void initVosk() {
        try {
            String[] list = getAssets().list("model-ar");
            if (list == null || list.length == 0) { voskState = "none"; return; }
        } catch (Exception e) { voskState = "none"; return; }
        try { LibVosk.setLogLevel(LogLevel.WARNINGS); } catch (Throwable ignored) { }
        voskState = "loading";
        StorageService.unpack(this, "model-ar", "model-ar",
            model -> { voskModel = model; voskState = "ready"; },
            exception -> { voskState = "error:" + exception.getMessage(); });
    }

    private Recognizer makeRecognizer() throws Exception {
        String grammar = new JSONArray().put(GRAMMAR_WORDS).put("[unk]").toString();
        try {
            Recognizer r = new Recognizer(voskModel, 16000.0f, grammar);
            r.setMaxAlternatives(5);
            return r;
        } catch (Throwable t) {
            Recognizer r = new Recognizer(voskModel, 16000.0f);
            r.setMaxAlternatives(5);
            return r;
        }
    }

    private static ArrayList<String> voskTexts(String json, String key) {
        ArrayList<String> out = new ArrayList<>();
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("alternatives")) {
                JSONArray a = o.getJSONArray("alternatives");
                for (int i = 0; i < a.length(); i++) {
                    String t = a.getJSONObject(i).optString("text", "").replace("[unk]", "").trim();
                    if (!t.isEmpty() && !out.contains(t)) out.add(t);
                }
            } else {
                String t = o.optString(key, "").replace("[unk]", "").trim();
                if (!t.isEmpty()) out.add(t);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private void stopVosk() {
        if (voskService != null) {
            try { voskService.stop(); } catch (Throwable ignored) { }
            try { voskService.shutdown(); } catch (Throwable ignored) { }
            voskService = null;
        }
    }

    private void startVosk(final String id) {
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            emit(id, "error", JSONObject.quote("not-allowed"));
            emit(id, "end", "null");
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        stopVosk();
        if (recognizer != null) try { recognizer.cancel(); } catch (Exception ignored) { }
        voskId = id;
        try {
            Recognizer rec = makeRecognizer();
            voskService = new SpeechService(rec, 16000.0f);
            final boolean[] ended = {false};
            final Runnable end = () -> {
                if (ended[0]) return;
                ended[0] = true;
                ui.post(this::stopVosk);
                emit(id, "end", "null");
                if (id.equals(voskId)) voskId = null;
            };
            voskService.startListening(new org.vosk.android.RecognitionListener() {
                boolean speech = false;
                @Override public void onPartialResult(String hyp) {
                    ArrayList<String> t = voskTexts(hyp, "partial");
                    if (t.isEmpty()) return;
                    if (!speech) { speech = true; emit(id, "speechstart", "null"); }
                    emit(id, "partial", new JSONArray(t).toString());
                }
                @Override public void onResult(String hyp) {
                    ArrayList<String> t = voskTexts(hyp, "text");
                    if (t.isEmpty()) return;          // صمت: نواصل الاستماع
                    emit(id, "final", new JSONArray(t).toString());
                    end.run();
                }
                @Override public void onFinalResult(String hyp) {
                    ArrayList<String> t = voskTexts(hyp, "text");
                    if (!t.isEmpty()) emit(id, "final", new JSONArray(t).toString());
                    end.run();
                }
                @Override public void onError(Exception e) {
                    emit(id, "error", JSONObject.quote("audio-capture"));
                    end.run();
                }
                @Override public void onTimeout() {
                    emit(id, "error", JSONObject.quote("no-speech"));
                    end.run();
                }
            }, 9000);
            emit(id, "start", "null");
        } catch (Throwable e) {
            stopVosk();
            emit(id, "error", JSONObject.quote("audio-capture"));
            emit(id, "end", "null");
        }
    }

    private void routeSpeech(String id, String lang, String engine, boolean preferOffline) {
        if (activityPaused) { startSpeech(id, lang, preferOffline); return; }
        boolean voskReady = voskModel != null;
        boolean googleOk = SpeechRecognizer.isRecognitionAvailable(this);
        if ("google".equals(engine) && googleOk) { stopVosk(); startSpeech(id, lang, preferOffline); return; }
        if (voskReady) { startVosk(id); return; }
        if ("loading".equals(voskState) && !"auto".equals(engine) && !"google".equals(engine)) {
            toast("⏳ النموذج العربي يُجهَّز لأول مرة، انتظر قليلاً…");
            final String pid = id;
            ui.postDelayed(() -> { emit(pid, "error", JSONObject.quote("no-speech")); emit(pid, "end", "null"); }, 2500);
            return;
        }
        if (googleOk) { startSpeech(id, lang, preferOffline); return; }
        emit(id, "error", JSONObject.quote("service-not-allowed"));
        emit(id, "end", "null");
    }

    // ------------------------------------------------------------------ التعرف على الكلام (نظام Android)
    private void startSpeech(String id, String lang, boolean preferOffline) {
        if (activityPaused) {
            final String pid = id;
            ui.postDelayed(() -> { emit(pid, "error", JSONObject.quote("aborted")); emit(pid, "end", "null"); }, 1500);
            return;
        }
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) {
            emit(id, "error", JSONObject.quote("not-allowed"));
            emit(id, "end", "null");
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            emit(id, "error", JSONObject.quote("service-not-allowed"));
            emit(id, "end", "null");
            toast("لا توجد خدمة تعرف على الكلام. ثبّت/فعّل تطبيق Google من متجر Play");
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        } else {
            try { recognizer.cancel(); } catch (Exception ignored) { }
        }
        speechId = id;
        final String myId = id;
        recognizer.setRecognitionListener(new RecognitionListener() {
            boolean ended = false;

            private void end() {
                if (ended) return;
                ended = true;
                emit(myId, "end", "null");
                if (myId.equals(speechId)) speechId = null;
            }

            @Override public void onReadyForSpeech(Bundle params) { emit(myId, "start", "null"); }
            @Override public void onBeginningOfSpeech() { emit(myId, "speechstart", "null"); }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onEvent(int eventType, Bundle params) { }

            @Override public void onPartialResults(Bundle b) {
                String json = listJson(b);
                if (json != null) emit(myId, "partial", json);
            }

            @Override public void onResults(Bundle b) {
                String json = listJson(b);
                if (json != null) emit(myId, "final", json);
                end();
            }

            @Override public void onError(int error) {
                emit(myId, "error", JSONObject.quote(errorName(error)));
                end();
            }
        });

        Intent it = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        it.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
        it.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        it.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        it.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        it.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
        // بدون إنترنت: نطلب التعرف داخل الهاتف (يعمل إذا كانت لغة Google محمّلة)
        if (preferOffline || !isOnline()) it.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        try {
            recognizer.startListening(it);
        } catch (Exception e) {
            emit(id, "error", JSONObject.quote("aborted"));
            emit(id, "end", "null");
        }
    }

    private static String listJson(Bundle b) {
        if (b == null) return null;
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null || list.isEmpty()) return null;
        JSONArray arr = new JSONArray();
        for (String t : list) if (t != null) arr.put(t);
        return arr.length() == 0 ? null : arr.toString();
    }

    private static String errorName(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "no-speech";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            case SpeechRecognizer.ERROR_SERVER: return "network";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "not-allowed";
            case SpeechRecognizer.ERROR_AUDIO: return "audio-capture";
            case 12: /* ERROR_LANGUAGE_NOT_SUPPORTED */
            case 13: /* ERROR_LANGUAGE_UNAVAILABLE */ return "language-not-supported";
            default: return "aborted";
        }
    }

    // ------------------------------------------------------------------ حفظ الملفات
    private String saveToDownloads(String name, String mime, byte[] bytes) throws Exception {
        if (name == null || name.trim().isEmpty()) name = "noqati_" + System.currentTimeMillis();
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
        Uri uri;
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Noqati");
            uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("insert failed");
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new Exception("stream failed");
                os.write(bytes);
            }
        } else {
            File dir = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Noqati");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, name);
            try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(bytes); }
            uri = FileProvider.getUriForFile(this, "com.mohtayeb.noqati.files", f);
        }
        final Uri shareUri = uri;
        final String shareMime = mime;
        final String shownName = name;
        ui.post(() -> {
            Toast.makeText(this, "✓ حُفظ «" + shownName + "» في التنزيلات/Noqati", Toast.LENGTH_LONG).show();
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType(shareMime);
                send.putExtra(Intent.EXTRA_STREAM, shareUri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "فتح أو مشاركة الملف"));
            } catch (Exception ignored) { }
        });
        return name;
    }

    // ------------------------------------------------------------------ طباعة / حفظ PDF
    private void printHtml(final String html, final String jobName) {
        ui.post(() -> {
            printView = new WebView(MainActivity.this);
            printView.getSettings().setJavaScriptEnabled(false);
            printView.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    try {
                        PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                        String name = (jobName == null || jobName.isEmpty()) ? "Noqati" : jobName;
                        PrintDocumentAdapter adapter = view.createPrintDocumentAdapter(name);
                        PrintAttributes attrs = new PrintAttributes.Builder()
                                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                                .build();
                        pm.print(name, adapter, attrs);
                        Toast.makeText(MainActivity.this, "اختر «حفظ بتنسيق PDF» من قائمة الطابعات", Toast.LENGTH_LONG).show();
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this, "تعذر فتح الطباعة", Toast.LENGTH_LONG).show();
                    }
                }
            });
            printView.loadDataWithBaseURL("https://appassets.androidplatform.net/", html, "text/html", "UTF-8", null);
        });
    }

    // ------------------------------------------------------------------ الجسر مع JavaScript
    private class Bridge {
        @JavascriptInterface
        public void speechStart(final String id, final String lang, final boolean preferOffline) {
            ui.post(() -> routeSpeech(id, lang == null || lang.isEmpty() ? "ar-DZ" : lang, "offline", preferOffline));
        }

        @JavascriptInterface
        public void speechStart2(final String id, final String lang, final String engine, final boolean preferOffline) {
            ui.post(() -> routeSpeech(id, lang == null || lang.isEmpty() ? "ar-DZ" : lang, engine == null ? "offline" : engine, preferOffline));
        }

        @JavascriptInterface
        public String voskStatus() { return voskState; }

        @JavascriptInterface
        public void speechStop() {
            ui.post(() -> {
                if (voskService != null) { try { voskService.stop(); } catch (Throwable ignored) { } }
                if (recognizer != null) try { recognizer.stopListening(); } catch (Exception ignored) { }
            });
        }

        @JavascriptInterface
        public void speechCancel() {
            ui.post(() -> {
                speechId = null;
                voskId = null;
                stopVosk();
                if (recognizer != null) try { recognizer.cancel(); } catch (Exception ignored) { }
            });
        }

        @JavascriptInterface
        public boolean speechAvailable() {
            return SpeechRecognizer.isRecognitionAvailable(MainActivity.this);
        }

        @JavascriptInterface
        public void ttsSpeak(final String id, final String text, final String lang, final float rate) {
            ui.post(() -> {
                if (!ttsReady || tts == null) { emit(id, "error", "null"); return; }
                try {
                    Locale loc = Locale.forLanguageTag(lang == null || lang.isEmpty() ? "ar" : lang);
                    int r = tts.setLanguage(loc);
                    if (r < TextToSpeech.LANG_AVAILABLE) tts.setLanguage(new Locale("ar"));
                    tts.setSpeechRate(rate <= 0 ? 1f : rate);
                    Bundle p = new Bundle();
                    tts.speak(text, TextToSpeech.QUEUE_FLUSH, p, id);
                } catch (Exception e) {
                    emit(id, "error", "null");
                }
            });
        }

        @JavascriptInterface
        public void ttsStop() {
            ui.post(() -> { if (tts != null) try { tts.stop(); } catch (Exception ignored) { } });
        }

        @JavascriptInterface
        public String ttsInfo() {
            return "{\"ready\":" + ttsReady + ",\"arabic\":" + ttsArabic + "}";
        }

        @JavascriptInterface
        public String saveFile(String name, String mime, String base64) {
            try {
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                return saveToDownloads(name, mime, bytes);
            } catch (Exception e) {
                toast("تعذر حفظ الملف: " + e.getMessage());
                return "";
            }
        }

        @JavascriptInterface
        public void printHtml(String html, String name) {
            MainActivity.this.printHtml(html, name);
        }

        @JavascriptInterface
        public void toast(String msg) {
            MainActivity.this.toast(msg);
        }

        @JavascriptInterface
        public String appVersion() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return ""; }
        }
    }

    // ------------------------------------------------------------------ دورة الحياة
    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    protected void onPause() {
        super.onPause();
        activityPaused = true;
        if (recognizer != null) try { recognizer.cancel(); } catch (Exception ignored) { }
        if (speechId != null) { emit(speechId, "end", "null"); speechId = null; }
        if (voskId != null) { stopVosk(); emit(voskId, "end", "null"); voskId = null; }
        if (web != null) web.evaluateJavascript("try{autoSaveSessionState&&autoSaveSessionState()}catch(e){}", null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityPaused = false;
    }

    @Override
    protected void onDestroy() {
        stopVosk();
        if (voskModel != null) { try { voskModel.close(); } catch (Throwable ignored) { } voskModel = null; }
        if (recognizer != null) { try { recognizer.destroy(); } catch (Exception ignored) { } recognizer = null; }
        if (tts != null) { try { tts.shutdown(); } catch (Exception ignored) { } tts = null; }
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }
}
