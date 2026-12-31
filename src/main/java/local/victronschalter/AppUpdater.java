package local.victronschalter;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AppUpdater {
    static final int INSTALL_PERMISSION = 5;
    private static final String REPOSITORY = "kirschkern/victron-schalter";
    private static final String RELEASE_API = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    private static final Pattern APK_NAME = Pattern.compile("Inverter-Schalter-([1-9][0-9]{0,9})\\.apk");
    private static final long MAX_APK_BYTES = 64 * 1024 * 1024;
    private static final int MAX_RELEASE_CHARS = 256 * 1024;

    private record Release(URL downloadUrl, long versionCode, long size) {}

    private final MainActivity activity;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog progress;
    private Release permissionRelease;

    AppUpdater(MainActivity activity) {
        this.activity = activity;
    }

    void check() {
        if (progress != null || permissionRelease != null) return;

        showProgress("Suche nach einer neueren Version …");
        worker.execute(() -> {
            try {
                Release release = latestRelease();
                boolean newer = release.versionCode() > installedPackage().getLongVersionCode();
                complete(() -> {
                    if (newer) requestInstall(release);
                    else message("Du hast bereits die neueste Version.");
                });
            } catch (IOException | JSONException | PackageManager.NameNotFoundException ex) {
                complete(() -> message("Das aktuelle GitHub Release konnte nicht gelesen werden."));
            }
        });
    }

    private void requestInstall(Release release) {
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            download(release);
            return;
        }

        new AlertDialog.Builder(activity).setTitle("Installation erlauben")
                .setMessage("Erlaube dem Inverter-Schalter, Apps aus dieser Quelle zu installieren.")
                .setNegativeButton("Abbrechen", null)
                .setPositiveButton("Einstellungen", (dialog, which) -> {
                    try {
                        permissionRelease = release;
                        activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.fromParts("package", activity.getPackageName(), null)), INSTALL_PERMISSION);
                    } catch (ActivityNotFoundException | SecurityException ex) {
                        permissionRelease = null;
                        message("Die Android-Einstellung für die Installation konnte nicht geöffnet werden.");
                    }
                }).show();
    }

    void onInstallPermissionResult() {
        Release release = permissionRelease;
        permissionRelease = null;
        if (release == null) return;

        if (activity.getPackageManager().canRequestPackageInstalls()) download(release);
        else message("Android hat die Installation aus dieser Quelle nicht erlaubt.");
    }

    private void download(Release release) {
        showProgress("Update wird heruntergeladen …");
        worker.execute(() -> {
            try {
                downloadVerifiedApk(release);
                complete(this::openInstaller);
            } catch (IOException | PackageManager.NameNotFoundException ex) {
                complete(() -> message("Die APK konnte nicht geladen oder als passendes Update bestätigt werden."));
            }
        });
    }

    private static Release latestRelease() throws IOException, JSONException {
        HttpURLConnection connection = connect(new URL(RELEASE_API), "application/vnd.github+json");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("GitHub Release");

            try (InputStreamReader input = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                StringBuilder json = new StringBuilder();
                char[] buffer = new char[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (json.length() + count > MAX_RELEASE_CHARS) throw new IOException("Release zu groß");
                    json.append(buffer, 0, count);
                }
                return findApk(new JSONObject(json.toString()).getJSONArray("assets"));
            }
        } finally {
            connection.disconnect();
        }
    }

    // Der Dateiname enthält die interne Android-Versionsnummer (siehe README).
    private static Release findApk(JSONArray assets) throws IOException, JSONException {
        Release newest = null;
        for (int index = 0; index < assets.length(); index++) {
            JSONObject asset = assets.getJSONObject(index);
            String name = asset.optString("name");
            Matcher match = APK_NAME.matcher(name);
            if (!match.matches() || !"uploaded".equals(asset.optString("state"))) continue;

            long versionCode = Long.parseLong(match.group(1));
            long size = asset.optLong("size", 0);
            URL url = githubAssetUrl(asset.optString("browser_download_url"), name);
            if (url == null || size < 1 || size > MAX_APK_BYTES) continue;

            if (newest == null || versionCode > newest.versionCode()) newest = new Release(url, versionCode, size);
        }
        if (newest == null) throw new IOException("Keine Android-APK im Release");
        return newest;
    }

    private static URL githubAssetUrl(String value, String name) {
        try {
            URL url = new URL(value);
            if (!"https".equals(url.getProtocol()) || !"github.com".equalsIgnoreCase(url.getHost())
                    || url.getUserInfo() != null || !url.getPath().startsWith("/" + REPOSITORY + "/releases/download/")
                    || !url.getPath().endsWith("/" + name)) return null;
            return url;
        } catch (MalformedURLException ex) {
            return null;
        }
    }

    private void downloadVerifiedApk(Release release) throws IOException, PackageManager.NameNotFoundException {
        File temporary = File.createTempFile("update-", ".apk", activity.getCacheDir());
        try {
            downloadFile(release, temporary);
            checkApk(release, temporary);
            Files.move(temporary.toPath(), UpdateApkProvider.apkFile(activity).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private static void downloadFile(Release release, File destination) throws IOException {
        HttpURLConnection connection = connect(release.downloadUrl(), "application/octet-stream");
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("GitHub Download");
            try (InputStream input = connection.getInputStream(); OutputStream output = Files.newOutputStream(destination.toPath())) {
                byte[] buffer = new byte[8192];
                long received = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    received += count;
                    if (received > release.size() || Thread.currentThread().isInterrupted()) throw new IOException("APK abgebrochen");
                    output.write(buffer, 0, count);
                }
                if (received != release.size()) throw new IOException("APK unvollständig");
            }
        } finally {
            connection.disconnect();
        }
    }

    // Androids Paketverwaltung liest Version, Paketname und Signatur der heruntergeladenen APK.
    private void checkApk(Release release, File apk) throws IOException, PackageManager.NameNotFoundException {
        PackageInfo installed = installedPackage();
        PackageInfo downloaded = activity.getPackageManager().getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (downloaded == null || !installed.packageName.equals(downloaded.packageName)
                || downloaded.getLongVersionCode() != release.versionCode()
                || downloaded.getLongVersionCode() <= installed.getLongVersionCode()
                || downloaded.signingInfo == null || installed.signingInfo == null
                || !new HashSet<>(Arrays.asList(installed.signingInfo.getApkContentsSigners()))
                        .equals(new HashSet<>(Arrays.asList(downloaded.signingInfo.getApkContentsSigners())))) {
            throw new IOException("APK passt nicht zur installierten App");
        }
    }

    private PackageInfo installedPackage() throws PackageManager.NameNotFoundException {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
    }

    private static HttpURLConnection connect(URL url, String accept) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(15_000);
        connection.setReadTimeout(20_000);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("User-Agent", "Victron-Inverter-Schalter");
        return connection;
    }

    private void openInstaller() {
        Intent install = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(UpdateApkProvider.APK_URI, UpdateApkProvider.APK_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(install);
        } catch (ActivityNotFoundException | SecurityException ex) {
            message("Der Android-Installationsdialog konnte nicht geöffnet werden.");
        }
    }

    private void showProgress(String text) {
        progress = new AlertDialog.Builder(activity).setTitle("Aktualisieren")
                .setMessage(text).setCancelable(false).show();
    }

    private void complete(Runnable action) {
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed() || progress == null) return;
            progress.dismiss();
            progress = null;
            action.run();
        });
    }

    private void message(String text) {
        new AlertDialog.Builder(activity).setTitle("Aktualisieren").setMessage(text)
                .setPositiveButton("OK", null).show();
    }

    void dismiss() {
        worker.shutdownNow();
        if (progress != null) {
            progress.dismiss();
            progress = null;
        }
    }
}
