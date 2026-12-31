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

    static final class Build {
        String tag, date, commit;
        boolean nightly;
    }

    /** The newest builds first. Falls back to the saved copy when the network or GitHub fails. */
    static List<Build> fetch(File cache) throws IOException, JSONException {
        JSONArray array;
        try {
            String body = download();
            array = new JSONArray(body);
            File parent = cache.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("Не удалось создать кэш каталога версий.");
            }
            File part = new File(parent, cache.getName() + ".part");
            File backup = new File(parent, cache.getName() + ".previous");
            if (backup.exists()) {
                if (cache.exists()) backup.delete();
                else if (!backup.renameTo(cache)) throw new IOException("Не удалось восстановить кэш каталога версий.");
            }
            part.delete();
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            boolean hadCache = cache.exists();
            if (hadCache && !cache.renameTo(backup)) {
                part.delete();
                throw new IOException("Не удалось сохранить прежний кэш каталога версий.");
            }
            if (!part.renameTo(cache)) {
                if (hadCache && backup.exists()) backup.renameTo(cache);
                part.delete();
                throw new IOException("Не удалось обновить кэш каталога версий.");
            }
            backup.delete();
        } catch (IOException | JSONException e) {
            if (!cache.isFile()) {
                if (e instanceof IOException) throw (IOException) e;
                throw (JSONException) e;
            }
            try (InputStream in = new FileInputStream(cache)) {
                array = new JSONArray(read(in));
            }
        }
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
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException(code == 403
                    ? "GitHub временно ограничил запросы (403), попробуй позже" : "HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                return read(in);
            }
        } finally {
            c.disconnect();
        }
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
