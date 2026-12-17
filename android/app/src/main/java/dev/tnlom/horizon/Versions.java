package dev.tnlom.horizon;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The Horizon builds listed in the TNLOM-horizon-mirror releases: tag, date and source commit. */
final class Versions {
    static final String MIRROR = "pudgerinno/TNLOM-horizon-mirror";
    private static final String API = "https://api.github.com/repos/" + MIRROR + "/releases?per_page=40";
    private static final Pattern COMMIT = Pattern.compile("-([0-9a-f]{7,40})(?:-mirror\\.\\d+)?$");

    /** Commits the Android patch is ready for (patches/by-commit and the pinned default). */
    static final String[] PATCHED = {"7ec3f5b", "d9d51e8"};

    static boolean patched(String commit) {
        if (commit == null) return false;
        for (String ready : PATCHED) if (commit.startsWith(ready) || ready.startsWith(commit)) return true;
        return false;
    }

    static final class Build {
        String tag, date, commit;
        boolean nightly;
    }

    /** The newest builds first. Falls back to the saved copy when the network or GitHub fails. */
    static List<Build> fetch(File cache) throws IOException, JSONException {
        String body;
        try {
            body = download();
            try (FileOutputStream out = new FileOutputStream(cache)) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            if (!cache.isFile()) throw e;
            body = read(new FileInputStream(cache));
        }
        JSONArray array = new JSONArray(body);
        List<Build> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject o = array.getJSONObject(i);
            Build b = new Build();
            b.tag = o.optString("tag_name");
            if (b.tag.isEmpty() || !b.tag.matches("[A-Za-z0-9._+-]+")) continue;
            b.date = o.optString("published_at", "").split("T")[0];
            b.nightly = o.optBoolean("prerelease") || b.tag.contains("nightly");
            b.commit = commitOf(b.tag);
            list.add(b);
        }
        return list;
    }

    /** The source commit a tag names: tags end with its short hash. Null when there is none. */
    static String commitOf(String tag) {
        Matcher m = COMMIT.matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    private static String download() throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "TNLOM-android");
        int code = c.getResponseCode();
        if (code != 200) throw new IOException(code == 403 ? "GitHub временно ограничил запросы (403), попробуй позже" : "HTTP " + code);
        return read(c.getInputStream());
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > (4 << 20)) throw new IOException("ответ слишком большой");
            }
            return out.toString("UTF-8");
        }
    }
}
