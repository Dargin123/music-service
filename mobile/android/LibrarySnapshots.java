package io.heavyswag.music;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

final class LibrarySnapshots {
    private final File directory;
    private final Map<File, Long> writes = new HashMap<>();

    LibrarySnapshots(Context context) {
        directory = new File(context.getFilesDir(), "library-snapshots");
    }

    synchronized JSONObject read(long account, String key) {
        AtomicFile file = file(account, key);
        try {
            return new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
        } catch (IOException | JSONException unavailable) {
            return null;
        }
    }

    synchronized void save(long account, String key, long started, JSONObject data) {
        AtomicFile file = file(account, key);
        File path = file.getBaseFile();
        Long last = writes.get(path);
        if (last != null && last > started) return;
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(data.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
            writes.put(path, started);
        } catch (IOException unavailable) {
            if (output != null) file.failWrite(output);
        }
    }

    private AtomicFile file(long account, String key) {
        return new AtomicFile(new File(new File(directory, Long.toString(account)), key + ".json"));
    }
}
