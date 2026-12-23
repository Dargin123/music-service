package io.heavyswag.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.LruCache;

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
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import javax.net.ssl.SSLException;

final class MusicApi {
    static final String ORIGIN = BuildConfig.SERVER_ORIGIN;
    private static final URI HOST = URI.create(ORIGIN);
    private static final String V1 = "/api/v1/";
    private static final String MOBILE = V1 + "mobile/";
    private static final String RECOMMENDATION_PREFERENCES = "/recommendations/preferences/";
    private static final int MAX_BODY = 8 * 1024 * 1024;
    private static final int LIBRARY_PAGE_SIZE = 30;
    private static final String PLAYLIST_INDEX = "playlists";
    private static final String FAVORITES = "favorites";
    private static MusicApi instance;

    private final SharedPreferences storage;
    private final Context context;
    private final LibrarySnapshots librarySnapshots;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
    private final LruCache<String, Bitmap> covers = new LruCache<String, Bitmap>(20 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private String csrf;
    private boolean saveSession;
    volatile User user;

    static synchronized MusicApi get(Context context) {
        if (instance == null) instance = new MusicApi(context.getApplicationContext());
        return instance;
    }

    private MusicApi(Context context) {
        this.context = context;
        librarySnapshots = new LibrarySnapshots(context);
        storage = context.getSharedPreferences("session", Context.MODE_PRIVATE);
        String saved = storage.getString("django", "");
        if (saved != null && !saved.isEmpty() && storage.getLong("expires", 0) > System.currentTimeMillis()) {
            HttpCookie cookie = new HttpCookie("sessionid", saved);
            cookie.setVersion(0);
            cookie.setPath("/");
            cookie.setSecure("https".equals(HOST.getScheme()));
            cookies.getCookieStore().add(HOST, cookie);
            saveSession = true;
        }
    }

    static final class Failure extends IOException {
        final int status;
        Failure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    static class Track {
        final long id;
        final String title, artist, album, art, stream;
        final boolean liked;
        Track(JSONObject row) throws JSONException {
            id = row.getLong("id");
            title = row.getString("title");
            artist = row.getString("artist");
            album = row.optString("album");
            art = row.optString("cover", "/tracks/" + id + "/cover/");
            stream = row.optString("src", row.optString("stream_url", V1 + "tracks/" + id + "/stream/"));
            liked = row.optBoolean("liked");
        }

        JSONObject toJson(String artwork) throws JSONException {
            return new JSONObject().put("id", id).put("title", title).put("artist", artist)
                .put("album", album).put("cover", artwork).put("src", stream);
        }
    }

    static final class User {
        final long id;
        final String name, displayName, bio;
        final boolean staff;
        User(JSONObject row) throws JSONException {
            id = row.getLong("id");
            displayName = row.optString("display_name");
            bio = row.optString("bio");
            name = displayName.trim().isEmpty() ? row.getString("username") : displayName;
            staff = row.optBoolean("is_staff");
        }

        User(long id, String name, boolean staff) {
            this.id = id;
            this.name = name;
            this.staff = staff;
            displayName = bio = "";
        }
    }

    static final class Playlist {
        final long id;
        final String title, art, description;
        final int count;
        Playlist(JSONObject row) throws JSONException {
            id = row.getLong("id");
            title = row.getString("title");
            description = row.optString("description");
            art = row.isNull("cover_url") ? "" : row.optString("cover_url");
            count = row.optInt("track_count");
        }
    }

    static final class Page {
        final List<Track> tracks;
        final boolean more, offline;
        final String correction;
        final JSONArray artists, albums;
        Page(List<Track> tracks, boolean more) { this(tracks, more, ""); }
        Page(List<Track> tracks, boolean more, String correction) {
            this(tracks, more, correction, false);
        }
        Page(List<Track> tracks, boolean more, String correction, boolean offline) {
            this(tracks, more, correction, offline, null, null);
        }
        Page(List<Track> tracks, boolean more, String correction, boolean offline, JSONArray artists, JSONArray albums) {
            this.tracks = tracks;
            this.more = more;
            this.correction = correction;
            this.offline = offline;
            this.artists = artists;
            this.albums = albums;
        }
    }

    static final class LibraryValue<T> {
        final T value;
        final boolean offline;
        LibraryValue(T value, boolean offline) {
            this.value = value;
            this.offline = offline;
        }
    }

    boolean hasNetwork() {
        ConnectivityManager networks = context.getSystemService(ConnectivityManager.class);
        if (networks == null) return true;
        NetworkCapabilities capabilities = networks.getNetworkCapabilities(networks.getActiveNetwork());
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    synchronized User restore() throws IOException, JSONException {
        if (!hasNetwork()) return restoreDownloadedUser(null);
        try {
            user = new User(json("GET", V1 + "profile/", null, null));
            rememberUser();
            return user;
        } catch (Failure failure) {
            if (failure.status == 401) {
                clear();
                return null;
            }
            if (failure.status < 500) throw failure;
            return restoreDownloadedUser(failure);
        } catch (IOException unavailable) {
            return restoreDownloadedUser(unavailable);
        }
    }

    private User restoreDownloadedUser(IOException unavailable) throws IOException {
        long id = storage.getLong("account-id", 0);
        if (!saveSession || id <= 0) {
            if (unavailable != null) throw unavailable;
            return null;
        }
        user = new User(id, storage.getString("account-name", ""), storage.getBoolean("account-staff", false));
        return user;
    }

    private void rememberUser() {
        storage.edit().putLong("account-id", user.id).putString("account-name", user.name)
            .putBoolean("account-staff", user.staff).apply();
    }

    synchronized User login(String name, String password) throws Exception {
        JSONObject data = new JSONObject().put("username", name).put("password", password);
        return signIn("login", data);
    }

    synchronized User register(String name, String password, String confirmation) throws Exception {
        JSONObject data = new JSONObject().put("username", name)
            .put("password1", password).put("password2", confirmation);
        return signIn("register", data);
    }

    private User signIn(String action, JSONObject data) throws IOException, JSONException {
        user = new User(json("POST", V1 + "auth/" + action + "/", data, null));
        csrf = null;
        saveSession = true;
        persistSession();
        rememberUser();
        return user;
    }

    synchronized void logout() throws IOException, JSONException {
        try {
            json("POST", V1 + "auth/logout/", null, null);
        } catch (Failure failure) {
            if (failure.status != 401) throw failure;
        }
        clear();
    }

    private void clear() {
        user = null;
        csrf = null;
        saveSession = false;
        cookies.getCookieStore().removeAll();
        storage.edit().clear().apply();
    }

    private void persistSession() {
        if (!saveSession) return;
        for (HttpCookie cookie : cookies.getCookieStore().get(HOST)) {
            if (cookie.getName().equals("sessionid") && !cookie.hasExpired()) {
                if (cookie.getMaxAge() < 0 && storage.contains("django")) return;
                long age = cookie.getMaxAge() < 0 ? 14L * 86400 : cookie.getMaxAge();
                storage.edit().putString("django", cookie.getValue())
                    .putLong("expires", System.currentTimeMillis() + age * 1000).apply();
                return;
            }
        }
    }

    Page catalog(String query, int page) throws Exception {
        return catalog(query, page, "", "", "");
    }

    Page catalog(String query, int page, String artist, String album, String genre) throws Exception {
        String path = V1 + "tracks/?q=" + URLEncoder.encode(query, "UTF-8") + "&page=" + page
            + "&artist=" + URLEncoder.encode(artist, "UTF-8") + "&album=" + URLEncoder.encode(album, "UTF-8")
            + "&genre=" + URLEncoder.encode(genre, "UTF-8") + (page == 1 && !query.isEmpty() ? "&groups=1" : "");
        JSONObject object = json("GET", path, null, null);
        return new Page(tracks(object.getJSONArray("results")), page < object.optInt("pages"),
            object.optString("corrected_query"), false, object.optJSONArray("artists"), object.optJSONArray("albums"));
    }

    List<Track> resolve(List<Track> input) throws Exception {
        JSONArray ids = new JSONArray();
        for (Track track : input.subList(0, Math.min(100, input.size()))) ids.put(track.id);
        if (ids.length() == 0) return Collections.emptyList();
        return tracks(json("POST", V1 + "playback/resolve/", new JSONObject().put("ids", ids), null).getJSONArray("tracks"));
    }

    List<Track> wave(List<Long> history) throws Exception {
        User account = user;
        if (account == null) throw new Failure(401, "Войди в аккаунт, чтобы запустить Мою волну.");
        List<String> ids = new ArrayList<>();
        for (Long id : history.subList(Math.max(history.size() - 100, 0), history.size())) ids.add(id.toString());
        JSONObject batch = json("GET", V1 + "recommendations/wave/?exclude=" + String.join(",", ids), null, null);
        requireAccount(account.id);
        if (batch.getLong("account") != account.id) throw new Failure(409, "Аккаунт изменился.");
        return tracks(batch.getJSONArray("tracks"));
    }

    static final class RecommendationPreferences {
        final boolean enabled;
        final Map<Long, String> hidden;

        RecommendationPreferences(boolean enabled, Map<Long, String> hidden) {
            this.enabled = enabled;
            this.hidden = hidden;
        }
    }

    synchronized RecommendationPreferences recommendationPreferences(long account) throws Exception {
        requireAccount(account);
        JSONObject data = getMobile("recommendations/");
        Map<Long, String> hidden = new LinkedHashMap<>();
        JSONArray items = data.getJSONArray("hidden");
        for (int index = 0; index < items.length(); index++) {
            JSONObject item = items.getJSONObject(index);
            hidden.put(item.getLong("id"), item.getString("name"));
        }
        return new RecommendationPreferences(data.getBoolean("enabled"), hidden);
    }

    synchronized void changeRecommendations(long account, String action, long id, String artist) throws Exception {
        requireAccount(account);
        String form = "action=" + action;
        if (id > 0) form += "&id=" + id;
        if (artist != null) form += "&artist=" + URLEncoder.encode(artist, "UTF-8");
        json("POST", RECOMMENDATION_PREFERENCES, null, form);
    }

    private void requireAccount(long id) throws Failure {
        User current = user;
        if (current == null || current.id != id) throw new Failure(409, "Аккаунт изменился.");
    }

    List<Playlist> playlists() throws Exception {
        return parsePlaylists(fetchPlaylistIndex());
    }

    private JSONArray fetchPlaylistIndex() throws Exception {
        JSONArray result = new JSONArray();
        int total;
        int page = 1;
        do {
            JSONObject response = json("GET", V1 + "playlists/?page=" + page++, null, null);
            JSONArray rows = response.getJSONArray("results");
            for (int index = 0; index < rows.length(); index++) result.put(rows.getJSONObject(index));
            total = response.optInt("count");
            if (rows.length() == 0) break;
        } while (result.length() < total);
        return result;
    }

    private List<Playlist> parsePlaylists(JSONArray rows) throws JSONException {
        List<Playlist> result = new ArrayList<>();
        for (int index = 0; index < rows.length(); index++) result.add(new Playlist(rows.getJSONObject(index)));
        return result;
    }

    private interface LibraryRequest { JSONObject load() throws Exception; }

    private LibraryValue<JSONObject> loadLibrary(long account, String key, boolean save,
                                                  LibraryRequest request) throws Exception {
        requireAccount(account);
        long started = System.nanoTime();
        try {
            if (!hasNetwork()) throw new IOException("Устройство офлайн.");
            JSONObject data = request.load();
            requireAccount(account);
            if (save) librarySnapshots.save(account, key, started, data);
            return new LibraryValue<>(data, false);
        } catch (IOException unavailable) {
            if (unavailable instanceof Failure && ((Failure) unavailable).status < 500) throw unavailable;
            requireAccount(account);
            JSONObject saved = librarySnapshots.read(account, key);
            if (saved != null) return new LibraryValue<>(saved, true);
            throw new Failure(503, "Список ещё не сохранён. Открой этот раздел с подключением к интернету.");
        }
    }

    LibraryValue<List<Playlist>> libraryPlaylists(long account) throws Exception {
        LibraryValue<JSONObject> data = loadLibrary(account, PLAYLIST_INDEX, true,
            () -> new JSONObject().put("results", fetchPlaylistIndex()));
        return new LibraryValue<>(parsePlaylists(data.value.getJSONArray("results")), data.offline);
    }

    LibraryValue<JSONObject> libraryPlaylist(long account, long id, String query, String sort) throws Exception {
        LibraryValue<JSONObject> data = loadLibrary(account, "playlist-" + id, query.isEmpty() && sort.equals("manual"),
            () -> getMobile("playlists/" + id + "/?q=" + encode(query) + "&sort=" + sort));
        if (data.offline) {
            JSONObject favorites = librarySnapshots.read(account, FAVORITES);
            if (favorites != null) {
                Set<Long> liked = new HashSet<>();
                JSONArray savedLikes = favorites.getJSONArray("results");
                for (int i = 0; i < savedLikes.length(); i++) liked.add(savedLikes.getJSONObject(i).getLong("id"));
                JSONArray playlist = data.value.getJSONArray("tracks");
                for (int i = 0; i < playlist.length(); i++) {
                    JSONObject track = playlist.getJSONObject(i);
                    track.put("liked", liked.contains(track.getLong("id")));
                }
            }
        }
        return data;
    }

    Page favorites(long account, int page) throws Exception {
        long started = System.nanoTime();
        LibraryValue<JSONObject> data = loadLibrary(account, FAVORITES, false,
            () -> fetchFavorites(page));
        JSONArray rows = data.value.getJSONArray("results");
        if (!data.offline) {
            boolean more = data.value.optInt("page") < data.value.optInt("pages");
            if (page == 1 && !more) librarySnapshots.save(account, FAVORITES, started, data.value);
            return new Page(tracks(rows), more);
        }
        int start = (page - 1) * LIBRARY_PAGE_SIZE;
        List<Track> result = new ArrayList<>();
        for (int index = start; index < Math.min(start + LIBRARY_PAGE_SIZE, rows.length()); index++)
            result.add(new Track(rows.getJSONObject(index)));
        return new Page(result, start + LIBRARY_PAGE_SIZE < rows.length(), "", true);
    }

    private JSONObject fetchFavorites(int page) throws Exception {
        JSONObject data = getMobile("collection/liked/?page=" + page);
        JSONArray rows = data.getJSONArray("results");
        for (int index = 0; index < rows.length(); index++) rows.getJSONObject(index).put("liked", true);
        return data;
    }

    List<Track> savedFavorites(long account) throws Exception {
        requireAccount(account);
        JSONObject data = librarySnapshots.read(account, FAVORITES);
        return data == null ? Collections.emptyList() : tracks(data.getJSONArray("results"));
    }

    void syncLibrary(long account) {
        if (!hasNetwork() || Thread.currentThread().isInterrupted()) return;
        List<Playlist> playlists = Collections.emptyList();
        try {
            LibraryValue<List<Playlist>> index = libraryPlaylists(account);
            if (index.offline) return;
            playlists = index.value;
        } catch (Exception ignored) {}
        try {
            requireAccount(account);
            long started = System.nanoTime();
            JSONArray all = new JSONArray();
            int page = 1;
            JSONObject data;
            do {
                if (Thread.currentThread().isInterrupted()) return;
                requireAccount(account);
                data = fetchFavorites(page++);
                JSONArray rows = data.getJSONArray("results");
                for (int index = 0; index < rows.length(); index++) all.put(rows.getJSONObject(index));
            } while (data.optInt("page") < data.optInt("pages"));
            requireAccount(account);
            librarySnapshots.save(account, FAVORITES, started, new JSONObject().put("results", all));
        } catch (Exception ignored) {}
        for (Playlist playlist : playlists) {
            if (!hasNetwork() || Thread.currentThread().isInterrupted()) return;
            try {
                if (libraryPlaylist(account, playlist.id, "", "manual").offline) return;
            } catch (Failure unavailable) {
                if (unavailable.status == 401 || unavailable.status == 409 || unavailable.status >= 500) return;
            } catch (Exception ignored) {}
        }
    }

    Playlist createPlaylist(String name) throws Exception {
        return new Playlist(json("POST", V1 + "playlists/", new JSONObject().put("title", name), null));
    }

    void addToPlaylist(long playlist, long track) throws Exception {
        json("POST", V1 + "playlists/" + playlist + "/tracks/",
            new JSONObject().put("track_id", Long.toString(track)), null);
    }

    boolean like(long account, Track track, boolean enabled) throws Exception {
        requireAccount(account);
        boolean liked = json("POST", "/tracks/" + track.id + "/like/", null,
            enabled ? "action=like" : "action=unlike").getBoolean("liked");
        requireAccount(account);
        synchronized (librarySnapshots) {
            JSONObject previous = librarySnapshots.read(account, FAVORITES);
            if (previous != null) {
                JSONArray before = previous.getJSONArray("results");
                JSONArray after = new JSONArray();
                if (liked) after.put(track.toJson(track.art).put("liked", true));
                for (int i = 0; i < before.length(); i++) {
                    JSONObject row = before.getJSONObject(i);
                    if (row.getLong("id") != track.id) after.put(row);
                }
                librarySnapshots.save(account, FAVORITES, System.nanoTime(),
                    new JSONObject().put("results", after));
            }
        }
        return liked;
    }

    void played(long id) throws Exception {
        json("POST", "/tracks/" + id + "/played/", null, null);
    }

    void report(JSONObject data) throws Exception {
        json("POST", V1 + "recommendations/listen/", data, null);
    }

    Page collection(String kind, int page) throws Exception {
        return trackPage(getMobile("collection/" + encode(kind) + "/?page=" + page));
    }

    List<Track> tracks(JSONArray data) throws JSONException {
        List<Track> result = new ArrayList<>();
        for (int index = 0; index < data.length(); index++) result.add(new Track(data.getJSONObject(index)));
        return result;
    }

    private Page trackPage(JSONObject data) throws JSONException {
        return new Page(tracks(data.getJSONArray("results")), data.optInt("page") < data.optInt("pages"),
            data.optString("corrected_query"));
    }

    JSONObject getMobile(String path) throws Exception { return json("GET", MOBILE + path, null, null); }

    JSONObject diskStatus() throws Exception { return json("GET", V1 + "server/disk/", null, null); }

    static String encode(String value) { return Uri.encode(value); }

    Page artistTracks(String name, String query, int page) throws Exception {
        return trackPage(getMobile("artist/tracks/?name=" + encode(name) + "&q=" + encode(query) + "&page=" + page));
    }

    boolean followArtist(String name, boolean follow) throws Exception {
        return json("POST", "/subscriptions/artist/", null,
            "artist=" + encode(name) + "&action=" + (follow ? "follow" : "unfollow")).getBoolean("following");
    }

    synchronized User saveProfile(String displayName, String bio) throws Exception {
        user = new User(json("POST", MOBILE + "profile/", null,
            "display_name=" + encode(displayName) + "&bio=" + encode(bio)));
        rememberUser();
        return user;
    }

    synchronized User readProfile(long account) throws Exception {
        requireAccount(account);
        User profile = new User(json("GET", V1 + "profile/", null, null));
        if (profile.id != account) throw new Failure(409, "Аккаунт изменился.");
        return profile;
    }

    void deletePlaylist(long id) throws Exception { json("DELETE", V1 + "playlists/" + id + "/", null, null); }

    void managePlaylist(long id, long revision, String action, List<Long> ids, Long before, Long target) throws Exception {
        JSONObject body = new JSONObject().put("revision", revision).put("action", action).put("track_ids", new JSONArray(ids));
        if (before != null) body.put("before_id", before);
        if (target != null) body.put("target_id", target);
        json("POST", "/playlists/" + id + "/manage/", body, null);
    }

    void deleteStaffTrack(long id) throws Exception {
        json("DELETE", MOBILE + "staff/tracks/" + id + "/", null, null);
    }

    JSONObject multipart(String path, Map<String, String> values, Map<String, Uri> files) throws Exception {
        String boundary = "hsm-" + UUID.randomUUID();
        File payload = File.createTempFile("upload-", ".tmp", context.getCacheDir());
        try {
            try (OutputStream output = new FileOutputStream(payload)) {
                for (Map.Entry<String, String> entry : values.entrySet()) {
                    write(output, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" +
                        entry.getKey() + "\"\r\n\r\n" + entry.getValue() + "\r\n");
                }
                for (Map.Entry<String, Uri> entry : files.entrySet()) {
                    Uri file = entry.getValue();
                    if (!"content".equals(file.getScheme())) throw new IOException("Недоступный файл.");
                    String name = uploadName(file);
                    write(output, "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" +
                        entry.getKey() + "\"; filename=\"" + name + "\"\r\nContent-Type: application/octet-stream\r\n\r\n");
                    int limit = entry.getKey().equals("audio") ? 100 * 1024 * 1024 : 5 * 1024 * 1024;
                    try (InputStream input = context.getContentResolver().openInputStream(file)) {
                        if (input == null) throw new Failure(0, "Не удалось открыть выбранный файл.");
                        byte[] buffer = new byte[32768];
                        int total = 0;
                        for (int count; (count = input.read(buffer)) != -1;) {
                            total += count;
                            if (total > limit) throw new Failure(0, "Выбранный файл превышает допустимый размер.");
                            output.write(buffer, 0, count);
                        }
                    }
                    write(output, "\r\n");
                }
                write(output, "--" + boundary + "--\r\n");
            }
            byte[] response = requestBody("POST", MOBILE + path, "multipart/form-data; boundary=" + boundary,
                MAX_BODY, null, (int) payload.length(), output -> {
                    try (InputStream source = new FileInputStream(payload)) {
                        byte[] buffer = new byte[32768];
                        for (int count; (count = source.read(buffer)) != -1;) output.write(buffer, 0, count);
                    }
                });
            return new JSONObject(new String(response, StandardCharsets.UTF_8));
        } finally {
            payload.delete();
        }
    }

    private String uploadName(Uri file) {
        String name = "upload";
        try (Cursor cursor = context.getContentResolver().query(file, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) name = cursor.getString(0);
        }
        return name.replaceAll("[\\p{Cc}\"/\\\\]", "_");
    }

    private static void write(OutputStream output, String text) throws IOException {
        output.write(text.getBytes(StandardCharsets.UTF_8));
    }

    Bitmap cachedArt(String path, int edge) { return covers.get(edge + ":" + path); }

    void refreshArtwork() { covers.evictAll(); }

    Bitmap artwork(String path, int edge) throws IOException {
        return artwork(path, edge, null);
    }

    Bitmap artwork(String path, int edge, Downloads.Transfer transfer) throws IOException {
        if (path.isEmpty() || path.endsWith(".svg")) return null;
        Bitmap existing = cachedArt(path, edge);
        if (existing != null) return existing;
        byte[] bytes = request("GET", path, null, null, MAX_BODY, transfer);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize / 2 >= edge)
            options.inSampleSize *= 2;
        Bitmap artwork = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (artwork == null) return null;
        int largest = Math.max(artwork.getWidth(), artwork.getHeight());
        if (largest > edge) {
            Bitmap scaled = Bitmap.createScaledBitmap(artwork,
                Math.max(1, artwork.getWidth() * edge / largest),
                Math.max(1, artwork.getHeight() * edge / largest), true);
            artwork.recycle();
            artwork = scaled;
        }
        covers.put(edge + ":" + path, artwork);
        return artwork;
    }

    Map<String, String> mediaHeaders(String path) throws IOException {
        URI uri = musicUri(path);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "HeavySwagMusic Android/0.2");
        headers.put("android-allow-cross-domain-redirect", "0");
        for (Map.Entry<String, List<String>> value : cookies.get(uri, Collections.emptyMap()).entrySet()) {
            headers.put(value.getKey(), String.join("; ", value.getValue()));
        }
        return headers;
    }

    void download(long account, Track track, java.io.OutputStream output, Downloads.Transfer transfer) throws IOException {
        if (user == null || user.id != account) throw new Failure(401, "Войди в аккаунт, чтобы скачать трек.");
        HttpURLConnection connection = (HttpURLConnection) musicUri(track.stream).toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("Accept-Encoding", "identity");
        try {
            transfer.attach(connection);
            for (Map.Entry<String, String> header : mediaHeaders(track.stream).entrySet())
                connection.setRequestProperty(header.getKey(), header.getValue());
            int status = connection.getResponseCode();
            if (status != 200) throw new Failure(status, status == 401
                ? "Войди снова, чтобы скачать трек." : "Трек не скачался. Сервер ответил HTTP " + status + ".");
            long expected = connection.getContentLengthLong();
            long size = 0;
            transfer.progress(size, expected);
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[65536];
                for (int count; (count = input.read(buffer)) != -1;) {
                    transfer.check();
                    size += count;
                    if (size > 110L * 1024 * 1024) throw new IOException("Аудиофайл превышает лимит загрузки.");
                    output.write(buffer, 0, count);
                    transfer.progress(size, expected);
                }
            }
            if (size == 0 || (expected >= 0 && size != expected))
                throw new IOException("Загрузка прервалась. Попробуй ещё раз.");
            if (user == null || user.id != account) throw new Failure(401, "Аккаунт изменился во время загрузки.");
        } finally {
            transfer.detach(connection);
            connection.disconnect();
        }
    }

