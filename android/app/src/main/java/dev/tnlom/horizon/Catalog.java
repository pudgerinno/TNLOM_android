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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** The official horizon-mods registry, with the same checks as the desktop TNLOM. */
final class Catalog {
    private static final String INDEX = "https://horizon-rust.github.io/horizon-mods/index.json";
    private static final String MODRINTH = "https://api.modrinth.com/v2";
    private static final long MAX = 64L << 20;
    private static final long MAX_RESOURCE_PACK = 512L << 20;
    private static final String CONTENT_MOD_API = "0.2";

    static final class Project {
        String id, kind, name, summary, authors, icon, updated, version, game, file, url;
        String sha256, sha512, sha1, source, bad;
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
        return fetch(cache, null);
    }

    static List<Project> fetch(File cache, String gameVersion) throws IOException, JSONException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            get(INDEX, out, 16L << 20);
            byte[] data = out.toByteArray();
            List<Project> projects = parse(new JSONObject(new String(data, StandardCharsets.UTF_8)), gameVersion);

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
            return parse(new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8)), gameVersion);
        }
    }

    private static List<Project> parse(JSONObject index, String gameVersion) throws IOException, JSONException {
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
            if (project.bad == null && project.folder() != null) {
                pick(project, p.optJSONArray("versions"), badHash, gameVersion);
            }
            out.add(project);
        }
        return out;
    }

    /** The first version with a file that passes every check and targets this Horizon build. */
    private static void pick(Project project, JSONArray versions, Set<String> revoked, String gameVersion) {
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
            String candidateGame = v.optString("game");
            String candidateApi = v.optString("api");
            if (project.kind.equals("mod") && gameVersion != null
                    && !modVersionTargets(gameVersion, candidateGame, candidateApi)) {
                why = "нет .hmod для Minecraft " + gameVersion
                        + " с Content API " + CONTENT_MOD_API;
                continue;
            }
            if (revoked.contains(sha)) why = "файл отозван";
            else if (!name.toLowerCase(Locale.ROOT).endsWith(extension) || name.contains("/")
                    || name.contains("\\") || name.startsWith(".")) why = "имя файла не подходит";
            else if (!url.matches("https://github\\.com/[\\w.-]+/[\\w.-]+/releases/download/[^/\\s]+/[^/\\s]+")) {
                why = "ссылка не с релизов GitHub";
            } else if (!sha.matches("[0-9a-f]{64}")) why = "нет SHA-256";
            else if (size <= 0 || size > MAX) why = "размер вне допустимого";
            else {
                project.version = v.optString("version", "?");
                project.game = candidateGame;
                project.file = project.kind.equals("mod") ? project.id + ".hmod" : name;
                project.url = url;
                project.sha256 = sha;
                project.sha512 = null;
                project.sha1 = null;
                project.source = "Horizon Registry";
                project.size = size;
                return;
            }
        }
        project.bad = why;
    }

    /** The only cross-version content-mod carry-overs accepted by the pinned Horizon build. */
    private static boolean modVersionTargets(String target, String candidate, String api) {
        if (!CONTENT_MOD_API.equals(api)) return false;
        if (target.equals(candidate)) return true;
        return target.equals("26.4.1") && (candidate.equals("26.4") || candidate.equals("26.3"));
    }

    /**
     * Supplements the small reviewed Horizon registry with version-matched resource packs from Modrinth.
     * Many packs use compatibility tags such as 26.4.x rather than listing every patch separately.
     */
    /**
     * Returns the complete first page of compatible Modrinth resource packs.
     * Do not fetch each project's versions here: doing so turns one catalogue page into
     * dozens of network calls and silently truncates the result on slow connections.
     * Resolve the selected project's release only when the player presses Install.
     */
    static List<Project> fetchModrinthResourcePacks(String gameVersion, String query)
            throws IOException, JSONException {
        if (gameVersion == null || !gameVersion.matches("[0-9A-Za-z._-]{1,32}")) {
            return new ArrayList<>();
        }
        JSONArray versionFacet = new JSONArray();
        for (String tag : compatibleGameVersionTags(gameVersion)) {
            versionFacet.put("versions:" + tag);
        }
        JSONArray facets = new JSONArray()
                .put(new JSONArray().put("project_type:resourcepack"))
                .put(versionFacet);
        StringBuilder searchUrl = new StringBuilder(MODRINTH)
                .append("/search?facets=")
                .append(encode(facets.toString()))
                .append("&index=downloads&limit=100&offset=0");
        if (query != null && !query.trim().isEmpty()) {
            searchUrl.append("&query=").append(encode(query.trim()));
        }
        JSONObject search = getJson(searchUrl.toString(), 12L << 20);
        JSONArray hits = search.optJSONArray("hits");
        List<Project> result = new ArrayList<>();
        for (int i = 0; hits != null && i < hits.length(); i++) {
            JSONObject hit = hits.optJSONObject(i);
            if (hit == null || !"resourcepack".equals(hit.optString("project_type"))) continue;
            String projectId = hit.optString("project_id");
            if (!projectId.matches("[A-Za-z0-9]{1,64}")) continue;

            Project project = new Project();
            project.id = "mr-" + projectId;
            project.kind = "resourcepack";
            project.name = hit.optString("title", projectId);
            project.summary = hit.optString("description");
            project.authors = hit.optString("author");
            project.icon = hit.optString("icon_url");
            project.updated = hit.optString("date_modified");
            project.downloads = hit.optLong("downloads");
            project.stars = hit.optLong("follows");
            project.game = gameVersion;
            // Keep a deterministic local filename for install detection and options.txt.
            project.file = project.id + ".zip";
            project.source = "Modrinth";
            result.add(project);
        }
        return result;
    }

    /** Resolves a selected Modrinth project to a release file compatible with this game version. */
    private static void resolveModrinthRelease(Project project, String gameVersion)
            throws IOException, JSONException {
        if (project == null || project.id == null || !project.id.startsWith("mr-")) {
            throw new IOException("Некорректный ID проекта Modrinth.");
        }
        String projectId = project.id.substring(3);
        if (!projectId.matches("[A-Za-z0-9]{1,64}")) {
            throw new IOException("Некорректный ID проекта Modrinth.");
        }
        List<String> allowedTags = compatibleGameVersionTags(gameVersion);
        String versionsUrl = MODRINTH + "/project/" + projectId
                + "/version?game_versions=" + encode(compatibleGameVersionTagsJson(gameVersion))
                + "&include_changelog=false";
        JSONArray versions = getJsonArray(versionsUrl, 8L << 20);
        for (int i = 0; i < versions.length(); i++) {
            JSONObject version = versions.optJSONObject(i);
            if (version == null) continue;
            JSONArray gameVersions = version.optJSONArray("game_versions");
            boolean compatibleGame = false;
            for (int g = 0; gameVersions != null && g < gameVersions.length(); g++) {
                if (allowedTags.contains(gameVersions.optString(g))) compatibleGame = true;
            }
            // Resource packs are not loader-bound. Some Modrinth resource-pack versions
            // have an empty loaders array; Minecraft-version compatibility is the relevant filter.
            if (!compatibleGame) continue;

            JSONArray files = version.optJSONArray("files");
            JSONObject file = null;
            for (int j = 0; files != null && j < files.length(); j++) {
                JSONObject candidate = files.optJSONObject(j);
                if (candidate == null
                        || !candidate.optString("filename").toLowerCase(Locale.ROOT).endsWith(".zip")) continue;
                if (candidate.optBoolean("primary")) {
                    file = candidate;
                    break;
                }
                if (file == null) file = candidate;
            }
            if (file == null) continue;

            String filename = file.optString("filename");
            String url = file.optString("url");
            JSONObject hashes = file.optJSONObject("hashes");
            String sha512 = hashes == null ? "" : hashes.optString("sha512").toLowerCase(Locale.ROOT);
            String sha1 = hashes == null ? "" : hashes.optString("sha1").toLowerCase(Locale.ROOT);
            long size = file.optLong("size");
            if (!safeResourcePackFilename(filename)
                    || !url.startsWith("https://cdn.modrinth.com/")
                    || size <= 0 || size > MAX_RESOURCE_PACK
                    || !(sha512.matches("[0-9a-f]{128}") || sha1.matches("[0-9a-f]{40}"))) {
                continue;
            }

            project.version = version.optString("version_number", "?");
            project.url = url;
            project.sha256 = null;
            project.sha512 = sha512.matches("[0-9a-f]{128}") ? sha512 : null;
            project.sha1 = sha1.matches("[0-9a-f]{40}") ? sha1 : null;
            project.size = size;
            // Keep the stable local name; the CDN filename is only a source detail.
            return;
        }
        throw new IOException("У Modrinth нет проверенного ZIP-релиза для Minecraft "
                + gameVersion + ". Попробуй другую версию ресурспака.");
    }

    /** Exact patch plus the major.minor compatibility tags Modrinth commonly uses. */
    private static List<String> compatibleGameVersionTags(String version) {
        List<String> tags = new ArrayList<>();
        tags.add(version);
        int lastDot = version.lastIndexOf('.');
        if (lastDot > 0) {
            String majorMinor = version.substring(0, lastDot);
            String wildcard = majorMinor + ".x";
            if (!tags.contains(wildcard)) tags.add(wildcard);
            if (!tags.contains(majorMinor)) tags.add(majorMinor);
        }
        return tags;
    }

    private static String compatibleGameVersionTagsJson(String version) {
        JSONArray array = new JSONArray();
        for (String tag : compatibleGameVersionTags(version)) array.put(tag);
        return array.toString();
    }

    /** Modrinth filenames are safe as a single leaf, including non-ASCII author names. */
    private static boolean safeResourcePackFilename(String filename) {
        if (filename == null || filename.length() > 180
                || !filename.toLowerCase(Locale.ROOT).endsWith(".zip")
                || filename.startsWith(".") || filename.contains("..")
                || filename.contains("/") || filename.contains("\\")) return false;
        for (int i = 0; i < filename.length(); i++) {
            if (Character.isISOControl(filename.charAt(i))) return false;
        }
        return true;
    }

    private static String encode(String value) throws IOException {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IOException(e);
        }
    }

    private static JSONObject getJson(String url, long max) throws IOException, JSONException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        get(url, out, max);
        return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    private static JSONArray getJsonArray(String url, long max) throws IOException, JSONException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        get(url, out, max);
        return new JSONArray(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    /** Downloads next to the target and renames only once the registry hash matches. */
    static void install(Project project, File gameDir) throws IOException {
        install(project, gameDir, null);
    }

    /** As above, telling `progress` how many bytes have been saved so far. */
    static void install(Project project, File gameDir, java.util.function.LongConsumer progress)
            throws IOException {
        if (project == null || !project.installable()) {
            throw new IOException("Этот проект нельзя установить в Horizon.");
        }
        if ("Modrinth".equals(project.source)) {
            try {
                resolveModrinthRelease(project, project.game);
            } catch (JSONException e) {
                throw new IOException("Modrinth вернул некорректные данные о релизе: " + e.getMessage(), e);
            }
        }
        File folder = new File(gameDir, project.folder());
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("не создать " + folder);
        File temp = new File(folder, project.file + ".part");
        try {
            String algorithm = project.sha512 != null ? "SHA-512"
                    : project.sha256 != null ? "SHA-256" : "SHA-1";
            String expectedHash = project.sha512 != null ? project.sha512
                    : project.sha256 != null ? project.sha256 : project.sha1;
            if (expectedHash == null) throw new IOException("у пакета нет проверочной суммы");
            MessageDigest digest = MessageDigest.getInstance(algorithm);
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
            if (temp.length() != project.size || !hex.toString().equals(expectedHash)) {
                throw new IOException("файл не совпал с проверочной суммой источника");
            }
            if (project.kind.equals("resourcepack")) validateResourcePack(temp);
            if (project.kind.equals("mod")) validateHorizonMod(temp, project.id);
            File target = new File(folder, project.file);
            File backup = new File(folder, project.file + ".previous");
            if (backup.exists()) {
                if (target.exists()) backup.delete();
                else if (!backup.renameTo(target)) throw new IOException("не восстановить предыдущий файл мода");
            }
            // Keep the verified download: it is the source of the rename below.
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

    private static void validateResourcePack(File archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry meta = zip.getEntry("pack.mcmeta");
            if (meta == null || meta.isDirectory()) {
                throw new IOException("В ZIP нет pack.mcmeta в корне — это не ресурс-пак Minecraft.");
            }
        } catch (java.util.zip.ZipException e) {
            throw new IOException("Скачанный файл не является ZIP-архивом.", e);
        }
    }

    /** The index hash is checked first; this confirms the downloaded .hmod is for this entry. */
    private static void validateHorizonMod(File archive, String expectedId) throws IOException {
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry entry = zip.getEntry("horizon-mod.toml");
            if (entry == null || entry.isDirectory() || entry.getSize() > (1L << 20)) {
                throw new IOException("В .hmod нет корректного horizon-mod.toml в корне.");
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = zip.getInputStream(entry)) { copy(in, bytes, 1L << 20); }
            String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            String id = topLevelTomlString(text, "id");
            String api = topLevelTomlString(text, "api");
            if (!expectedId.equals(id)) {
                throw new IOException("ID в .hmod (" + id + ") не совпадает с ID реестра (" + expectedId + ").");
            }
            if (!CONTENT_MOD_API.equals(api)) {
                throw new IOException("Content API мода " + id + " = " + api
                        + "; APK поддерживает только " + CONTENT_MOD_API + ".");
            }
            if (hasTomlSection(text, "native")) {
                throw new IOException("Это native-мод: его нужно собрать под точный Horizon SDK, одной загрузки недостаточно.");
            }
            boolean manifestWasm = hasTomlSection(text, "wasm");
            boolean archiveWasm = zip.getEntry("mod.wasm") != null;
            if (manifestWasm != archiveWasm) {
                throw new IOException("В .hmod секция [wasm] и файл mod.wasm не совпадают.");
            }
        } catch (java.util.zip.ZipException e) {
            throw new IOException("Скачанный .hmod не является корректным ZIP-архивом.", e);
        }
    }

    private static String topLevelTomlString(String toml, String key) {
        boolean topLevel = true;
        for (String line : toml.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                topLevel = false;
                continue;
            }
            if (!topLevel) continue;
            String prefix = key + " =";
            if (!trimmed.startsWith(prefix)) continue;
            int first = trimmed.indexOf('"');
            int last = trimmed.lastIndexOf('"');
            if (first >= 0 && last > first) return trimmed.substring(first + 1, last);
        }
        return null;
    }

    private static boolean hasTomlSection(String toml, String name) {
        String expected = "[" + name + "]";
        for (String line : toml.split("\\r?\\n")) if (line.trim().equals(expected)) return true;
        return false;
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
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            HttpURLConnection connection = null;
            boolean bodyStarted = false;
            boolean fatal = false;
            try {
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(25000);
                connection.setReadTimeout(60000);
                connection.setInstanceFollowRedirects(true);
                connection.setUseCaches(false);
                connection.setRequestProperty("User-Agent",
                        "TNLOM-Horizon-Android/0.2 (https://github.com/pudgerinno/TNLOM_android)");
                connection.setRequestProperty("Accept", "application/json, application/octet-stream, */*");
                int status = connection.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) {
                    String detail = "";
                    InputStream error = connection.getErrorStream();
                    if (error != null) {
                        try (InputStream in = error) {
                            byte[] bytes = new byte[2048];
                            int n = in.read(bytes);
                            if (n > 0) {
                                String text = new String(bytes, 0, n, StandardCharsets.UTF_8).trim();
                                if (!text.isEmpty()) detail = ": " + text.replaceAll("\\s+", " ");
                            }
                        }
                    }
                    IOException problem = new IOException("HTTP " + status + " от "
                            + connection.getURL().getHost() + detail);
                    boolean retryable = status == 408 || status == 425 || status == 429 || status >= 500;
                    if (!retryable) {
                        fatal = true;
                        throw problem;
                    }
                    last = problem;
                } else {
                    bodyStarted = true;
                    try (InputStream in = connection.getInputStream()) {
                        copy(in, out, max);
                    }
                    return;
                }
            } catch (IOException e) {
                last = e;
                // The caller's output stream may already contain part of this response.
                // Never append a retry to a truncated ZIP/JAR.
                if (fatal || bodyStarted || attempt == 3) break;
            } finally {
                if (connection != null) connection.disconnect();
            }
            if (attempt < 3) {
                try {
                    Thread.sleep(700L * (attempt + 1));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Загрузка прервана.", e);
                }
            }
        }
        throw last == null ? new IOException("Не удалось загрузить файл.") : last;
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
