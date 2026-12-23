package io.heavyswag.music;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class Downloads {
    static final String COVER_PREFIX = "download-cover:";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private final File root;

    Downloads(Context context) {
        root = new File(context.getFilesDir(), "downloads");
    }

    private File directory(long account) { return new File(root, Long.toString(account)); }

    AtomicFile jobsFile(long account) { return new AtomicFile(new File(directory(account), "jobs.json")); }

    void prepare(long account) throws IOException {
        File folder = directory(account);
        if (!folder.mkdirs() && !folder.isDirectory()) throw new IOException("Недоступно хранилище загрузок.");
    }

    long bytes(long account) {
        File[] files = directory(account).listFiles((folder, name) -> name.endsWith(".audio") || name.endsWith(".jpg"));
        long bytes = 0;
        if (files != null) for (File file : files) bytes += file.length();
        return bytes;
    }

    void discardInterruptedFiles(long account) {
        File[] files = directory(account).listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".part")) file.delete();
            else if ((name.endsWith(".audio") || name.endsWith(".jpg")) &&
                    !new File(directory(account), name.substring(0, name.lastIndexOf('.')) + ".json").isFile()) {
                file.delete();
            }
        }
    }

    private File audio(long account, long id) { return new File(directory(account), id + ".audio"); }
    private File cover(long account, long id) { return new File(directory(account), id + ".jpg"); }

    File available(long account, long id) {
        if (account <= 0 || id <= 0) return null;
        File file = audio(account, id);
        return file.isFile() && file.length() > 0 && metadata(account, id).getBaseFile().isFile() ? file : null;
    }

    private AtomicFile metadata(long account, long id) {
        return new AtomicFile(new File(directory(account), id + ".json"));
    }

    static void execute(Runnable job) { WORKER.execute(job); }

    static final class Transfer {
        interface Progress { void update(long bytes, long length); }
        private final Progress progress;
        private volatile boolean cancelled;
        private HttpURLConnection connection;

        Transfer(Progress progress) { this.progress = progress; }

        synchronized void attach(HttpURLConnection value) throws IOException {
            check();
            connection = value;
        }

        synchronized void detach(HttpURLConnection value) {
            if (connection == value) connection = null;
        }

        synchronized void cancel() {
            cancelled = true;
            HttpURLConnection open = connection;
            if (open != null) new Thread(open::disconnect, "cancel-download").start();
        }

        void check() throws IOException {
            if (cancelled) throw new java.io.InterruptedIOException("Загрузка отменена.");
        }

        void progress(long bytes, long length) { progress.update(bytes, length); }
    }

    void save(MusicApi api, long account, MusicApi.Track track, Transfer transfer) throws IOException, JSONException {
        transfer.check();
        if (available(account, track.id) != null) return;
        File folder = directory(account);
        prepare(account);
        File partial = new File(folder, track.id + ".part");
        boolean published = false;
        try {
            try (FileOutputStream output = new FileOutputStream(partial)) {
                api.download(account, track, output, transfer);
                output.getFD().sync();
            }
            transfer.check();
            String art = saveCover(api, account, track, transfer) ? COVER_PREFIX + track.id : "";
            transfer.check();
            if (api.user == null || api.user.id != account)
                throw new MusicApi.Failure(401, "Аккаунт изменился во время загрузки.");
            if (!partial.renameTo(audio(account, track.id))) throw new IOException("Не удалось сохранить аудио.");
            JSONObject contents = track.toJson(art);
            AtomicFile index = metadata(account, track.id);
            FileOutputStream output = index.startWrite();
            try {
                output.write(contents.toString().getBytes(StandardCharsets.UTF_8));
                index.finishWrite(output);
                published = true;
            } catch (IOException error) {
                index.failWrite(output);
                throw error;
            }
        } finally {
            partial.delete();
            if (!published && available(account, track.id) == null) {
                audio(account, track.id).delete();
                cover(account, track.id).delete();
            }
        }
    }

    private boolean saveCover(MusicApi api, long account, MusicApi.Track track, Transfer transfer) {
        File file = cover(account, track.id);
        try {
            Bitmap artwork = api.artwork(track.art, 512, transfer);
            if (artwork == null) return false;
            try (FileOutputStream output = new FileOutputStream(file)) {
                if (artwork.compress(Bitmap.CompressFormat.JPEG, 86, output)) return true;
            }
        } catch (IOException ignored) {}
        file.delete();
        return false;
    }

    Bitmap artwork(long account, String marker, int edge) {
        if (account <= 0) return null;
        try {
            long id = Long.parseLong(marker.substring(COVER_PREFIX.length()));
            File file = cover(account, id);
            if (id <= 0 || !file.isFile()) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = Math.max(1, Integer.highestOneBit(512 / edge));
            return BitmapFactory.decodeFile(file.getPath(), options);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    List<MusicApi.Track> tracks(long account) {
        List<MusicApi.Track> result = new ArrayList<>();
        File[] entries = directory(account).listFiles((folder, name) -> name.matches("\\d+\\.json"));
        if (entries == null) return result;
        Arrays.sort(entries, Comparator.comparingLong(File::lastModified).reversed());
        for (File entry : entries) {
            try {
                long id = Long.parseLong(entry.getName().substring(0, entry.getName().length() - 5));
                if (available(account, id) == null) continue;
                MusicApi.Track track = new MusicApi.Track(new JSONObject(
                    new String(metadata(account, id).readFully(), StandardCharsets.UTF_8)));
                if (track.id == id) result.add(track);
            } catch (IOException | JSONException | NumberFormatException ignored) {}
        }
        return result;
    }

    void remove(long account, long id) throws IOException {
        File file = audio(account, id);
        if (file.exists() && !file.delete()) throw new IOException("Не удалось удалить загрузку.");
        metadata(account, id).delete();
        cover(account, id).delete();
    }
}
