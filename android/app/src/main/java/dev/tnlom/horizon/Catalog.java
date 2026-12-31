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
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The official horizon-mods registry, with the same checks as the desktop TNLOM. */
final class Catalog {
    private static final String INDEX = "https://horizon-rust.github.io/horizon-mods/index.json";
    private static final long MAX = 64L << 20;

    static final class Project {
        String id, kind, name, summary, authors, icon, updated, version, game, file, url, sha256, bad;
        long size, downloads, stars;

        boolean installable() {
            return bad == null && folder() != null;
        }

        /** Where in the game dir this kind goes, or null if it cannot be installed here. */
        String folder() {
            switch (kind) {
                case "mod": return "horizon-mods";
                case "resourcepack": return "resourcepacks";
                case "shader":
                case "shaderpack": return "shaderpacks";
                default: return null;
            }
        }

        String kindName() {
            switch (kind) {
                case "mod": return "Мод";
                case "resourcepack": return "Ресурспак";
                case "shader":
                case "shaderpack": return "Шейдер";
                case "native-mod": return "Нативный мод";
                case "modpack": return "Сборка";
                case "datapack": return "Датапак";
                default: return kind;
            }
        }
    }

    /** The registry's kind in one spelling, so "resource-pack", "resourcepacks" and "shaderpack" all match. */
    static String norm(String kind) {
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT).replaceAll("[-_ ]", "");
        if (k.equals("resourcepack") || k.equals("resourcepacks") || k.equals("texturepack")
                || k.equals("texturepacks")) return "resourcepack";
        if (k.equals("shader") || k.equals("shaders") || k.equals("shaderpack")
                || k.equals("shaderpacks")) return "shader";
        return kind == null ? "" : kind;
    }

    static List<Project> fetch(File cache) throws IOException, JSONException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            get(INDEX, out, 16L << 20);
            byte[] data = out.toByteArray();
            List<Project> projects = parse(new JSONObject(new String(data, StandardCharsets.UTF_8)));

            File parent = cache.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("не создать кэш каталога");
            }
            File part = new File(parent, cache.getName() + ".part");
            File backup = new File(parent, cache.getName() + ".previous");
            if (backup.exists()) {
                if (cache.exists()) backup.delete();
                else if (!backup.renameTo(cache)) throw new IOException("не восстановить кэш каталога");
            }
            part.delete();
            try (FileOutputStream save = new FileOutputStream(part)) {
                save.write(data);
                save.getFD().sync();
            }
            boolean hadCache = cache.exists();
            if (hadCache && !cache.renameTo(backup)) {
                part.delete();
                throw new IOException("не сохранить старый кэш каталога");
            }
            if (!part.renameTo(cache)) {
                if (hadCache && backup.exists()) backup.renameTo(cache);
                part.delete();
                throw new IOException("не обновить кэш каталога");
            }
            backup.delete();
            return projects;
        } catch (IOException | JSONException e) {
            if (!cache.isFile()) {
                if (e instanceof IOException) throw (IOException) e;
                throw (JSONException) e;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new FileInputStream(cache)) {
                copy(in, out, 16L << 20);
            }
            return parse(new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8)));
        }
    }

    private static List<Project> parse(JSONObject index) throws IOException, JSONException {
        if (index.optInt("schema") > 1) throw new IOException("реестр новее лаунчера, обнови лаунчер");
        Set<String> badHash = new HashSet<>(), badId = new HashSet<>();
        JSONArray revoked = index.optJSONArray("revoked");
        for (int i = 0; revoked != null && i < revoked.length(); i++) {
            JSONObject r = revoked.optJSONObject(i);
            if (r == null) continue;
            if (!r.optString("sha256").isEmpty()) badHash.add(r.optString("sha256").toLowerCase(Locale.ROOT));
            else badId.add(r.optString("id"));
        }
        JSONArray projects = index.getJSONArray("projects");
        Map<String, Integer> ids = new HashMap<>();
        for (int i = 0; i < projects.length(); i++) {
            JSONObject p = projects.optJSONObject(i);
            if (p != null) ids.merge(p.optString("id"), 1, Integer::sum);
        }
        List<Project> out = new ArrayList<>();
        for (int i = 0; i < projects.length(); i++) {
            JSONObject p = projects.optJSONObject(i);
            if (p == null) continue;
            Project project = new Project();
            project.id = p.optString("id");
            project.kind = norm(p.optString("kind"));
            project.name = p.optString("name", project.id);
            project.summary = p.optString("summary");
            project.icon = p.optString("icon");
            project.updated = p.optString("updated");
            project.downloads = p.optLong("downloads");
            project.stars = p.optLong("stars");
            StringBuilder authors = new StringBuilder();
            JSONArray list = p.optJSONArray("authors");
            for (int a = 0; list != null && a < Math.min(list.length(), 3); a++) {
                authors.append(a == 0 ? "" : ", ").append(list.optString(a));
            }
            project.authors = authors.toString();
            if (!project.id.matches("[a-z0-9_]{1,64}")) project.bad = "недопустимый id";
            else if (badId.contains(project.id)) project.bad = "отозван реестром";
            else if (ids.get(project.id) > 1) project.bad = "id повторяется";
            if (project.bad == null && project.folder() != null) pick(project, p.optJSONArray("versions"), badHash);
            out.add(project);
        }
        return out;
    }

    /** The first version with a file that passes every check. */
    private static void pick(Project project, JSONArray versions, Set<String> revoked) {
        String extension = project.kind.equals("mod") ? ".hmod"
                : project.kind.equals("shader") ? ".hshader" : ".zip";
        String why = "нет версий";
        for (int i = 0; versions != null && i < versions.length(); i++) {
            JSONObject v = versions.optJSONObject(i);
            JSONObject f = v == null ? null : v.optJSONObject("file");
            if (f == null) continue;
            String name = f.optString("name"), url = f.optString("url");
            String sha = f.optString("sha256").toLowerCase(Locale.ROOT);
            long size = f.optLong("size");
            if (revoked.contains(sha)) why = "файл отозван";
            else if (!name.toLowerCase(Locale.ROOT).endsWith(extension) || name.contains("/")
                    || name.contains("\\") || name.startsWith(".")) why = "имя файла не подходит";
            else if (!url.matches("https://github\\.com/[\\w.-]+/[\\w.-]+/releases/download/[^/\\s]+/[^/\\s]+")) {
                why = "ссылка не с релизов GitHub";
            } else if (!sha.matches("[0-9a-f]{64}")) why = "нет SHA-256";
            else if (size <= 0 || size > MAX) why = "размер вне допустимого";
            else {
                project.version = v.optString("version", "?");
                project.game = v.optString("game");
                project.file = project.kind.equals("mod") ? project.id + ".hmod" : name;
                project.url = url;
                project.sha256 = sha;
                project.size = size;
                return;
            }
        }
        project.bad = why;
    }

    /** Downloads next to the target and renames only once size and SHA-256 match the registry. */
    static void install(Project project, File gameDir) throws IOException {
        install(project, gameDir, null);
    }

    /** As above, telling `progress` how many bytes have been saved so far. */
    static void install(Project project, File gameDir, java.util.function.LongConsumer progress)
            throws IOException {
        File folder = new File(gameDir, project.folder());
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("не создать " + folder);
        File temp = new File(folder, project.file + ".part");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            OutputStream counted = new java.io.FilterOutputStream(new FileOutputStream(temp)) {
                private long total;

                @Override
                public void write(int b) throws IOException {
                    out.write(b);
                    total++;
                }

                @Override
                public void write(byte[] buffer, int at, int length) throws IOException {
                    out.write(buffer, at, length);
                    total += length;
                    if (progress != null) progress.accept(total);
                }
            };
            try (OutputStream out = new java.security.DigestOutputStream(counted, digest)) {
                get(project.url, out, project.size);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b & 0xff));
            if (temp.length() != project.size || !hex.toString().equals(project.sha256)) {
                throw new IOException("файл не совпал с реестром");
            }
            File target = new File(folder, project.file);
            File backup = new File(folder, project.file + ".previous");
            if (backup.exists()) {
                if (target.exists()) backup.delete();
                else if (!backup.renameTo(target)) throw new IOException("не восстановить предыдущий файл мода");
            }
            temp.delete();
            boolean hadTarget = target.exists();
            if (hadTarget && !target.renameTo(backup)) throw new IOException("не сохранить предыдущую версию");
            if (!temp.renameTo(target)) {
                if (hadTarget && backup.exists()) backup.renameTo(target);
                throw new IOException("не сохранить файл");
            }
            try {
                if (project.kind.equals("mod")) setEnabled(gameDir, project.id, true);
            } catch (IOException e) {
                target.delete();
                if (hadTarget && backup.exists()) backup.renameTo(target);
                throw e;
            }
            backup.delete();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        } finally {
            temp.delete();
        }
    }

    /** The game's {@code mod.<id>:true} line in {@code horizon-mods.txt}; null removes it. */
    static void setEnabled(File gameDir, String id, Boolean on) throws IOException {
        File file = new File(gameDir, "horizon-mods.txt");
        StringBuilder text = new StringBuilder();
        if (file.isFile()) {
            ByteArrayOutputStream old = new ByteArrayOutputStream();
            try (InputStream in = new FileInputStream(file)) {
                copy(in, old, 1L << 20);
            }
            for (String line : new String(old.toByteArray(), StandardCharsets.UTF_8).split("\n")) {
                if (!line.isEmpty() && !line.trim().startsWith("mod." + id + ":")) text.append(line).append('\n');
            }
        }
        if (on != null) text.append("mod.").append(id).append(':').append(on).append('\n');
        if (!gameDir.isDirectory() && !gameDir.mkdirs()) throw new IOException("не создать папку игры");
        File temp = new File(gameDir, "horizon-mods.txt.part");
        File backup = new File(gameDir, "horizon-mods.txt.previous");
        File target = file;
        if (backup.exists()) {
            if (target.exists()) backup.delete();
            else if (!backup.renameTo(target)) throw new IOException("не восстановить предыдущий список модов");
        }
        temp.delete();
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(text.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        boolean hadFile = target.exists();
        if (hadFile && !target.renameTo(backup)) {
            temp.delete();
            throw new IOException("не сохранить прежний список модов");
        }
        if (!temp.renameTo(target)) {
            if (hadFile && backup.exists()) backup.renameTo(target);
            temp.delete();
            throw new IOException("не сохранить список модов");
        }
        backup.delete();
    }

    static void get(String url, OutputStream out, long max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("сервер ответил " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                copy(in, out, max);
            }
        } finally {
            c.disconnect();
        }
    }

    private static void copy(InputStream in, OutputStream out, long max) throws IOException {
        byte[] buffer = new byte[1 << 16];
        long total = 0;
        for (int n; (n = in.read(buffer)) > 0; ) {
            total += n;
            if (total > max) throw new IOException("файл больше заявленного");
            out.write(buffer, 0, n);
        }
    }
}