    private static URI musicUri(String path) {
        if (!path.startsWith("/") || path.startsWith("//")) throw new IllegalArgumentException("Invalid service path");
        URI uri = HOST.resolve(path);
        if (!HOST.getScheme().equals(uri.getScheme()) || !HOST.getHost().equals(uri.getHost()) ||
                HOST.getPort() != uri.getPort()) {
            throw new IllegalArgumentException("Invalid service host");
        }
        return uri;
    }

    private JSONObject json(String method, String path, JSONObject payload, String form) throws IOException, JSONException {
        byte[] content = request(method, path, payload == null ? form : payload.toString(),
            payload != null ? "application/json" : form != null ? "application/x-www-form-urlencoded" : null, MAX_BODY);
        return content.length == 0 ? new JSONObject() : new JSONObject(new String(content, StandardCharsets.UTF_8));
    }

    private synchronized String csrf() throws IOException {
        if (csrf == null) {
            try {
                csrf = json("GET", V1 + "auth/csrf/", null, null).getString("csrfToken");
            } catch (JSONException invalid) {
                throw new IOException("Сервер вернул неверный токен входа.", invalid);
            }
        }
        return csrf;
    }

    private byte[] request(String method, String path, String data, String type, int limit) throws IOException {
        return request(method, path, data, type, limit, null);
    }

