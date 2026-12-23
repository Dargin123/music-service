package io.heavyswag.music;

import android.content.Context;
import android.content.SharedPreferences;

final class PlayerPreferences {
    static final int[] FREQUENCIES = {60, 230, 910, 3600, 14000};
    static final int MAX_GAIN = 10;
    static final String[] PRESETS = {"Ровный", "Бас", "Вокал", "Высокие", "Рок", "Свой"};
    static final int CUSTOM = PRESETS.length - 1;
    private static final int[][] GAINS = {
        {0, 0, 0, 0, 0}, {6, 3, 0, 0, 0}, {-3, 0, 3, 3, -1},
        {0, 0, 0, 3, 5}, {4, 1, -2, 3, 4}
    };

    private final SharedPreferences storage;

    PlayerPreferences(Context context) {
        storage = context.getSharedPreferences("player", Context.MODE_PRIVATE);
    }

    int preset() { return clamp(storage.getInt("preset", 0), 0, CUSTOM); }
    int balance() { return clamp(storage.getInt("balance", 0), -100, 100); }
    int volume() { return clamp(storage.getInt("volume", 100), 0, 100); }
    boolean muted() { return storage.getBoolean("muted", false); }
    int crossfade() { return clamp(storage.getInt("crossfade", 0), 0, 10); }
    void setCrossfade(int seconds) { storage.edit().putInt("crossfade", seconds).apply(); }
    void setPreset(int preset) { storage.edit().putInt("preset", preset).apply(); }
    void setBalance(int balance) { storage.edit().putInt("balance", balance).apply(); }
    void setVolume(int volume) { storage.edit().putInt("volume", volume).apply(); }
    void setMuted(boolean muted) { storage.edit().putBoolean("muted", muted).apply(); }

    int[] gains() {
        int preset = preset();
        if (preset != CUSTOM) return GAINS[preset].clone();
        int[] levels = new int[FREQUENCIES.length];
        for (int i = 0; i < levels.length; i++)
            levels[i] = clamp(storage.getInt("gain" + i, 0), -MAX_GAIN, MAX_GAIN);
        return levels;
    }

    void setGain(int band, int gain) {
        int[] levels = gains();
        levels[band] = gain;
        SharedPreferences.Editor edit = storage.edit().putInt("preset", CUSTOM);
        for (int i = 0; i < levels.length; i++) edit.putInt("gain" + i, levels[i]);
        edit.apply();
    }

    void resetSound() {
        SharedPreferences.Editor edit = storage.edit().remove("preset").remove("balance").remove("volume").remove("muted");
        for (int i = 0; i < FREQUENCIES.length; i++) edit.remove("gain" + i);
        edit.apply();
    }

    boolean autoplay(long account) { return storage.getBoolean("autoplay:" + account, true); }

    void setAutoplay(long account, boolean value) {
        storage.edit().putBoolean("autoplay:" + account, value).apply();
    }

    static int gainAt(int[] levels, double frequency) {
        if (frequency <= FREQUENCIES[0]) return levels[0] * 100;
        for (int i = 1; i < FREQUENCIES.length; i++) {
            if (frequency > FREQUENCIES[i]) continue;
            double ratio = Math.log(frequency / FREQUENCIES[i - 1]) /
                Math.log((double) FREQUENCIES[i] / FREQUENCIES[i - 1]);
            return (int) Math.round(100 * (levels[i - 1] + ratio * (levels[i] - levels[i - 1])));
        }
        return levels[levels.length - 1] * 100;
    }

    static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
}
