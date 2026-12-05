package com.mohtayeb.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** My Panel: publish a new APK to a GitHub release, then send a notification. */
public class MainActivity extends Activity {
    // The repository that holds the notification workflow and the FIREBASE_KEY secret
    private static final String HUB = "MohTayebz/Bimoo";
    private static final String API = "https://api.github.com/repos/";
    private static final int PICK = 1;

    private SharedPreferences prefs;
    private JSONArray apps;
    private Spinner spinner;
    private EditText message;
    private TextView chosen, status;
    private LinearLayout box;
    private File apk;
    private PackageInfo info;
    private boolean busy;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("panel", MODE_PRIVATE);
        try {
            apps = new JSONArray(prefs.getString("apps", "[]"));
            if (apps.length() == 0) apps.put(app("Noqati", HUB, "noqati", "Noqati.apk", "com.mohtayeb.noqati"));
        } catch (Exception e) { apps = new JSONArray(); }

        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(40, 40, 40, 40);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);

        label("1. Choose app");
        spinner = new Spinner(this);
        box.addView(spinner);
        refresh();
        button("Add another app", v -> addApp());
        label("2. Choose the new version");
        button("Choose APK file", v -> {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, PICK);
        });
        chosen = label("No file chosen");
        label("3. Message to users");
        message = new EditText(this);
        message.setText("افتح التطبيق لتنزيل التحديث");
        box.addView(message);
        button("SEND UPDATE", v -> confirmSend());
        button("Send message only", v -> confirmMessage());
        status = label("");
        button("Settings: GitHub token", v -> askToken());
        if (prefs.getString("token", "").isEmpty()) askToken();
    }

    // ---------------------------------------------------------------- screen
    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(17);
        t.setPadding(0, 30, 0, 10);
        box.addView(t);
        return t;
    }

    private void button(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        box.addView(b);
    }

    private static JSONObject app(String name, String repo, String topic, String file, String pkg) throws Exception {
        return new JSONObject().put("name", name).put("repo", repo).put("topic", topic).put("file", file).put("pkg", pkg);
    }

    private void refresh() {
        String[] names = new String[apps.length()];
        for (int i = 0; i < names.length; i++) names[i] = apps.optJSONObject(i).optString("name");
        spinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
    }

    private JSONObject current() { return apps.optJSONObject(spinner.getSelectedItemPosition()); }

    private void say(String text) { runOnUiThread(() -> status.setText(text)); }

    private void askToken() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        in.setHint("Paste GitHub token");
        new AlertDialog.Builder(this).setTitle("GitHub token").setView(in)
                .setPositiveButton("Save", (d, w) -> {
                    String t = in.getText().toString().trim();
                    if (!t.isEmpty()) prefs.edit().putString("token", t).apply();
                })
                .setNeutralButton("Delete token", (d, w) -> prefs.edit().remove("token").apply())
                .setNegativeButton("Cancel", null).show();
    }

    private void addApp() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        EditText name = new EditText(this), repo = new EditText(this), topic = new EditText(this);
        name.setHint("App name");
        repo.setHint("GitHub repo: owner/name");
        topic.setHint("Topic (English, no spaces)");
        l.addView(name);
        l.addView(repo);
        l.addView(topic);
        new AlertDialog.Builder(this).setTitle("Add app").setView(l)
                .setPositiveButton("Add", (d, w) -> {
                    String n = name.getText().toString().trim(), r = repo.getText().toString().trim(),
                            t = topic.getText().toString().trim();
                    if (n.isEmpty() || !r.matches("[\\w.-]+/[\\w.-]+") || !t.matches("[A-Za-z0-9_-]+")) {
                        say("Not added: check the name, repo and topic.");
                        return;
                    }
                    try {
                        apps.put(app(n, r, t, "app.apk", ""));
                        prefs.edit().putString("apps", apps.toString()).apply();
                        refresh();
                        spinner.setSelection(apps.length() - 1);
                    } catch (Exception e) { say(e.getMessage()); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    // ---------------------------------------------------------------- APK file
    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null || busy) return;
        info = null;
        apk = new File(getCacheDir(), "upload.apk");
        chosen.setText("Reading file...");
        busy = true;
        new Thread(() -> {
            PackageInfo found = null;
            try (InputStream in = getContentResolver().openInputStream(data.getData());
                 OutputStream out = new FileOutputStream(apk)) {
                copy(in, out);
                out.flush();
                found = getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
            } catch (Exception ignored) { }
            final PackageInfo p = found;
            runOnUiThread(() -> {
                busy = false;
                info = p;
                chosen.setText(p == null ? "This is not a valid APK file"
                        : p.packageName + "\nversion " + p.versionName + " (code " + p.versionCode + ")");
            });
        }).start();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    // ---------------------------------------------------------------- sending
    private interface Job { void run() throws Exception; }

    private void work(Job job) {
        if (busy) return;
        busy = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            try { job.run(); } catch (Exception e) { say("Failed: " + e.getMessage()); }
            runOnUiThread(() -> {
                busy = false;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }).start();
    }

    private void confirm(String text, Runnable yes) {
        if (prefs.getString("token", "").isEmpty()) { askToken(); return; }
        new AlertDialog.Builder(this).setMessage(text)
                .setPositiveButton("Send", (d, w) -> yes.run())
                .setNegativeButton("Cancel", null).show();
    }

    private void confirmMessage() {
        JSONObject a = current();
        String text = message.getText().toString().trim();
        if (a == null || text.isEmpty()) { say("Write a message first."); return; }
        confirm("Send this message to all users of " + a.optString("name") + "?",
                () -> work(() -> { say("Sending..."); sendNotification(a, text); say("Message accepted for sending."); }));
    }

    private void confirmSend() {
        JSONObject a = current();
        PackageInfo p = info;
        File file = apk;
        String text = message.getText().toString().trim();
        if (busy) return;
        if (a == null || p == null || text.isEmpty()) { say("Choose a valid APK and write a message."); return; }
        String pkg = a.optString("pkg");
        if (!pkg.isEmpty() && !pkg.equals(p.packageName)) {
            say("Wrong file: this APK belongs to " + p.packageName + ", not " + a.optString("name"));
            return;
        }
        confirm("Publish version " + p.versionName + " of " + a.optString("name") + " to all users?",
                () -> work(() -> publish(a, p, file, text)));
    }

    private void publish(JSONObject a, PackageInfo p, File file, String text) throws Exception {
        String repo = a.getString("repo");
        say("Checking the last version...");
        HttpURLConnection c = open(API + repo + "/releases/latest", "GET");
        if (c.getResponseCode() != 404) {
            String tag = new JSONObject(read(c)).getString("tag_name");
            int last = 0;
            try { last = Integer.parseInt(tag.substring(tag.lastIndexOf('.') + 1)); } catch (NumberFormatException ignored) { }
            if (p.versionCode <= last)
                throw new Exception("Version code " + p.versionCode + " must be higher than " + last);
        }

        say("Preparing...");
        JSONObject release = new JSONObject(request(API + repo + "/releases", "POST", new JSONObject()
                .put("tag_name", "v1.0." + p.versionCode)
                .put("name", a.getString("name") + " " + p.versionName)
                .put("body", text)
                .put("draft", true).toString()));
        String url = API + repo + "/releases/" + release.getLong("id");
        try {
            say("Uploading the new version, please wait...");
            String upload = release.getString("upload_url").split("\\{")[0] + "?name=" + a.getString("file");
            HttpURLConnection u = open(upload, "POST");
            u.setDoOutput(true);
            u.setRequestProperty("Content-Type", "application/vnd.android.package-archive");
            u.setFixedLengthStreamingMode(file.length());
            try (InputStream in = new FileInputStream(file); OutputStream out = u.getOutputStream()) { copy(in, out); }
            read(u);
            request(url, "PATCH", new JSONObject().put("draft", false).put("make_latest", "true").toString());
        } catch (Exception e) {
            try { request(url, "DELETE", null); } catch (Exception ignored) { }
            throw e;
        }

        a.put("pkg", p.packageName);
        prefs.edit().putString("apps", apps.toString()).apply();
        try {
            sendNotification(a, text);
            say("Done. Version published and notification accepted for sending.");
        } catch (Exception e) {
            say("Version published, but the notification failed: " + e.getMessage() + "\nUse 'Send message only'.");
        }
    }

    private void sendNotification(JSONObject a, String text) throws Exception {
        JSONObject inputs = new JSONObject().put("app", a.getString("topic")).put("title", "تحديث جديد").put("message", text);
        request(API + HUB + "/actions/workflows/send-notification.yml/dispatches", "POST",
                new JSONObject().put("ref", "main").put("inputs", inputs).toString());
    }

    // ---------------------------------------------------------------- network
    private HttpURLConnection open(String url, String method) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(30000);
        c.setReadTimeout(120000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("Authorization", "Bearer " + prefs.getString("token", ""));
        return c;
    }

    private String request(String url, String method, String json) throws Exception {
        HttpURLConnection c = open(url, method);
        if (json != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream out = c.getOutputStream()) { out.write(json.getBytes(StandardCharsets.UTF_8)); }
        }
        return read(c);
    }

    private static String read(HttpURLConnection c) throws Exception {
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) try (InputStream s = in) { copy(s, out); }
        if (code >= 300) throw new Exception("GitHub error " + code + " (check the token permissions)");
        return out.toString("UTF-8");
    }
}
