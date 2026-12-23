package io.heavyswag.music;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class PlaybackMemory {
    private final SharedPreferences storage;
    private List<MusicApi.Track> savedQueue;
    private long savedAccount;

    PlaybackMemory(Context context) {
        storage = context.getSharedPreferences("playback", Context.MODE_PRIVATE);
    }

    void save(long account, List<MusicApi.Track> queue, JSONObject state) throws JSONException {
        SharedPreferences.Editor edit = storage.edit();
        if (savedQueue != queue || savedAccount != account) {
            JSONArray rows = new JSONArray();
            for (MusicApi.Track track : queue) rows.put(track.toJson(track.art).put("liked", track.liked));
            edit.putString(account + ":queue", rows.toString());
            savedQueue = queue;
            savedAccount = account;
        }
        edit.putString(account + ":state", state.toString()).apply();
    }

    Snapshot read(long account, MusicApi api) {
        String queue = storage.getString(account + ":queue", "");
        String state = storage.getString(account + ":state", "");
        if (queue.isEmpty() || state.isEmpty()) return null;
        try {
            Snapshot result = new Snapshot(api.tracks(new JSONArray(queue)), new JSONObject(state));
            return result.index >= 0 && result.index < result.queue.size() ? result : null;
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    void clear(long account) {
        storage.edit().remove(account + ":queue").remove(account + ":state").apply();
        savedQueue = null;
    }

    static final class Snapshot {
        final List<MusicApi.Track> queue;
        final List<Integer> trail, priority, deferred;
        final int index, position, duration;
        final boolean wave, offline, album, shuffle;
        final PlaybackService.Repeat repeat;

        Snapshot(List<MusicApi.Track> queue, JSONObject state) throws JSONException {
            this.queue = queue;
            index = state.getInt("index");
            position = state.optInt("position");
            duration = state.optInt("duration");
            trail = indexes(state.optJSONArray("trail"), queue.size());
            priority = indexes(state.optJSONArray("priority"), queue.size());
            deferred = indexes(state.optJSONArray("deferred"), queue.size());
            wave = state.optBoolean("wave");
            offline = state.optBoolean("offline");
            album = state.optBoolean("album");
            shuffle = state.optBoolean("shuffle");
            repeat = PlaybackService.Repeat.valueOf(state.optString("repeat", "OFF"));
        }

        private static List<Integer> indexes(JSONArray values, int size) {
            List<Integer> result = new ArrayList<>();
            if (values != null) {
                for (int i = 0; i < values.length(); i++) {
                    int row = values.optInt(i, -1);
                    if (row >= 0 && row < size) result.add(row);
                }
            }
            return result;
        }
    }
}
