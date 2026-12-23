package io.heavyswag.music;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

final class DownloadQueue {
    enum State { QUEUED, RUNNING, CANCELLING, STOPPED, FAILED, DONE }

    static final class Job {
        final long account;
        final String key, title;
        final List<MusicApi.Track> tracks;
        volatile State state;
        volatile String message = "";
        volatile int completed;
        volatile int percent = -1;
        volatile String current = "";
        private Downloads.Transfer transfer;

        Job(long account, String key, String title, List<MusicApi.Track> tracks, State state) {
            this.account = account;
            this.key = key;
            this.title = title;
            this.tracks = Collections.unmodifiableList(new ArrayList<>(tracks));
            this.state = state;
        }

        boolean group() { return !key.startsWith("track:"); }

        boolean busy() {
            return state == State.QUEUED || state == State.RUNNING || state == State.CANCELLING;
        }

        int progress() {
            return tracks.isEmpty() ? 0 : Math.min(1000, (completed * 1000 + Math.max(0, percent) * 10) / tracks.size());
        }

        JSONObject toJson() throws JSONException {
            JSONArray entries = new JSONArray();
            for (MusicApi.Track track : tracks) entries.put(track.toJson(track.art));
            return new JSONObject().put("key", key).put("title", title).put("tracks", entries)
                .put("state", state.name()).put("message", message);
        }
    }

    private static DownloadQueue instance;
    private final MusicApi api;
    private final Downloads downloads;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Long, LinkedHashMap<String, Job>> accounts = new HashMap<>();
    private final CopyOnWriteArrayList<Runnable> observers = new CopyOnWriteArrayList<>();
    private final Runnable dispatch = () -> {
        for (Runnable observer : observers) observer.run();
    };
    private Job running;
    private long progressAt;

    static synchronized DownloadQueue get(Context context) {
        if (instance == null) instance = new DownloadQueue(context.getApplicationContext());
        return instance;
    }

    private DownloadQueue(Context context) {
        api = MusicApi.get(context);
        downloads = new Downloads(context);
    }

    void observe(Runnable observer) { observers.addIfAbsent(observer); }

    void forget(Runnable observer) { observers.remove(observer); }

    private void changed() {
        main.removeCallbacks(dispatch);
        main.post(dispatch);
    }

    private LinkedHashMap<String, Job> accountJobs(long account) {
        LinkedHashMap<String, Job> jobs = accounts.get(account);
        if (jobs != null) return jobs;
        jobs = new LinkedHashMap<>();
        downloads.discardInterruptedFiles(account);
        try {
            byte[] file = downloads.jobsFile(account).readFully();
            JSONArray rows = new JSONArray(new String(file, StandardCharsets.UTF_8));
            for (int index = 0; index < rows.length(); index++) {
                JSONObject row = rows.getJSONObject(index);
                String key = row.getString("key");
                JSONArray entries = row.getJSONArray("tracks");
                List<MusicApi.Track> tracks = new ArrayList<>();
                for (int i = 0; i < entries.length(); i++) tracks.add(new MusicApi.Track(entries.getJSONObject(i)));
                Job job = new Job(account, key, row.getString("title"), tracks, State.valueOf(row.getString("state")));
                job.message = row.optString("message");
                if (job.busy()) {
                    job.state = State.STOPPED;
                    job.message = "Загрузка прервана. Можно продолжить.";
                }
                jobs.put(key, job);
            }
        } catch (FileNotFoundException empty) {
            // This account has not queued any downloads yet.
        } catch (IOException | JSONException | IllegalArgumentException invalid) {
            android.util.Log.w("DownloadQueue", "Cannot read download queue", invalid);
        }
        accounts.put(account, jobs);
        return jobs;
    }

    private void persist(long account) throws IOException {
        AtomicFile file = downloads.jobsFile(account);
        downloads.prepare(account);
        byte[] bytes;
        try {
            JSONArray rows = new JSONArray();
            for (Job job : accountJobs(account).values()) rows.put(job.toJson());
            bytes = rows.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException invalid) {
            throw new IOException("Не удалось записать очередь загрузок.", invalid);
        }
        FileOutputStream output = file.startWrite();
        try {
            output.write(bytes);
            file.finishWrite(output);
        } catch (IOException error) {
            file.failWrite(output);
            throw error;
        }
    }

    private void persistQuietly(long account) {
        try {
            persist(account);
        } catch (IOException error) {
            android.util.Log.w("DownloadQueue", "Cannot save download queue", error);
        }
    }

