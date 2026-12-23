package io.heavyswag.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.Equalizer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntUnaryOperator;

public final class PlaybackService extends Service {
    enum Repeat { OFF, QUEUE, TRACK }
    private static final String CHANNEL = "playback";
    private static final int NOTIFICATION = 101;
    private static final int PRELOAD_LIMIT = 3;
    private static final String TOGGLE = "io.heavyswag.music.TOGGLE";
    private static final String NEXT = "io.heavyswag.music.NEXT";
    private static final String PREVIOUS = "io.heavyswag.music.PREVIOUS";
    private static final String STOP = "io.heavyswag.music.STOP";

    final class LocalBinder extends Binder {
        PlaybackService player() { return PlaybackService.this; }
    }

    interface Listener {
        void changed();
        void positionChanged();
        void failed(String message);
    }

    private final LocalBinder binder = new LocalBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService recommendations = Executors.newSingleThreadExecutor();
    private final Random random = new Random();
    private final List<Integer> trail = new ArrayList<>();
    private final List<Integer> shuffledPlan = new ArrayList<>(PRELOAD_LIMIT);
    private final List<Integer> priority = new ArrayList<>();
    private final List<Integer> deferred = new ArrayList<>();
    private final List<Long> recent = new ArrayList<>();
    private final Map<Long, NextMedia> upcoming = new LinkedHashMap<>();
    private final AudioAttributes attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private final BroadcastReceiver headphones = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { pause(); }
    };
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (playing()) {
                sample(position());
                if (SystemClock.elapsedRealtime() - lastSnapshot >= 5000) savePlayback();
                updateCrossfade();
            }
            if (listener != null) listener.positionChanged();
            main.postDelayed(this, fadePlayer == null ? 250 : 45);
        }
    };

    private MusicApi api;
    private Downloads downloads;
    private PlayerPreferences preferences;
    private PlaybackMemory memory;
    private MediaSession session;
    private MediaPlayer media;
    private Equalizer equalizer;
    private AudioManager audioManager;
    private AudioFocusRequest focus;
    private PendingIntent openApp;
    private Listener listener;
    private List<MusicApi.Track> tracks = Collections.emptyList();
    private int index = -1;
    private WaveBatch waveBatch;
    private MediaPlayer albumNext, fadePlayer;
    private long fadeStarted, lastSnapshot;
    private int fadeLength, savedPosition, savedDuration;
    private boolean restoringPosition, seekingPosition;
    private boolean albumQueue;
    private boolean prepared, preparing, playWhenReady, resumeOnFocus, isWave, shuffle;
    private Repeat repeat = Repeat.OFF;
    private boolean foreground, recorded;
    private boolean downloadedQueue, localTrack;
    private boolean equalizerUnavailable;
    private boolean promotedPreload;
    private Attempt attempt;
    private String source;
    private long account;

    @Override public void onCreate() {
        super.onCreate();
        api = MusicApi.get(this);
        downloads = new Downloads(this);
        preferences = new PlayerPreferences(this);
        memory = new PlaybackMemory(this);
        audioManager = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener(this::focusChanged, main).build();
        session = new MediaSession(this, "HeavySwagMusic");
        openApp = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        session.setSessionActivity(openApp);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(false); }
            @Override public void onSkipToPrevious() { previous(); }
            @Override public void onSeekTo(long position) { seek((int) position); }
            @Override public void onStop() { clear(); }
        }, main);
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Воспроизведение", NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(headphones, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(headphones, filter);
        main.post(tick);
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (TOGGLE.equals(action)) toggle();
        else if (NEXT.equals(action)) next(false);
        else if (PREVIOUS.equals(action)) previous();
        else if (STOP.equals(action)) clear();
        return START_NOT_STICKY;
    }

    void observe(Listener listener) {
        this.listener = listener;
        if (listener != null) listener.changed();
    }

    List<MusicApi.Track> queue() { return new ArrayList<>(tracks); }
    int selectedIndex() { return index; }
    MusicApi.Track selected() { return index < 0 ? null : tracks.get(index); }
    int duration() { return prepared ? Math.max(0, media.getDuration()) : savedDuration; }
    int position() { return prepared && !restoringPosition && !seekingPosition ? media.getCurrentPosition() : savedPosition; }
    boolean playing() { return prepared && media.isPlaying(); }
    boolean loading() { return playWhenReady && (preparing || (!playing() && (seekingPosition || waitingForWave()))); }
    boolean shuffling() { return shuffle; }
    Repeat repeatMode() { return repeat; }
    boolean waveQueue() { return isWave && selected() != null; }

    void playQueue(List<MusicApi.Track> list, int selected, boolean wave, boolean offline, boolean album) {
        MusicApi.User user = api.user;
        if (user == null || selected < 0 || selected >= list.size()) return;
        finish("skip");
        discardNext();
        shuffledPlan.clear();
        priority.clear();
        deferred.clear();
        tracks = new ArrayList<>(list);
        isWave = wave;
        downloadedQueue = offline;
        albumQueue = album;
        account = user.id;
        trail.clear();
        recent.clear();
        select(selected, wave ? "recommendation" : "manual");
    }

    void restorePlayback() {
        MusicApi.User current = api.user;
        if (current == null || selected() != null) return;
        PlaybackMemory.Snapshot snapshot = memory.read(current.id, api);
        if (snapshot == null) return;
        account = current.id;
        tracks = snapshot.queue;
        index = snapshot.index;
        isWave = snapshot.wave;
        downloadedQueue = snapshot.offline;
        albumQueue = snapshot.album;
        shuffle = snapshot.shuffle;
        repeat = snapshot.repeat;
        trail.addAll(snapshot.trail);
        if (trail.isEmpty()) trail.add(index);
        for (int row : trail) recent.add(tracks.get(row).id);
        priority.addAll(snapshot.priority);
        deferred.addAll(snapshot.deferred);
        savedPosition = snapshot.position;
        savedDuration = snapshot.duration;
        restoringPosition = true;
        source = isWave ? "recommendation" : "manual";
        session.setActive(true);
        publishTrack(selected(), savedDuration);
        changed();
    }

    private void savePlayback() {
        if (selected() == null || !isCurrentAccount(account)) return;
        try {
            memory.save(account, tracks, new JSONObject().put("index", index)
                .put("position", position()).put("duration", duration())
                .put("trail", new JSONArray(trail.subList(Math.max(0, trail.size() - 100), trail.size())))
                .put("priority", new JSONArray(priority)).put("deferred", new JSONArray(deferred))
                .put("wave", isWave).put("offline", downloadedQueue)
                .put("album", albumQueue).put("shuffle", shuffle).put("repeat", repeat.name()));
            lastSnapshot = SystemClock.elapsedRealtime();
        } catch (JSONException invalid) {
            android.util.Log.w("PlaybackService", "Cannot save playback state", invalid);
        }
    }

    void selectFromQueue(int row) {
        if (row < 0 || row >= tracks.size()) return;
        if (row == index) {
            toggle();
            return;
        }
        finish("skip");
        select(row, isWave ? "recommendation" : "manual");
    }

    boolean enqueueTrack(MusicApi.Track track, boolean next) {
        MusicApi.User user = api.user;
        if (user == null || ((downloadedQueue || !api.hasNetwork()) &&
                downloads.available(user.id, track.id) == null)) return false;
        if (selected() == null) {
            tracks = new ArrayList<>(Collections.singletonList(track));
            account = user.id;
            downloadedQueue = !api.hasNetwork();
            albumQueue = isWave = false;
            select(0, "manual", false);
            return true;
        }
        int row = next ? index + 1 : tracks.size();
        List<MusicApi.Track> updated = new ArrayList<>(tracks);
        updated.add(row, track);
        replaceQueue(updated, old -> old >= row ? old + 1 : old);
        if (next) priority.add(0, row);
        else deferred.add(row);
        queueEdited();
        return true;
    }

    void moveQueueTrack(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= tracks.size() || to >= tracks.size()) return;
        List<MusicApi.Track> updated = new ArrayList<>(tracks);
        updated.add(to, updated.remove(from));
        replaceQueue(updated, row -> {
            if (row == from) return to;
            if (from < row && row <= to) return row - 1;
            if (to <= row && row < from) return row + 1;
            return row;
        });
        priority.clear();
        deferred.clear();
        for (int row = index + 1; row < tracks.size(); row++) priority.add(row);
        queueEdited();
    }

    void removeQueueTrack(int row) {
        if (row < 0 || row >= tracks.size()) return;
        if (tracks.size() == 1) { clear(); return; }
        boolean current = index == row;
        boolean continuePlayback = playWhenReady;
        if (current) finish("skip");
        List<MusicApi.Track> updated = new ArrayList<>(tracks);
        updated.remove(row);
        replaceQueue(updated, old -> old == row ? -1 : old > row ? old - 1 : old);
        if (current) select(Math.min(row, tracks.size() - 1), isWave ? "recommendation" : "manual", continuePlayback);
        else queueEdited();
    }

    private void replaceQueue(List<MusicApi.Track> updated, IntUnaryOperator remap) {
        tracks = updated;
        index = remap.applyAsInt(index);
        trail.replaceAll(remap::applyAsInt);
        trail.removeIf(row -> row < 0);
        priority.replaceAll(remap::applyAsInt);
        priority.removeIf(row -> row < 0);
        deferred.replaceAll(remap::applyAsInt);
        deferred.removeIf(row -> row < 0);
        shuffledPlan.clear();
        discardNext();
    }

    private void queueEdited() {
        changed();
        prepareNext();
    }

    private void select(int row, String source) {
        select(row, source, true);
    }

    private void select(int row, String source, boolean start) {
        MusicApi.Track track = tracks.get(row);
        File saved = downloads.available(account, track.id);
        NextMedia preload = takePreload(track, saved);
        cancelCrossfade(preload != null && preload.player == fadePlayer);
        unlinkAlbumNext();
        if (waitingForWave()) cancelWaveBatch();
        if (!shuffledPlan.isEmpty() && shuffledPlan.get(0) == row) shuffledPlan.remove(0);
        else shuffledPlan.clear();
        releaseMedia();
        savedPosition = savedDuration = 0;
        restoringPosition = seekingPosition = false;
        if (shuffle && repeat == Repeat.QUEUE && trail.contains(row)) trail.clear();
        index = row;
        priority.remove(Integer.valueOf(row));
        deferred.remove(Integer.valueOf(row));
        trail.add(row);
        localTrack = saved != null;
        recent.add(track.id);
        if (recent.size() > 100) recent.remove(0);
        recorded = false;
        this.source = source;
        playWhenReady = start;
        preparing = true;
        resumeOnFocus = false;
        session.setActive(true);
        publishTrack(track, 0);
        changed();
        if (preload != null) {
            media = preload.player;
            promotedPreload = true;
        }
        try {
            if (start) makeForeground();
            if (preload != null) {
                if (preload.ready) onPrepared(media);
            } else {
                prepareSelected(track, saved);
            }
        } catch (Exception error) {
            fail("Не удалось открыть аудио. " + MusicApi.explain(error));
        }
    }

    private void publishTrack(MusicApi.Track track, long duration) {
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, duration).build());
    }

    private void prepareSelected(MusicApi.Track track, File saved) throws IOException {
        media = new MediaPlayer();
        preparing = true;
        prepareMedia(media, track, saved);
    }

    private void prepareMedia(MediaPlayer player, MusicApi.Track track, File saved) throws IOException {
        player.setAudioAttributes(attributes);
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        player.setOnPreparedListener(this::onPrepared);
        player.setOnSeekCompleteListener(seeked -> {
            if (seeked != media || !seekingPosition) return;
            seekingPosition = false;
            if (playWhenReady) resume();
            else changed();
        });
        player.setOnCompletionListener(ended -> {
            if (ended != media) return;
            finish("ended");
            if (playWhenReady) next(true);
        });
        player.setOnErrorListener((failed, what, extra) -> {
            NextMedia preload = findPreload(failed);
            if (preload != null) {
                if (failed == fadePlayer) cancelCrossfade(false);
                else {
                    if (failed == albumNext) unlinkAlbumNext();
                    preload.release();
                }
            } else if (failed == media) {
                if (promotedPreload) retrySelected();
                else fail("Не удалось воспроизвести трек. Проверь доступ к серверу или войди снова.");
            }
            return true;
        });
        if (saved != null) {
            try (FileInputStream audio = new FileInputStream(saved)) {
                player.setDataSource(audio.getFD());
            }
        } else {
            if (downloadedQueue) throw new MusicApi.Failure(0, "Файл удалён с устройства.");
            player.setDataSource(this, Uri.parse(MusicApi.ORIGIN + track.stream), api.mediaHeaders(track.stream));
        }
        player.prepareAsync();
    }

    private void onPrepared(MediaPlayer player) {
        NextMedia preload = findPreload(player);
        if (preload != null) {
            preload.ready = true;
            linkAlbumNext();
            return;
        }
        if (player != media) return;
        preparing = false;
        prepared = true;
        if (restoringPosition) {
            restoringPosition = false;
            if (savedPosition > 0 && savedPosition < duration()) {
                seekingPosition = true;
                media.seekTo(savedPosition, MediaPlayer.SEEK_CLOSEST);
            }
        }
        applySound();
        publishTrack(selected(), duration());
        if (playWhenReady && !seekingPosition) resume();
        else changed();
    }

    private void retrySelected() {
        releaseMedia();
        try {
            MusicApi.Track track = selected();
            File saved = downloads.available(account, track.id);
            localTrack = saved != null;
            prepareSelected(track, saved);
            changed();
        } catch (Exception error) {
            fail("Не удалось открыть аудио. " + MusicApi.explain(error));
        }
    }

    void seek(int milliseconds) {
        if (restoringPosition && savedDuration > 0) {
            savedPosition = Math.max(0, Math.min(milliseconds, savedDuration));
            changed();
            return;
        }
        if (!prepared || seekingPosition) return;
        cancelCrossfade(false);
        if (attempt != null) attempt.point = -1;
        savedPosition = Math.max(0, Math.min(milliseconds, duration()));
        seekingPosition = true;
        media.seekTo(savedPosition, MediaPlayer.SEEK_CLOSEST);
        changed();
    }

    void toggle() {
        if (playing() || loading()) pause();
        else resume();
    }

    private void resume() {
        if (selected() == null) return;
        if (seekingPosition) {
            playWhenReady = true;
            return;
        }
        if (!prepared && !preparing) {
            if (restoringPosition) {
                try {
                    playWhenReady = true;
                    File saved = downloads.available(account, selected().id);
                    localTrack = saved != null;
                    makeForeground();
                    prepareSelected(selected(), saved);
                    changed();
                } catch (Exception error) {
                    fail("Не удалось открыть аудио. " + MusicApi.explain(error));
                }
                return;
            }
            if (!trail.isEmpty()) trail.remove(trail.size() - 1);
            select(index, source);
            return;
        }
        try {
            playWhenReady = true;
            makeForeground();
            if (prepared) {
                if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    fail("Другое приложение сейчас использует звук.");
                    return;
                }
                if (attempt == null) attempt = new Attempt();
                media.start();
                promotedPreload = false;
                main.post(this::prepareNext);
                if (!recorded && !localTrack) {
                    recorded = true;
                    long track = selected().id;
                    async(() -> api.played(track));
                }
            }
            changed();
        } catch (IllegalStateException | SecurityException error) {
            if (promotedPreload) retrySelected();
            else fail("Android не смог запустить аудио. Попробуй запустить трек из приложения.");
        }
    }

    private void pause() {
        resumeOnFocus = false;
        pauseAudio();
        audioManager.abandonAudioFocusRequest(focus);
    }

    private void pauseAudio() {
        if (playing()) {
            sample(position());
            media.pause();
        }
        playWhenReady = false;
        discardNext();
        if (attempt != null) {
            attempt.point = -1;
            send("progress");
        }
        if (foreground) {
            stopForeground(STOP_FOREGROUND_DETACH);
            foreground = false;
        }
        changed();
    }

    private void focusChanged(int event) {
        if (event == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT || event == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            resumeOnFocus = playing() || loading();
            pauseAudio();
        } else if (event == AudioManager.AUDIOFOCUS_GAIN && resumeOnFocus) {
            resumeOnFocus = false;
            resume();
        } else if (event == AudioManager.AUDIOFOCUS_LOSS) {
            pause();
        }
    }

    void shuffle() {
        shuffle = !shuffle;
        shuffledPlan.clear();
        if (!waitingForWave()) discardNext();
        trail.clear();
        if (index >= 0) trail.add(index);
        changed();
        prepareNext();
    }

    void repeat() {
        switch (repeat) {
            case OFF: repeat = Repeat.QUEUE; break;
            case QUEUE: repeat = Repeat.TRACK; break;
            default: repeat = Repeat.OFF;
        }
        shuffledPlan.clear();
        if (!waitingForWave()) discardNext();
        changed();
        prepareNext();
    }

    void previous() { previous(true); }

    void previousTrack() { previous(false); }

    private void previous(boolean restartCurrent) {
        if (index < 0) return;
        if (restartCurrent && position() > 3000) {
            seek(0);
            return;
        }
        int previous = trail.size() > 1 ? trail.get(trail.size() - 2) : index - 1;
        if (previous < 0 && repeat == Repeat.QUEUE) previous = tracks.size() - 1;
        if (previous < 0) {
            seek(0);
            return;
        }
        finish("skip");
        if (trail.size() > 1) {
            trail.remove(trail.size() - 1);
            trail.remove(trail.size() - 1);
        } else trail.clear();
        select(previous, isWave ? "recommendation" : "manual");
    }

    void next(boolean automatic) {
        if (index < 0) return;
        if (automatic && repeat == Repeat.TRACK) {
            if (!trail.isEmpty()) trail.remove(trail.size() - 1);
            select(index, "automatic");
            return;
        }
        int next = nextIndex();
        if (next >= 0) {
            if (!automatic) finish("skip");
            select(next, isWave ? "recommendation" : automatic ? "automatic" : "manual");
        } else if (canContinue(automatic)) {
            advanceWave(automatic);
        } else if (automatic) {
            pause();
        }
    }

    private int nextIndex() {
        if (!shuffle) return index + 1 < tracks.size() ? index + 1 : repeat == Repeat.QUEUE ? 0 : -1;
        fillShuffledPlan();
        return shuffledPlan.isEmpty() ? -1 : shuffledPlan.get(0);
    }

    private void fillShuffledPlan() {
        Set<Integer> visited = new HashSet<>(trail);
        int last = index;
        for (int row : shuffledPlan) {
            if (!visited.add(row)) {
                visited.clear();
                visited.add(row);
            }
            last = row;
        }
        while (shuffledPlan.size() < Math.min(PRELOAD_LIMIT, tracks.size())) {
            List<Integer> choices = new ArrayList<>();
            for (int row = 0; row < tracks.size(); row++) if (!visited.contains(row)) choices.add(row);
            if (choices.isEmpty() && repeat == Repeat.QUEUE) {
                for (int row = 0; row < tracks.size(); row++) if (row != last || tracks.size() == 1) choices.add(row);
                visited.clear();
            }
            if (choices.isEmpty()) return;
            Integer ordered = null;
            for (int row : priority) {
                if (choices.contains(row)) { ordered = row; break; }
            }
            if (ordered == null) {
                List<Integer> ordinary = new ArrayList<>(choices);
                ordinary.removeAll(deferred);
                if (!ordinary.isEmpty()) choices = ordinary;
                else for (int row : deferred) {
                    if (choices.contains(row)) { ordered = row; break; }
                }
            }
            last = ordered == null ? choices.get(random.nextInt(choices.size())) : ordered;
            shuffledPlan.add(last);
            visited.add(last);
        }
    }

    private boolean canContinue(boolean automatic) {
        return !downloadedQueue && (isWave || (automatic && preferences.autoplay(account)));
    }

    private static final class NextMedia {
        final boolean local;
        MediaPlayer player;
        boolean ready;

        NextMedia(boolean local) {
            this.local = local;
        }

        void release() {
            if (player != null) player.release();
            player = null;
        }
    }

    private void prepareNext() {
        if (repeat == Repeat.TRACK || !playing() || !isCurrentAccount(account)) return;
        Map<Long, MusicApi.Track> wanted = new LinkedHashMap<>();
        if (shuffle) {
            fillShuffledPlan();
            for (int row : shuffledPlan) wanted.put(tracks.get(row).id, tracks.get(row));
        } else {
            for (int step = 1; step <= Math.min(PRELOAD_LIMIT, tracks.size()); step++) {
                int row = index + step;
                if (row >= tracks.size() && repeat != Repeat.QUEUE) break;
                MusicApi.Track track = tracks.get(row % tracks.size());
                wanted.put(track.id, track);
            }
        }
        if (wanted.size() < PRELOAD_LIMIT && repeat != Repeat.QUEUE && canContinue(true)) {
            if (waveBatch == null) requestWave(wanted.keySet());
            else if (waveBatch.tracks != null) {
                for (MusicApi.Track track : waveBatch.tracks) {
                    wanted.putIfAbsent(track.id, track);
                    if (wanted.size() == PRELOAD_LIMIT) break;
                }
            }
        } else if (waveBatch != null && !waitingForWave() && !canContinue(true)) {
            cancelWaveBatch();
        }
        Iterator<Map.Entry<Long, NextMedia>> entries = upcoming.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Long, NextMedia> entry = entries.next();
            if (wanted.containsKey(entry.getKey())) continue;
            entry.getValue().release();
            entries.remove();
        }
        for (MusicApi.Track track : wanted.values()) if (!upcoming.containsKey(track.id)) preload(track);
        linkAlbumNext();
    }

    private void linkAlbumNext() {
        if (!albumQueue || isWave || shuffle || repeat == Repeat.TRACK || !playing() || index + 1 >= tracks.size()) return;
        NextMedia next = upcoming.get(tracks.get(index + 1).id);
        if (next == null || !next.ready || next.player == albumNext) return;
        try {
            setVolume(next.player, 1f);
            media.setNextMediaPlayer(next.player);
            albumNext = next.player;
        } catch (IllegalStateException | IllegalArgumentException ignored) {
            // The completion callback can still use the regular prepared-player handoff.
        }
    }

    private void unlinkAlbumNext() {
        if (albumNext == null) return;
        try {
            if (media != null) media.setNextMediaPlayer(null);
        } catch (IllegalStateException ignored) {}
        albumNext = null;
    }

    private void updateCrossfade() {
        int seconds = preferences.crossfade();
        if (!isWave || repeat == Repeat.TRACK || seconds == 0 || seekingPosition) {
            cancelCrossfade(false);
            return;
        }
        if (fadePlayer == null) {
            int remaining = duration() - position();
            if (remaining > seconds * 1000 || remaining < 250) return;
            int row = nextIndex();
            MusicApi.Track track = row >= 0 ? tracks.get(row)
                : waveBatch != null && waveBatch.tracks != null && !waveBatch.tracks.isEmpty()
                    ? waveBatch.tracks.get(0) : null;
            if (track == null || track.id == selected().id) return;
            NextMedia next = upcoming.get(track.id);
            if (next == null || !next.ready) return;
            try {
                int length = Math.min(seconds * 1000, Math.min(duration(), next.player.getDuration()) / 2);
                if (length < 250 || remaining > length) return;
                setVolume(next.player, 0);
                next.player.start();
                fadePlayer = next.player;
                fadeStarted = SystemClock.elapsedRealtime();
                fadeLength = remaining;
            } catch (IllegalStateException invalid) {
                next.release();
                return;
            }
        }
        float mix = fadeMix();
        setVolume(media, 1f - mix);
        setVolume(fadePlayer, mix);
    }

    private float fadeMix() {
        return Math.min(1f, (SystemClock.elapsedRealtime() - fadeStarted) / (float) fadeLength);
    }

    private void cancelCrossfade(boolean promote) {
        if (fadePlayer == null) return;
        MediaPlayer fading = fadePlayer;
        fadePlayer = null;
        if (!promote) {
            NextMedia preload = findPreload(fading);
            if (preload != null) {
                upcoming.values().remove(preload);
                preload.release();
            }
            if (prepared) setVolume(media, 1f);
        }
    }

    void crossfadeChanged() {
        if (preferences.crossfade() == 0) {
            cancelCrossfade(false);
            if (playing()) prepareNext();
        }
    }

    private void preload(MusicApi.Track track) {
        File saved = downloads.available(account, track.id);
        NextMedia next = new NextMedia(saved != null);
        upcoming.put(track.id, next);
        if (saved == null && downloadedQueue) return;
        try {
            next.player = new MediaPlayer();
            prepareMedia(next.player, track, saved);
        } catch (Exception error) {
            next.release();
        }
    }

    private NextMedia findPreload(MediaPlayer player) {
        for (NextMedia next : upcoming.values()) if (next.player == player) return next;
        return null;
    }

    private NextMedia takePreload(MusicApi.Track track, File saved) {
        NextMedia next = upcoming.remove(track.id);
        if (next == null) return null;
        if (next.player != null && next.local == (saved != null) && isCurrentAccount(account)) return next;
        next.release();
        return null;
    }

    private void releasePreload() {
        cancelCrossfade(false);
        unlinkAlbumNext();
        for (NextMedia next : upcoming.values()) next.release();
        upcoming.clear();
    }

    private static final class WaveBatch {
        final long account;
        Future<?> work;
        List<MusicApi.Track> tracks;
        Boolean advanceAutomatically;

        WaveBatch(long account) { this.account = account; }
    }

    private boolean waitingForWave() {
        return waveBatch != null && waveBatch.advanceAutomatically != null;
    }

    private boolean isCurrentAccount(long expected) {
        MusicApi.User user = api.user;
        return user != null && user.id == expected;
    }

    private void requestWave(Set<Long> queued) {
        WaveBatch request = new WaveBatch(account);
        waveBatch = request;
        List<Long> played = new ArrayList<>(recent);
        played.addAll(queued);
        request.work = recommendations.submit(() -> {
            List<MusicApi.Track> next;
            try { next = isCurrentAccount(request.account) ? api.wave(played) : Collections.emptyList(); }
            catch (Exception error) { next = Collections.emptyList(); }
            List<MusicApi.Track> batch = next;
            main.post(() -> {
                if (waveBatch != request) return;
                request.tracks = isCurrentAccount(request.account) ? new ArrayList<>(batch) : Collections.emptyList();
                if (shuffle && request.tracks.size() > 2)
                    Collections.shuffle(request.tracks.subList(1, request.tracks.size()), random);
                if (waitingForWave()) activateWave(request.advanceAutomatically);
                else prepareNext();
            });
        });
    }

    private void advanceWave(boolean automatic) {
        if (waveBatch != null && waveBatch.tracks != null && !waveBatch.tracks.isEmpty()) {
            activateWave(automatic);
            return;
        }
        if (waveBatch == null || waveBatch.tracks != null) requestWave(Collections.emptySet());
        waveBatch.advanceAutomatically = automatic;
        playWhenReady = true;
        changed();
    }

    private void activateWave(boolean automatic) {
        List<MusicApi.Track> batch = waveBatch.tracks;
        if (batch.isEmpty() || !canContinue(automatic)) {
            cancelWaveBatch();
            if (automatic || !playing()) pause();
            else changed();
            return;
        }
        if (!automatic) finish("skip");
        List<MusicApi.Track> continuation = new ArrayList<>();
        if (isWave) {
            for (int step = Math.max(0, trail.size() - 24); step < trail.size(); step++)
                continuation.add(tracks.get(trail.get(step)));
        }
        int firstNew = continuation.size();
        continuation.addAll(batch);
        cancelWaveBatch();
        tracks = continuation;
        priority.clear();
        deferred.clear();
        albumQueue = false;
        trail.clear();
        for (int row = 0; row < firstNew; row++) trail.add(row);
        shuffledPlan.clear();
        if (shuffle) {
            for (int row = firstNew; row < Math.min(firstNew + PRELOAD_LIMIT, tracks.size()); row++)
                shuffledPlan.add(row);
        }
        isWave = true;
        select(firstNew, "recommendation");
    }

    private void cancelWaveBatch() {
        if (waveBatch != null) waveBatch.work.cancel(true);
        waveBatch = null;
    }

    private void discardNext() {
        releasePreload();
        cancelWaveBatch();
    }

    void autoplayChanged() {
        if (!canContinue(true) && waveBatch != null) {
            boolean advancing = waitingForWave();
            cancelWaveBatch();
            if (advancing && !playing()) pause();
        }
        prepareNext();
    }

    void recommendationsChanged() {
        if (waveBatch == null && !waveQueue()) return;
        discardNext();
        shuffledPlan.clear();
        if (waveQueue()) {
            tracks = Collections.singletonList(selected());
            index = 0;
            trail.clear();
            trail.add(0);
        }
        if (prepared && !playing() && position() >= duration()) pause();
        else {
            changed();
            prepareNext();
        }
    }

    boolean equalizerUnavailable() { return equalizerUnavailable; }

    void applySound() {
        if (!prepared) return;
        float mix = fadePlayer == null ? 0f : fadeMix();
        setVolume(media, 1f - mix);
        if (fadePlayer != null) setVolume(fadePlayer, mix);
        int[] levels = preferences.gains();
        boolean active = false;
        for (int gain : levels) active |= gain != 0;
        if ((!active && equalizer == null) || equalizerUnavailable) return;
        try {
            if (equalizer == null) equalizer = new Equalizer(0, media.getAudioSessionId());
            if (active) {
                short[] range = equalizer.getBandLevelRange();
                short bands = equalizer.getNumberOfBands();
                for (short band = 0; band < bands; band++) {
                    int gain = PlayerPreferences.gainAt(levels, equalizer.getCenterFreq(band) / 1000.0);
                    equalizer.setBandLevel(band, (short) PlayerPreferences.clamp(gain, range[0], range[1]));
                }
            }
            if (equalizer.setEnabled(active) == AudioEffect.SUCCESS) return;
        } catch (RuntimeException unavailable) {
            android.util.Log.w("PlaybackService", "Equalizer unavailable for audio session", unavailable);
        }
        releaseEqualizer();
        equalizerUnavailable = true;
    }

    private void setVolume(MediaPlayer player, float level) {
        int balance = preferences.balance();
        float volume = preferences.muted() ? 0 : level * preferences.volume() / 100f;
        player.setVolume(volume * (1f - Math.max(0, balance) / 100f),
            volume * (1f + Math.min(0, balance) / 100f));
    }

    void clear() {
        finish("skip");
        if (account > 0) memory.clear(account);
        index = -1;
        savedDuration = savedPosition = 0;
        restoringPosition = seekingPosition = false;
        priority.clear();
        deferred.clear();
        downloadedQueue = albumQueue = isWave = false;
        trail.clear();
        recent.clear();
        tracks = Collections.emptyList();
        discardNext();
        shuffledPlan.clear();
        releaseMedia();
        audioManager.abandonAudioFocusRequest(focus);
        playWhenReady = false;
        resumeOnFocus = false;
        foreground = false;
        stopForeground(STOP_FOREGROUND_REMOVE);
        getSystemService(NotificationManager.class).cancel(NOTIFICATION);
        session.setActive(false);
        changed();
        stopSelf();
    }

    private void fail(String message) {
        finish("skip");
        releaseMedia();
        pause();
        if (listener != null) listener.failed(message);
    }

    private void releaseMedia() {
        prepared = false;
        preparing = false;
        promotedPreload = false;
        releaseEqualizer();
        equalizerUnavailable = false;
        if (media != null) {
            media.release();
            media = null;
        }
    }

    private void releaseEqualizer() {
        if (equalizer != null) {
            equalizer.release();
            equalizer = null;
        }
    }

    private void makeForeground() {
        if (!foreground) startService(new Intent(this, PlaybackService.class));
        startForeground(NOTIFICATION, notification());
        foreground = true;
    }

    private void changed() {
        savePlayback();
        int state = playing() ? PlaybackState.STATE_PLAYING : loading() ? PlaybackState.STATE_BUFFERING
            : selected() == null ? PlaybackState.STATE_NONE : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY |
            PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT |
            PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
            .setState(state, position(), playing() ? 1f : 0f).build());
        if (selected() != null && (foreground || prepared))
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
        if (listener != null) listener.changed();
    }

    private Notification notification() {
        MusicApi.Track track = selected();
        boolean canPause = playing() || loading();
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.hsm_notification)
            .setContentTitle(track == null ? "HeavySwagMusic" : track.title)
            .setContentText(track == null ? "" : track.artist).setContentIntent(openApp)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(canPause)
            .setDeleteIntent(command(STOP))
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "Предыдущий", command(PREVIOUS)).build())
            .addAction(new Notification.Action.Builder(canPause ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                canPause ? "Пауза" : "Воспроизвести", command(TOGGLE)).build())
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "Следующий", command(NEXT)).build())
            .build();
    }

    private PendingIntent command(String action) {
        return PendingIntent.getService(this, 0, new Intent(this, PlaybackService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
    }

    private static final class Attempt {
        final String id = UUID.randomUUID().toString();
        final long started = System.currentTimeMillis();
        final List<int[]> ranges = new ArrayList<>();
        int point = -1, sequence, elapsed, sent;
        long clock;
        boolean qualified;
    }

    private void sample(int position) {
        if (attempt == null) return;
        long now = SystemClock.elapsedRealtime();
        int delta = position - attempt.point;
        if (attempt.point >= 0 && delta > 0 && delta <= now - attempt.clock + 400) {
            attempt.elapsed += delta;
            int start = attempt.point;
            int end = position;
            for (int i = attempt.ranges.size() - 1; i >= 0; i--) {
                int[] range = attempt.ranges.get(i);
                if (range[1] < start || range[0] > end) continue;
                start = Math.min(start, range[0]);
                end = Math.max(end, range[1]);
                attempt.ranges.remove(i);
            }
            attempt.ranges.add(new int[]{start, end});
        }
        attempt.point = position;
        attempt.clock = now;
        if (!attempt.qualified && duration() > 0 && heard() >= Math.min(30000, duration() / 2)) {
            attempt.qualified = true;
            send("progress");
        } else if (attempt.elapsed - attempt.sent >= 45000) send("progress");
    }

    private int heard() {
        int total = 0;
        for (int[] range : attempt.ranges) total += range[1] - range[0];
        return total;
    }

    private void finish(String outcome) {
        if (prepared) sample(position());
        send(outcome);
        attempt = null;
    }

    private void send(String outcome) {
        if (localTrack || attempt == null || attempt.elapsed == 0 || (outcome.equals("progress") && attempt.sent == attempt.elapsed)) return;
        try {
            JSONObject payload = new JSONObject().put("account", Long.toString(account)).put("track", selected().id)
                .put("id", attempt.id).put("started", attempt.started).put("sequence", ++attempt.sequence)
                .put("seconds", attempt.elapsed / 1000.0).put("heard", heard() / 1000.0).put("source", source).put("outcome", outcome);
            attempt.sent = attempt.elapsed;
            async(() -> api.report(payload));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private interface Operation { void run() throws Exception; }

    private void async(Operation operation) {
        worker.execute(() -> { try { operation.run(); } catch (Exception ignored) {} });
    }

    @Override public void onDestroy() {
        savePlayback();
        finish("skip");
        discardNext();
        main.removeCallbacksAndMessages(null);
        worker.shutdown();
        recommendations.shutdownNow();
        unregisterReceiver(headphones);
        audioManager.abandonAudioFocusRequest(focus);
        releaseMedia();
        session.release();
        super.onDestroy();
    }
}
