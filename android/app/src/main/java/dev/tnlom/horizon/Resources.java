package dev.tnlom.horizon;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Downloads the user-prepared resource archive from the matching GitHub Release. */
final class Resources {
    private static final String REPOSITORY = "pudgerinno/TNLOM_android";
    private static final long MAX_ARCHIVE = 3L << 30;
    private static final long MAX_EXPANDED = 6L << 30;
    private static final int MAX_FILES = 100000;

    private Resources() {}

    static void downloadAndInstall(File shared, String horizonCommit, LongConsumer progress) throws IOException {
        if (horizonCommit == null || !horizonCommit.matches("[0-9a-fA-F]{40}")) throw new IOException("неизвестный коммит Horizon в APK");
        String tag = "resources-horizon-" + horizonCommit.toLowerCase(Locale.ROOT);
        String base = "https://github.com/" + REPOSITORY + "/releases/download/" + tag + "/";
        final JSONObject manifest;
        try {
            manifest = new JSONObject(getText(base + "manifest.json", 1 << 20));
        } catch (org.json.JSONException e) {
            throw new IOException("не удалось прочитать manifest ресурсов", e);
        }
        if (!horizonCommit.equalsIgnoreCase(manifest.optString("horizon_commit"))) throw new IOException("ресурсы собраны для другого коммита Horizon");
        String version = manifest.optString("minecraft_version");
        if (!version.matches("[A-Za-z0-9._-]+")) throw new IOException("в manifest отсутствует версия Minecraft");
        int resourceSchema = manifest.optInt("resource_schema", -1);
        if (resourceSchema <= 0) throw new IOException("manifest не содержит корректную схему ресурсов");
        String filename = manifest.optString("file");
        String expectedHash = manifest.optString("sha256").toLowerCase(Locale.ROOT);
        long expectedSize = manifest.optLong("size", -1);
        if (!filename.equals("Horizon-" + horizonCommit + ".zip") || !expectedHash.matches("[0-9a-f]{64}")
                || expectedSize <= 0 || expectedSize > MAX_ARCHIVE) {
            throw new IOException("неверный manifest ресурсов");
        }

        File staging = new File(shared, "resources-download.part");
        File unpacked = new File(shared, "resources-install.tmp");
        delete(unpacked);
        if (!shared.isDirectory() && !shared.mkdirs()) throw new IOException("не создать " + shared);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HttpURLConnection connection = (HttpURLConnection) new URL(base + filename).openConnection();
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(60000);
            connection.setRequestProperty("User-Agent", "TNLOM-Android");
            try {
                int code = connection.getResponseCode();
                if (code != 200) throw new IOException("GitHub Release ответил HTTP " + code);
                long total = 0;
                try (InputStream raw = connection.getInputStream();
                     DigestInputStream in = new DigestInputStream(raw, digest);
                     OutputStream out = new FileOutputStream(staging)) {
                    byte[] buffer = new byte[1 << 16];
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        total += n;
                        if (total > expectedSize || total > MAX_ARCHIVE) throw new IOException("архив больше размера из manifest");
                        out.write(buffer, 0, n);
                        if (progress != null) progress.accept(total);
                    }
                }
                if (staging.length() != expectedSize) throw new IOException("размер ZIP не совпал с manifest");
                StringBuilder actual = new StringBuilder();
                for (byte b : digest.digest()) actual.append(String.format(Locale.ROOT, "%02x", b & 255));
                if (!actual.toString().equals(expectedHash)) throw new IOException("SHA-256 ZIP не совпал");
            } finally {
                connection.disconnect();
            }
            unpack(staging, unpacked, version);
            File fresh = new File(unpacked, version);
            File target = new File(shared, version);
            File backup = new File(shared, version + ".previous");
            delete(backup);
            if (target.exists() && !target.renameTo(backup)) throw new IOException("не сохранить старые ресурсы");
            if (!fresh.renameTo(target)) {
                if (backup.exists()) backup.renameTo(target);
                throw new IOException("не установить новые ресурсы");
            }
            delete(backup);
            try (FileOutputStream selected = new FileOutputStream(new File(shared, "current-version.txt"))) {
                selected.write(version.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("алгоритм проверки недоступен", e);
        } finally {
            staging.delete();
            delete(unpacked);
        }
    }

    private static String getText(String url, int max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "TNLOM-Android");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                    throw new IOException("Ресурсы для этого commit Horizon ещё не опубликованы (manifest: HTTP 404). "
                            + "Запусти Actions → prepare-and-publish-horizon-resources с тем же commit, "
                            + "что использован при сборке APK.");
                }
                throw new IOException("manifest недоступен: HTTP " + code);
            }
            try (InputStream in = c.getInputStream(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (out.size() + n > max) throw new IOException("manifest слишком большой");
                    out.write(buffer, 0, n);
                }
                return out.toString("UTF-8");
            }
        } finally { c.disconnect(); }
    }

    private static void unpack(File archive, File destination, String version) throws IOException {
        if (!destination.mkdirs() && !destination.isDirectory()) throw new IOException("не создать временную папку");
        String root = destination.getCanonicalPath() + File.separator;
        long expanded = 0;
        int files = 0;
        byte[] buffer = new byte[1 << 16];
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(archive))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File out = new File(destination, entry.getName());
                if (!out.getCanonicalPath().startsWith(root)) throw new IOException("небезопасный путь в ZIP");
                if (entry.isDirectory()) continue;
                if (++files > MAX_FILES) throw new IOException("слишком много файлов в ZIP");
                File parent = out.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("не создать папку ресурсов");
                try (OutputStream stream = new FileOutputStream(out)) {
                    for (int n; (n = zip.read(buffer)) != -1; ) {
                        expanded += n;
                        if (expanded > MAX_EXPANDED) throw new IOException("распакованный архив слишком большой");
                        stream.write(buffer, 0, n);
                    }
                }
            }
        }
        if (!new File(destination, version + "/horizon-resources.json").isFile())
            throw new IOException("в ZIP нет " + version + "/horizon-resources.json");
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