    private byte[] request(String method, String path, String data, String type, int limit, Downloads.Transfer transfer) throws IOException {
        byte[] bytes = data == null ? null : data.getBytes(StandardCharsets.UTF_8);
        return requestBody(method, path, type, limit, transfer, bytes == null ? 0 : bytes.length,
            bytes == null ? null : output -> output.write(bytes));
    }

    private interface RequestBody { void writeTo(OutputStream output) throws IOException; }

    private byte[] requestBody(String method, String path, String type, int limit, Downloads.Transfer transfer,
                               int length, RequestBody writer) throws IOException {
        URI uri = musicUri(path);
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(15000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("User-Agent", "HeavySwagMusic Android/0.2");
        connection.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        try {
            if (transfer != null) transfer.attach(connection);
            if (!method.equals("GET") && !method.equals("HEAD")) {
                connection.setRequestProperty("X-CSRFToken", csrf());
                connection.setRequestProperty("Origin", ORIGIN);
                connection.setRequestProperty("Referer", ORIGIN + "/");
            }
            for (Map.Entry<String, List<String>> header : cookies.get(uri, Collections.emptyMap()).entrySet()) {
                connection.setRequestProperty(header.getKey(), String.join("; ", header.getValue()));
            }
            if (writer != null) {
                connection.setRequestProperty("Content-Type", type);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(length);
                try (OutputStream output = connection.getOutputStream()) { writer.writeTo(output); }
            }
            int status = connection.getResponseCode();
            cookies.put(uri, connection.getHeaderFields());
            if (status == 204) return new byte[0];
            if (status >= 200 && status < 300) {
                try (InputStream body = connection.getInputStream()) { return read(body, limit); }
            }
            if (status == 401 || (status >= 300 && status < 400)) {
                throw new Failure(401, path.endsWith("/login/") ? "Проверь логин и пароль." : "Войди в аккаунт, чтобы продолжить.");
            }
            if (status == 429) throw new Failure(429, "Слишком много попыток. Попробуй позже.");
            if (status == 409) throw new Failure(409, "Данные изменились. Обнови экран и повтори действие.");
            if (status == 404) throw new Failure(404, "Этот раздел или запись теперь недоступны.");
            if (status == 400 && connection.getErrorStream() != null) {
                try (InputStream body = connection.getErrorStream()) {
                    JSONObject fields = new JSONObject(new String(read(body, limit), StandardCharsets.UTF_8))
                        .optJSONObject("fields");
                    if (fields != null && fields.keys().hasNext()) {
                        JSONArray messages = fields.optJSONArray(fields.keys().next());
                        JSONObject first = messages == null ? null : messages.optJSONObject(0);
                        if (first != null) throw new Failure(400, first.getString("message"));
                    }
                } catch (JSONException ignored) {}
            }
            if (status == 403) {
                synchronized (this) { csrf = null; }
                throw new Failure(403, "Сервер отклонил запрос. Попробуй ещё раз (HTTP 403).");
            }
            throw new Failure(status, "Сервер HeavySwagMusic ответил HTTP " + status + ".");
        } finally {
            if (transfer != null) transfer.detach(connection);
            connection.disconnect();
        }
    }

    private static byte[] read(InputStream body, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int size; (size = body.read(buffer)) != -1;) {
            if (output.size() + size > limit) throw new IOException("Ответ сервера слишком большой.");
            output.write(buffer, 0, size);
        }
        return output.toByteArray();
    }

    static String explain(Exception error) {
        if (error instanceof Failure) return error.getMessage();
        if (error instanceof UnknownHostException) return "Телефон не смог найти сервер HeavySwagMusic (DNS).";
        if (error instanceof SSLException) return "Телефон не смог установить защищённое соединение (TLS). Проверь дату и время.";
        if (error instanceof SocketTimeoutException) return "Сервер не ответил вовремя. Проверь, открывается ли адрес сервиса в этой сети.";
        if (error instanceof JSONException) return "HeavySwagMusic вернул ответ в неожиданном формате.";
        if (error instanceof IOException) return "Не удалось связаться с сервер HeavySwagMusic. Проверь подключение к сети.";
        return "Не удалось выполнить запрос.";
    }
}