    synchronized boolean enqueue(long account, String key, String title, List<MusicApi.Track> tracks) throws IOException {
        if (tracks.isEmpty()) return false;
        LinkedHashMap<String, Job> jobs = accountJobs(account);
        Job previous = jobs.get(key);
        if (previous != null && previous.busy()) return false;
        Map<Long, MusicApi.Track> unique = new LinkedHashMap<>();
        for (MusicApi.Track track : tracks) unique.putIfAbsent(track.id, track);
        Job job = new Job(account, key, title, new ArrayList<>(unique.values()), State.QUEUED);
        jobs.put(key, job);
        try {
            persist(account);
        } catch (IOException error) {
            if (previous == null) jobs.remove(key);
            else jobs.put(key, previous);
            throw error;
        }
        changed();
        return true;
    }

    synchronized void cancel(Job job) {
        if (accountJobs(job.account).get(job.key) != job || !job.busy() || job.state == State.CANCELLING) return;
        job.state = job == running ? State.CANCELLING : State.STOPPED;
        job.message = "Загрузка отменена.";
        if (job.transfer != null) job.transfer.cancel();
        // A queued item may already be waiting on the disk worker. It must observe the new state.
        persistQuietly(job.account);
        changed();
    }

    synchronized void cancelAccount(long account) {
        for (Job job : accountJobs(account).values()) {
            if (job.busy()) cancel(job);
        }
    }

    synchronized void dismiss(Job job) {
        LinkedHashMap<String, Job> jobs = accountJobs(job.account);
        if (jobs.get(job.key) != job || job.busy()) return;
        jobs.remove(job.key);
        persistQuietly(job.account);
        changed();
    }

    synchronized List<Job> jobs(long account) { return new ArrayList<>(accountJobs(account).values()); }

    synchronized Job active() { return running; }

    synchronized boolean hasWork() {
        if (running != null) return true;
        MusicApi.User user = api.user;
        if (user == null) return false;
        for (Job job : accountJobs(user.id).values()) if (job.state == State.QUEUED) return true;
        return false;
    }

    synchronized void start() {
        MusicApi.User user = api.user;
        if (running != null || user == null) return;
        for (Job job : accountJobs(user.id).values()) {
            if (job.state != State.QUEUED) continue;
            running = job;
            job.state = State.RUNNING;
            job.transfer = new Downloads.Transfer((bytes, length) -> update(job, bytes, length));
            persistQuietly(job.account);
            changed();
            Downloads.execute(() -> transfer(job));
            return;
        }
    }

    private void update(Job job, long bytes, long length) {
        job.percent = length > 0 ? (int)Math.min(100, bytes * 100 / length) : -1;
        long now = SystemClock.elapsedRealtime();
        if (now - progressAt >= 250 || (length > 0 && bytes == length)) {
            progressAt = now;
            changed();
        }
    }

    private void transfer(Job job) {
        Exception error = null;
        try {
            for (MusicApi.Track track : job.tracks)
                if (downloads.available(job.account, track.id) != null) job.completed++;
            for (MusicApi.Track track : job.tracks) {
                job.transfer.check();
                if (downloads.available(job.account, track.id) != null) continue;
                job.current = track.title;
                job.percent = -1;
                changed();
                downloads.save(api, job.account, track, job.transfer);
                job.completed++;
                job.percent = -1;
                changed();
            }
        } catch (Exception failure) {
            error = failure;
        } finally {
            finish(job, error);
        }
    }

    private synchronized void finish(Job job, Exception failure) {
        if (job.state == State.CANCELLING) job.state = State.STOPPED;
        else if (failure != null) {
            job.state = State.FAILED;
            job.message = MusicApi.explain(failure);
        } else {
            job.state = State.DONE;
            job.message = "";
            if (!job.group()) accountJobs(job.account).remove(job.key);
        }
        job.current = "";
        job.transfer = null;
        running = null;
        persistQuietly(job.account);
        changed();
        start();
    }

    List<MusicApi.Track> savedTracks(Job job) {
        Map<Long, MusicApi.Track> existing = new HashMap<>();
        for (MusicApi.Track track : downloads.tracks(job.account)) existing.put(track.id, track);
        List<MusicApi.Track> result = new ArrayList<>();
        for (MusicApi.Track track : job.tracks) {
            MusicApi.Track local = existing.get(track.id);
            if (local != null) result.add(local);
        }
        return result;
    }
}
