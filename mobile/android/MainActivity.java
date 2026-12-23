package io.heavyswag.music;

import android.app.Activity;
import android.app.Dialog;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.ServiceConnection;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.Gravity;
import android.view.DragEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static io.heavyswag.music.MusicStyle.*;

public final class MainActivity extends Activity implements PlaybackService.Listener {
    private static final int MATCH = -1;
    private static final int WRAP = -2;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final ExecutorService images = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService libraryWorker = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> libraryRefresh;
    private long lastLibraryRefresh;
    private final Map<Long, Boolean> likes = new HashMap<>();
    private final Set<Long> pendingLikes = new HashSet<>();
    private final List<LikeControl> likeControls = new ArrayList<>();
    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            player = ((PlaybackService.LocalBinder) service).player();
            player.observe(MainActivity.this);
            if (!restoring) player.restorePlayback();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            player = null;
            changed();
        }
    };

    private MusicApi api;
    private PlayerPreferences preferences;
    private Downloads downloads;
    private DownloadQueue downloadQueue;
    private final Runnable downloadObserver = this::downloadsChanged;
    private final Map<DownloadQueue.Job, DownloadCard> downloadCards = new LinkedHashMap<>();
    private LinearLayout downloadJobs, downloadedTracks;
    private TextView usedStorage;
    private DownloadQueue.Job offlineGroup;
    private String downloadStamp = "";
    private Set<Long> savedDownloadIds = Collections.emptySet();
    private int storageRequest;
    private PlaybackService player;
    private LinearLayout root, top, body, mini, tabs;
    private ScrollView content;
    private FrameLayout profile, miniCover;
    private TextView miniTitle, miniArtist;
    private Icon miniPlay;
    private ProgressBar miniProgress;
    private Dialog nowPlaying, accountDialog, queueDialog, settingsDialog;
    private QueueAdapter queueAdapter;
    private final Map<TextView, Long> downloadBadges = new HashMap<>();
    private TextView soundAvailability;
    private FrameLayout playerCover, playerLike;
    private FrameLayout playerDownload;
    private LinearLayout playerPanel;
    private WaveArt waveArt;
    private Icon waveGlyph;
    private LinearLayout waveAction;
    private Icon playerPlay, playerShuffle, playerRepeat;
    private TextView playerTitle, playerArtist, playerPosition, playerDuration;
    private SeekBar seek;
    private boolean trackingSeek, didBind, dead, restoring = true;
    private long displayedTrack = -1;
    private int view;
    private int playRequest;
    private int selectedTab;
    private int tabShift;
    private int queryTicket;
    private Result<Uri> fileSelection;
    private static final int PICK_DOCUMENT = 51;
    private String query = "";
    private String[] filters = {"", "", ""};
    private Runnable pendingSearch;
    private boolean detail;
    private Runnable screen;
    private final ArrayDeque<Runnable> screenHistory = new ArrayDeque<>();
    private boolean downloadPage, offlineLibrary, albumPage;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        api = MusicApi.get(this);
        preferences = new PlayerPreferences(this);
        downloads = new Downloads(this);
        downloadQueue = DownloadQueue.get(this);
        downloadQueue.observe(downloadObserver);
        Window window = getWindow();
        window.setStatusBarColor(BG);
        window.setNavigationBarColor(BG);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        buildShell();
        didBind = bindService(new Intent(this, PlaybackService.class), connection, BIND_AUTO_CREATE);
        selectTab(0);
        run(api::restore, user -> {
            restoring = false;
            updateProfile();
            if (player != null) player.restorePlayback();
            refreshLibraryCache();
            if (selectedTab >= 2 && !detail) selectTab(selectedTab);
        }, error -> {
            restoring = false;
            updateProfile();
        });
    }

    private void buildShell() {
        root = vertical();
        root.setBackgroundColor(BG);
        setContentView(root);

        top = horizontal();
        top.setPadding(dp(17), 0, dp(17), 0);
        Icon logo = new Icon(this, "wave", INK, 23);
        logo.setBackground(surface(this, VIOLET, 9));
        LinearLayout brandLink = horizontal();
        brandLink.addView(logo, lp(32, 32));
        TextView brand = oneLine("HeavySwagMusic", compactActions() ? 15 : 17, TEXT, true);
        brand.setPadding(dp(10), 0, 0, 0);
        brandLink.addView(brand, new LinearLayout.LayoutParams(0, WRAP, 1));
        clickable(brandLink, "HeavySwagMusic", this::showAbout, Color.TRANSPARENT, 12);
        top.addView(brandLink, new LinearLayout.LayoutParams(0, dp(48), 1));
        top.addView(button("settings", "Настройки", VIOLET, Color.TRANSPARENT, () -> showSettings(true)), lp(44, 44));
        profile = button("user", "Войти", VIOLET, PANEL, () -> withAccount(null));
        top.addView(profile, lp(44, 44));
        root.addView(top, lp(MATCH, 64));

        content = new ScrollView(this);
        content.setFillViewport(false);
        content.setClipToPadding(false);
        content.setVerticalScrollBarEnabled(false);
        body = vertical();
        body.setFocusableInTouchMode(true);
        body.setPadding(dp(17), dp(8), dp(17), dp(18));
        content.addView(body, new ScrollView.LayoutParams(MATCH, WRAP));
        root.addView(content, new LinearLayout.LayoutParams(MATCH, 0, 1));

        mini = vertical();
        mini.setPadding(dp(11), 0, dp(11), 0);
        LinearLayout miniRow = new MiniPlayerRow(this, this::openPlayer);
        miniRow.setBackground(surface(this, PANEL, 14));
        miniRow.setPadding(dp(7), 0, dp(4), 0);
        LinearLayout track = horizontal();
        miniCover = artCell("", "wave", 9, dp(38));
        track.addView(miniCover, lp(38, 38));
        LinearLayout text = vertical();
        text.setPadding(dp(9), 0, 0, 0);
        miniTitle = oneLine("", 14, TEXT, true);
        miniArtist = artistLabel(13, false, true);
        text.addView(miniTitle);
        text.addView(miniArtist);
        track.addView(text, new LinearLayout.LayoutParams(0, WRAP, 1));
        clickable(track, "Открыть плеер", this::openPlayer, Color.TRANSPARENT, 12);
        miniRow.addView(track, new LinearLayout.LayoutParams(0, dp(52), 1));
        miniRow.addView(button("previous", "Предыдущий трек", TEXT, Color.TRANSPARENT, () -> {
            if (player != null) player.previousTrack();
        }), lp(44, 46));
        FrameLayout toggle = button("play", "Воспроизвести", TEXT, Color.TRANSPARENT, () -> {
            if (player != null) player.toggle();
        });
        miniPlay = (Icon) toggle.getChildAt(0);
        miniRow.addView(toggle, lp(44, 46));
        miniRow.addView(button("next", "Следующий трек", TEXT, Color.TRANSPARENT, () -> {
            if (player != null) player.next(false);
        }), lp(44, 46));
        mini.addView(miniRow, lp(MATCH, 52));
        miniProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        miniProgress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        miniProgress.setProgressTintList(ColorStateList.valueOf(VIOLET));
        miniProgress.setProgressBackgroundTintList(ColorStateList.valueOf(PANEL));
        mini.addView(miniProgress, lp(MATCH, 3));
        root.addView(mini, lp(MATCH, WRAP));
        mini.setVisibility(View.GONE);

        tabs = horizontal();
        tabs.setPadding(0, dp(3), 0, dp(3));
        root.addView(tabs, lp(MATCH, 59));
        updateProfile();
    }

    private void updateProfile() {
        MusicApi.User user = api.user;
        profile.setContentDescription(user == null ? "Войти" : "Аккаунт " + user.name);
    }

    private void updateTabs() {
        tabs.removeAllViews();
        String[] icons = {"home", "search", "library", "dots"};
        String[] names = {"Главная", "Поиск", "Коллекция", "Ещё"};
        for (int index = 0; index < icons.length; index++) {
            final int tab = index;
            int color = index == selectedTab ? VIOLET : MUTED;
            LinearLayout item = vertical();
            item.setGravity(Gravity.CENTER);
            item.addView(new Icon(this, icons[index], color, 22), lp(28, 26));
            TextView name = label(names[index], 11, color, true);
            name.setGravity(Gravity.CENTER);
            item.addView(name);
            clickable(item, names[index], () -> selectTab(tab), BG, 12);
            item.setSelected(index == selectedTab);
            tabs.addView(item, new LinearLayout.LayoutParams(0, MATCH, 1));
        }
    }

    private void selectTab(int tab) {
        tabShift = Integer.signum(tab - selectedTab) * 12;
        selectedTab = tab;
        hideKeyboard();
        updateTabs();
        screenHistory.clear();
        if (tab == 0) screen = this::home;
        else if (tab == 1) screen = this::search;
        else if (tab == 2) screen = this::library;
        else screen = this::more;
        screen.run();
        tabShift = 0;
    }

    private void navigate(Runnable next) {
        hideKeyboard();
        if (screen != null) screenHistory.push(screen);
        screen = next;
        screen.run();
    }

    private int reset(boolean isDetail) {
        if (body.getChildCount() > 0) enter(body, tabShift, tabShift == 0 ? 9 : 0);
        view++;
        detail = isDetail;
        downloadPage = false;
        offlineLibrary = false;
        albumPage = false;
        downloadBadges.clear();
        downloadCards.clear();
        downloadJobs = null;
        downloadedTracks = null;
        usedStorage = null;
        offlineGroup = null;
        downloadStamp = "";
        savedDownloadIds = Collections.emptySet();
        waveArt = null;
        waveGlyph = null;
        waveAction = null;
        likeControls.clear();
        if (pendingSearch != null) main.removeCallbacks(pendingSearch);
        body.removeAllViews();
        body.requestFocus();
        content.scrollTo(0, 0);
        return view;
    }

    private void home() {
        int targetView = reset(false);
        FrameLayout hero = new FrameLayout(this);
        waveArt = new WaveArt(this);
        hero.addView(waveArt, new FrameLayout.LayoutParams(MATCH, MATCH));
        waveAction = vertical();
        waveAction.setGravity(Gravity.CENTER);
        waveAction.setPadding(dp(20), dp(13), dp(20), dp(13));
        waveGlyph = new Icon(this, "play", INK, 30);
        android.graphics.drawable.GradientDrawable gradient = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            new int[]{0xffefdaff, VIOLET, 0xff9267ed});
        gradient.setCornerRadius(dp(50));
        gradient.setStroke(dp(1), 0xffe6cbff);
        waveGlyph.setBackground(gradient);
        waveAction.addView(waveGlyph, lp(67, 67));
        waveAction.addView(label("Моя волна", 31, TEXT, true), withTop(13));
        clickable(waveAction, "Слушать волну", () -> {
            if (player != null && player.waveQueue()) player.toggle();
            else withAccount(this::startWave);
        }, Color.TRANSPARENT, 24);
        hero.addView(waveAction, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
        FrameLayout waveSettings = button("settings", "Настройки рекомендаций", TEXT, 0x55221832, () -> showSettings(false));
        FrameLayout.LayoutParams waveSettingsSize = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.END);
        waveSettingsSize.setMargins(dp(10), dp(10), dp(10), 0);
        hero.addView(waveSettings, waveSettingsSize);
        body.addView(hero, lp(MATCH, 261));
        updateWave();
        LinearLayout section = vertical();
        body.addView(section, withTop(MATCH, 13));
        status(section, "Загружаем музыку…", null);
        run(() -> {
            MusicApi.Page first = api.catalog("", 1);
            List<MusicApi.Track> tracks = new ArrayList<>(first.tracks);
            if (first.more) {
                try { tracks.addAll(api.catalog("", 2).tracks); }
                catch (Exception ignored) {}
            }
            return tracks;
        }, tracks -> {
            if (view != targetView) return;
            section.removeAllViews();
            Map<String, MusicApi.Track> albums = new LinkedHashMap<>();
            for (MusicApi.Track track : tracks) {
                if (!track.album.isEmpty()) albums.putIfAbsent(track.artist + "\n" + track.album, track);
                if (albums.size() >= 10) break;
            }
            if (!albums.isEmpty()) {
                section.addView(heading("Альбомы из каталога"));
                LinearLayout shelf = shelf(section);
                for (MusicApi.Track item : albums.values()) {
                    shelf.addView(card(item.album, item.artist, item.art, "library",
                        () -> openAlbum(item)), shelfSpace());
                }
            }
            section.addView(heading("Недавно добавили"));
            showTracks(section, new ArrayList<>(tracks.subList(0, Math.min(tracks.size(), 8))), targetView);
        }, error -> {
            if (view == targetView) status(section, MusicApi.explain(error), this::home);
        });
    }

    private void search() {
        int targetView = reset(false);
        body.addView(label("Поиск", 36, TEXT, true));
        String hint = compactActions() ? "Трек, артист или альбом" : "Трек, исполнитель или альбом";
        EditText field = searchField(body, hint, query, 16);
        LinearLayout shortcuts = horizontal();
        int filterCount = 0;
        for (String filter : filters) if (!filter.isEmpty()) filterCount++;
        String filterLabel = filterCount == 0 ? "Фильтры" : "Фильтры · " + filterCount;
        rowAction(shortcuts, filterLabel, filterLabel, "settings", false, filterCount > 0, this::searchFilters);
        rowAction(shortcuts, "Исполнители", "Исполнители", "user", false, false, this::openArtists);
        body.addView(shortcuts, withTop(MATCH, 10));
        LinearLayout results = vertical();
        body.addView(results, withTop(MATCH, 15));
        Runnable immediate = () -> {
            if (pendingSearch != null) main.removeCallbacks(pendingSearch);
            loadSearch(results, targetView, ++queryTicket, query, 1, new ArrayList<>());
        };
        field.setOnEditorActionListener((text, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            immediate.run();
            return true;
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString();
                int ticket = ++queryTicket;
                if (pendingSearch != null) main.removeCallbacks(pendingSearch);
                pendingSearch = () -> loadSearch(results, targetView, ticket, query, 1, new ArrayList<>());
                main.postDelayed(pendingSearch, 260);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        immediate.run();
    }

    private EditText searchField(LinearLayout parent, String hint, String initial, int topMargin) {
        LinearLayout box = horizontal();
        box.setPadding(dp(13), 0, dp(4), 0);
        box.setMinimumHeight(dp(52));
        box.setAddStatesFromChildren(true);
        StateListDrawable background = new StateListDrawable();
        android.graphics.drawable.GradientDrawable focused = surface(this, PANEL, 14);
        focused.setStroke(dp(1), VIOLET);
        android.graphics.drawable.GradientDrawable idle = surface(this, PANEL, 14);
        idle.setStroke(dp(1), OUTLINE);
        background.addState(new int[]{android.R.attr.state_focused}, focused);
        background.addState(new int[0], idle);
        box.setBackground(background);
        box.addView(new Icon(this, "search", MUTED, 21), lp(24, 48));
        EditText field = edit(hint, initial, InputType.TYPE_CLASS_TEXT);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.setBackground(null);
        field.setPadding(dp(9), dp(13), dp(5), dp(13));
        field.setMinimumHeight(dp(48));
        box.addView(field, new LinearLayout.LayoutParams(0, WRAP, 1));
        FrameLayout clear = button("close", "Очистить поиск", MUTED, Color.TRANSPARENT, () -> field.setText(""));
        clear.setVisibility(initial.isEmpty() ? View.GONE : View.VISIBLE);
        box.addView(clear, lp(48, 48));
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                clear.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        parent.addView(box, withTop(MATCH, topMargin));
        return field;
    }

    private interface PageLoader { MusicApi.Page load(int page) throws Exception; }

    private void searchFilters() {
        hideKeyboard();
        if (settingsDialog != null) settingsDialog.dismiss();
        Dialog dialog = new Dialog(this);
        settingsDialog = dialog;
        soundAvailability = null;
        LinearLayout panel = actionPanel(dialog, "Фильтры каталога");
        String[] captions = {"Исполнитель", "Альбом", "Жанр"};
        EditText[] fields = new EditText[filters.length];
        for (int i = 0; i < fields.length; i++) {
            TextView caption = label(captions[i], 14, MUTED, true);
            fields[i] = edit("", filters[i], InputType.TYPE_CLASS_TEXT);
            fields[i].setId(View.generateViewId());
            caption.setLabelFor(fields[i].getId());
            fields[i].setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(200)});
            panel.addView(caption, withTop(MATCH, 11));
            panel.addView(accountField(fields[i], false), withTop(MATCH, 5));
        }
        settingsAction(panel, "Применить", true, () -> {
            for (int i = 0; i < fields.length; i++) filters[i] = fields[i].getText().toString().trim();
            dialog.dismiss();
            search();
        });
        settingsAction(panel, "Сбросить фильтры", false, () -> {
            filters = new String[]{"", "", ""};
            dialog.dismiss();
            search();
        });
        showPanel(dialog, panel);
    }

    private void loadSearch(LinearLayout results, int targetView, int ticket, String query, int page, List<MusicApi.Track> items) {
        String[] selected = filters.clone();
        boolean narrow = !query.trim().isEmpty() || !selected[0].isEmpty() || !selected[1].isEmpty() || !selected[2].isEmpty();
        loadPages(results, targetView, () -> queryTicket == ticket, narrow ? "Результаты поиска" : "Весь каталог",
            number -> api.catalog(query.trim(), number, selected[0], selected[1], selected[2]), page, items, "Ничего не найдено.");
    }

    private interface Current { boolean valid(); }

    private void loadPages(LinearLayout target, int targetView, Current current, String title, PageLoader loader,
                           int page, List<MusicApi.Track> items, String empty) {
        if (view != targetView || !current.valid()) return;
        if (page == 1) {
            status(target, "Загружаем треки…", null);
            likeControls.removeIf(control -> !control.button.isAttachedToWindow());
        }
        run(() -> loader.load(page), result -> {
            if (view != targetView || !current.valid()) return;
            boolean enteredOffline = result.offline && !offlineLibrary;
            offlineLibrary |= result.offline;
            likesFrom(result.tracks);
            Set<Long> seen = new HashSet<>();
            for (MusicApi.Track item : items) seen.add(item.id);
            int firstNewRow = items.size();
            for (MusicApi.Track item : result.tracks) if (seen.add(item.id)) items.add(item);
            if (page == 1 || firstNewRow == 0) {
                target.removeAllViews();
                if (!title.isEmpty()) target.addView(heading(title));
                if (offlineLibrary) target.addView(offlineListNotice());
                if (!result.correction.isEmpty())
                    target.addView(notice("Результаты по запросу «" + result.correction + "»"));
                searchGroups(target, result);
                if (offlineLibrary) addOfflinePlay(target, items, true);
            } else {
                target.removeViewAt(target.getChildCount() - 1);
                if (enteredOffline) {
                    LinearLayout offline = vertical();
                    offline.addView(offlineListNotice());
                    addOfflinePlay(offline, items, true);
                    target.addView(offline, 0);
                }
            }
            for (int row = firstNewRow; row < items.size(); row++)
                target.addView(trackRow(items.get(row), items));
            if (items.isEmpty()) target.addView(notice(empty));
            if (!offlineLibrary) syncLikes(result.tracks, targetView);
            if (result.more) {
                LinearLayout more = pill("Показать ещё", null, false,
                    () -> loadPages(target, targetView, current, title, loader, page + 1, items, empty));
                more.setOnClickListener(v -> {
                    more.setEnabled(false);
                    loadPages(target, targetView, current, title, loader, page + 1, items, empty);
                });
                target.addView(more, withTop(10));
            }
        }, error -> {
            if (view != targetView || !current.valid()) return;
            if (page > 1 && target.getChildCount() > 0) {
                target.getChildAt(target.getChildCount() - 1).setEnabled(true);
                failed(MusicApi.explain(error));
            } else status(target, MusicApi.explain(error),
                () -> loadPages(target, targetView, current, title, loader, page, items, empty));
        });
    }

    private void searchGroups(LinearLayout target, MusicApi.Page result) {
        if (result.artists != null && result.artists.length() > 0) {
            target.addView(heading("Исполнители"));
            LinearLayout artists = shelf(target);
            for (int i = 0; i < result.artists.length(); i++) {
                JSONObject item = result.artists.optJSONObject(i);
                if (item == null) continue;
                String name = item.optString("name");
                artists.addView(card(name, "Треков: " + item.optInt("count"), item.optString("art"),
                    "user", () -> openArtist(name)), shelfSpace());
            }
        }
        if (result.albums != null && result.albums.length() > 0) {
            target.addView(heading("Альбомы"));
            LinearLayout albums = shelf(target);
            for (int i = 0; i < result.albums.length(); i++) {
                JSONObject item = result.albums.optJSONObject(i);
                if (item == null) continue;
                String title = item.optString("title");
                albums.addView(card(title, item.optString("artist"), item.optString("art"),
                    "library", () -> openAlbum(item.optLong("id"), title)), shelfSpace());
            }
        }
        if (result.artists != null || result.albums != null) target.addView(heading("Треки"));
    }

    private void library() {
        int targetView = reset(false);
        body.addView(label("Коллекция", 36, TEXT, true));
        LinearLayout section = vertical();
        body.addView(section, withTop(MATCH, 8));
        if (api.user == null) {
            if (restoring) status(section, "Проверяем аккаунт…", null);
            else {
                section.addView(notice("Войди, чтобы открыть любимые треки и свои плейлисты."));
                section.addView(pill("Войти", "user", true, () -> withAccount(null)), withTop(8));
            }
            return;
        }
        LinearLayout shortcuts = horizontal();
        rowAction(shortcuts, "Скачано", "Скачано", "download", false, false, this::openDownloads);
        rowAction(shortcuts, "Новый плейлист", "Создать плейлист", "plus", false, false, this::newPlaylist);
        section.addView(shortcuts, withTop(MATCH, 8));
        section.addView(heading("Плейлисты"));
        LinearLayout shelf = shelf(section);
        shelf.addView(card("Любимое", "Треки с лайком", "", "heart", () -> collection("Любимое", "liked", "heart")), shelfSpace());
        LinearLayout activity = linkGroup(section, "Прослушивания");
        groupedLink(activity, "История", "history", () -> collection("История", "history", "history"));
        groupedLink(activity, "Новинки подписок", "wave", this::openReleases);
        groupedLink(activity, "Подписки на исполнителей", "user", this::openSubscriptions);
        long account = api.user.id;
        run(() -> api.libraryPlaylists(account), playlists -> {
            if (view != targetView) return;
            if (playlists.offline) section.addView(notice("Показаны сохранённые плейлисты · офлайн"), 0);
            else if (android.os.SystemClock.elapsedRealtime() - lastLibraryRefresh > TimeUnit.MINUTES.toMillis(2))
                refreshLibraryCache();
            for (MusicApi.Playlist item : playlists.value)
                shelf.addView(card(item.title, "Треков: " + item.count, item.art, "library", () -> openPlaylist(item)), shelfSpace());
        }, error -> {
            if (view != targetView) return;
            section.addView(notice(MusicApi.explain(error)));
            section.addView(pill("Обновить плейлисты", null, false, this::library), withTop(10));
        });
    }

    private void refreshLibraryCache() {
        MusicApi.User user = api.user;
        if (user == null || !api.hasNetwork()) return;
        if (libraryRefresh != null) libraryRefresh.cancel(false);
        lastLibraryRefresh = android.os.SystemClock.elapsedRealtime();
        libraryRefresh = libraryWorker.schedule(() -> api.syncLibrary(user.id), 150, TimeUnit.MILLISECONDS);
    }

    private TextView offlineListNotice() {
        return notice("Сохранённый список · офлайн. Можно слушать скачанные треки.");
    }

    private void more() {
        reset(false);
        body.addView(label("Ещё", 36, TEXT, true));
        LinearLayout music = linkGroup(body, "Музыка и коллекция");
        groupedLink(music, "Исполнители", "user", this::openArtists);
        groupedLink(music, "Подписки на исполнителей", "heart", this::openSubscriptions);
        groupedLink(music, "Новинки подписок", "wave", this::openReleases);
        groupedLink(music, "Поиск с фильтрами", "search", () -> {
            selectTab(1);
            searchFilters();
        });
        groupedLink(music, "Плейлисты", "library", () -> selectTab(2));
        LinearLayout account = linkGroup(body, "Аккаунт");
        groupedLink(account, "Редактировать профиль", "user", () -> withAccount(this::editProfile));
        groupedLink(account, "Настройки звука и рекомендаций", "settings", () -> showSettings(true));
        if (api.user != null && api.user.staff) {
            LinearLayout staff = linkGroup(body, "Управление сервисом");
            groupedLink(staff, "Загрузить музыку", "plus", () -> editStaffTrack(0));
            groupedLink(staff, "Редактор каталога", "queue", () -> navigate(this::staffCatalog));
            groupedLink(staff, "Состояние сервера", "settings", () -> navigate(this::serverStatus));
            groupedLink(staff, "Пользователи", "user", () -> navigate(this::staffUsers));
        }
    }

    private LinearLayout linkGroup(LinearLayout parent, String title) {
        if (!title.isEmpty()) parent.addView(heading(title), withTop(MATCH, 8));
        LinearLayout group = vertical();
        group.setBackground(surface(this, PANEL, 16));
        group.setClipToOutline(true);
        parent.addView(group, withTop(MATCH, title.isEmpty() ? 14 : 0));
        return group;
    }

    private void screenLink(LinearLayout section, String title, String icon, Runnable action) {
        section.addView(linkRow(title, icon, action, PANEL), withTop(MATCH, 6));
    }

    private void groupedLink(LinearLayout group, String title, String icon, Runnable action) {
        if (group.getChildCount() > 0) {
            View divider = new View(this);
            divider.setBackgroundColor(OUTLINE);
            LinearLayout.LayoutParams line = lp(MATCH, 1);
            line.setMargins(dp(icon == null ? 13 : 45), 0, dp(14), 0);
            group.addView(divider, line);
        }
        group.addView(linkRow(title, icon, action, Color.TRANSPARENT), lp(MATCH, WRAP));
    }

    private LinearLayout linkRow(String title, String icon, Runnable action, int background) {
        LinearLayout row = horizontal();
        row.setMinimumHeight(dp(49));
        row.setPadding(dp(13), dp(9), dp(12), dp(9));
        if (icon != null) row.addView(new Icon(this, icon, VIOLET, 19), lp(22, 24));
        TextView text = label(title, 15, TEXT, true);
        text.setPadding(icon == null ? 0 : dp(10), 0, dp(8), 0);
        row.addView(text, new LinearLayout.LayoutParams(0, WRAP, 1));
        row.addView(new Icon(this, "chevron", MUTED, 15), lp(18, 24));
        clickable(row, title, action, background, background == Color.TRANSPARENT ? 0 : 13);
        return row;
    }

    private void openArtists() {
        String[] search = {""};
        navigate(() -> renderArtists(search));
    }

    private void openSubscriptions() {
        withAccount(() -> navigate(this::renderSubscriptions));
    }

    private void openReleases() {
        withAccount(() -> collection("Новинки подписок", "releases", "wave"));
    }

    private void renderArtists(String[] search) {
        int target = openPage("Исполнители");
        LinearLayout results = vertical();
        inputSearch(body, "Имя исполнителя", search[0], value -> {
            search[0] = value;
            loadArtists(results, target, ++queryTicket, value, 1);
        });
        body.addView(results, withTop(MATCH, 12));
        loadArtists(results, target, ++queryTicket, search[0], 1);
    }

    private void loadArtists(LinearLayout results, int target, int ticket, String query, int page) {
        if (page == 1) status(results, "Загружаем исполнителей…", null);
        run(() -> api.getMobile("artists/?q=" + MusicApi.encode(query) + "&page=" + page), data -> {
            if (view != target || queryTicket != ticket) return;
            if (page == 1) results.removeAllViews();
            else results.removeViewAt(results.getChildCount() - 1);
            String correction = data.optString("corrected_query");
            if (page == 1 && !correction.isEmpty()) results.addView(notice("Результаты по запросу «" + correction + "»"));
            JSONArray entries = data.optJSONArray("results");
            renderArtistRows(results, entries, "Исполнители не найдены.");
            if (data.optInt("page") < data.optInt("pages")) {
                LinearLayout more = pill("Показать ещё", null, false, () -> {});
                more.setOnClickListener(button -> {
                    button.setEnabled(false);
                    loadArtists(results, target, ticket, query, page + 1);
                });
                results.addView(more, withTop(MATCH, 8));
            }
        }, error -> {
            if (view != target || queryTicket != ticket) return;
            if (page == 1) status(results, MusicApi.explain(error), () -> loadArtists(results, target, ticket, query, page));
            else {
                results.getChildAt(results.getChildCount() - 1).setEnabled(true);
                showError(error);
            }
        });
    }

    private void renderSubscriptions() {
        int target = openPage("Подписки на исполнителей");
        LinearLayout results = vertical();
        body.addView(results, withTop(MATCH, 12));
        status(results, "Загружаем подписки…", null);
        run(() -> api.getMobile("subscriptions/"), data -> {
            if (view != target) return;
            results.removeAllViews();
            renderArtistRows(results, data.optJSONArray("results"), "Подпишись на исполнителей, чтобы видеть их новинки.");
        }, error -> { if (view == target) status(results, MusicApi.explain(error), this::renderSubscriptions); });
    }

    private void renderArtistRows(LinearLayout results, JSONArray entries, String empty) {
        if (entries == null || entries.length() == 0) {
            results.addView(notice(empty));
            return;
        }
        for (int i = 0; i < entries.length(); i++) {
            JSONObject artist = entries.optJSONObject(i);
            if (artist == null) continue;
            String name = artist.optString("name");
            boolean available = artist.optBoolean("available", true);
            LinearLayout row = horizontal();
            row.setPadding(dp(9), 0, dp(10), 0);
            row.addView(artCell(artist.optString("art"), "user", 23, dp(48)), lp(48, 48));
            LinearLayout info = vertical();
            info.setPadding(dp(12), 0, 0, 0);
            info.addView(label(name, 16, TEXT, true));
            info.addView(label(available ? "Треков: " + artist.optInt("count") : "Нет опубликованных треков",
                12, MUTED, false));
            row.addView(info, new LinearLayout.LayoutParams(0, WRAP, 1));
            if (available) clickable(row, name, () -> openArtist(name), PANEL, 14);
            else row.setBackground(surface(this, PANEL, 14));
            results.addView(row, withTop(MATCH, 6));
        }
    }

    private void renderArtist(String requested) {
        int target = openPage("Исполнитель");
        LinearLayout section = vertical();
        body.addView(section, withTop(MATCH, 13));
        status(section, "Загружаем страницу исполнителя…", null);
        run(() -> api.getMobile("artist/?name=" + MusicApi.encode(requested)), data -> {
            if (view != target) return;
            section.removeAllViews();
            String name = data.optString("name", requested);
            JSONArray albums = data.optJSONArray("albums");
            LinearLayout hero = vertical();
            hero.setPadding(dp(16), dp(16), dp(16), dp(14));
            hero.setBackground(surface(this, PANEL, 22));
            LinearLayout identity = horizontal();
            identity.addView(artCell(data.optString("art"), "user", 44, dp(94)), lp(94, 94));
            LinearLayout info = vertical();
            info.setPadding(dp(14), 0, 0, 0);
            info.addView(label(name, 27, TEXT, true));
            info.addView(label("Треков: " + data.optInt("count"), 13, MUTED, false), withTop(MATCH, 5));
            identity.addView(info, new LinearLayout.LayoutParams(0, WRAP, 1));
            hero.addView(identity);
            TextView follow = accountAction("", true);
            updateSubscription(follow, data.optBoolean("following"));
            follow.setOnClickListener(button -> withAccount(() -> {
                boolean desired = !follow.isSelected();
                follow.setEnabled(false);
                run(() -> api.followArtist(name, desired), following -> {
                    if (view != target) return;
                    follow.setEnabled(true);
                    updateSubscription(follow, following);
                }, error -> { if (view == target) { follow.setEnabled(true); showError(error); } });
            }));
            hero.addView(follow, withTop(MATCH, 14));
            section.addView(hero);
            if (albums != null && albums.length() > 0) {
                section.addView(heading("Альбомы"));
                LinearLayout shelf = shelf(section);
                for (int i = 0; i < albums.length(); i++) {
                    JSONObject album = albums.optJSONObject(i);
                    if (album == null) continue;
                    long id = album.optLong("id");
                    String title = album.optString("title");
                    int year = album.optInt("year");
                    String caption = (year > 0 ? year + " · " : "") + "Треков: " + album.optInt("count");
                    shelf.addView(card(title, caption, album.optString("art"), "library", () -> openAlbum(id, title)), shelfSpace());
                }
            }
            section.addView(heading("Треки"));
            LinearLayout tracks = vertical();
            inputSearch(section, "Поиск по трекам", "", value -> artistSongs(tracks, target, name, value));
            section.addView(tracks, withTop(MATCH, 8));
            artistSongs(tracks, target, name, "");
        }, error -> { if (view == target) status(section, MusicApi.explain(error), () -> renderArtist(requested)); });
    }

    private void artistSongs(LinearLayout tracks, int target, String name, String query) {
        int ticket = ++queryTicket;
        loadPages(tracks, target, () -> ticket == queryTicket, "", page -> api.artistTracks(name, query, page),
            1, new ArrayList<>(), "Подходящие треки не найдены.");
    }

    private void updateSubscription(TextView button, boolean following) {
        button.setText(following ? "Отписаться" : "Подписаться");
        button.setTextColor(following ? VIOLET : INK);
        button.setBackground(ripple(this, following ? ACTIVE_SURFACE : VIOLET, 24));
        button.setSelected(following);
    }

    private EditText inputSearch(LinearLayout parent, String hint, String initial, Result<String> change) {
        EditText input = searchField(parent, hint, initial, 8);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                if (pendingSearch != null) main.removeCallbacks(pendingSearch);
                String query = value.toString().trim();
                pendingSearch = () -> change.accept(query);
                main.postDelayed(pendingSearch, 320);
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            if (pendingSearch != null) main.removeCallbacks(pendingSearch);
            hideKeyboard();
            change.accept(input.getText().toString().trim());
            return true;
        });
        return input;
    }

    private int openPage(String title) {
        int targetView = reset(true);
        LinearLayout line = horizontal();
        line.addView(button("back", "Назад", TEXT, PANEL, this::backFromDetail), lp(43, 43));
        TextView name = label(title, 27, TEXT, true);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(11), 0, 0, 0);
        line.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1));
        body.addView(line);
        return targetView;
    }

    private int openDetail(String title, String subtitle, String art, String icon) {
        int targetView = openPage(title);
        LinearLayout meta = horizontal();
        meta.addView(artCell(art, icon, 15, dp(94)), lp(94, 94));
        if (!subtitle.isEmpty()) {
            TextView description = label(subtitle, 16, MUTED, false);
            description.setPadding(dp(14), 0, 0, 0);
            meta.addView(description, new LinearLayout.LayoutParams(0, WRAP, 1));
        }
        body.addView(meta, withTop(MATCH, 13));
        return targetView;
    }

    private void openAlbum(MusicApi.Track item) {
        openAlbum(item.id, item.album);
    }

    private void openAlbum(long id, String name) {
        navigate(() -> renderAlbum(id, name));
    }

    private void renderAlbum(long id, String name) {
        int target = openPage(name);
        LinearLayout section = vertical();
        body.addView(section, withTop(MATCH, 12));
        status(section, "Загружаем альбом…", null);
        run(() -> {
            JSONObject data = api.getMobile("albums/" + id + "/");
            return new AlbumData(data, api.tracks(data.getJSONArray("tracks")));
        }, album -> {
            if (view != target) return;
            section.removeAllViews();
            JSONObject data = album.details;
            albumPage = true;
            LinearLayout identity = horizontal();
            identity.addView(artCell(data.optString("art"), "library", 16, dp(102)), lp(102, 102));
            LinearLayout meta = vertical();
            meta.setPadding(dp(14), 0, 0, 0);
            TextView credits = label("", 17, VIOLET, true);
            artistLinks(credits, data.optString("artist"));
            meta.addView(credits);
            String year = data.optInt("year") > 0 ? data.optInt("year") + " · " : "";
            meta.addView(label(year + "Треков: " + data.optInt("count") + " · " +
                formatTime((int) (data.optDouble("seconds", 0) * 1000)), 13, MUTED, false), withTop(MATCH, 7));
            identity.addView(meta, new LinearLayout.LayoutParams(0, WRAP, 1));
            section.addView(identity, withTop(MATCH, 8));
            String key = "album:" + (album.tracks.isEmpty() ? id : album.tracks.get(0).id);
            playbackActions(section, data.optString("title", name), key, "Скачать альбом", album.tracks);
            LinearLayout tracks = vertical();
            section.addView(tracks, withTop(MATCH, 10));
            showTracks(tracks, album.tracks, target);
        }, error -> { if (view == target) status(section, MusicApi.explain(error), () -> renderAlbum(id, name)); });
    }

    private static final class AlbumData {
        final JSONObject details;
        final List<MusicApi.Track> tracks;
        AlbumData(JSONObject details, List<MusicApi.Track> tracks) { this.details = details; this.tracks = tracks; }
    }

    private void openPlaylist(MusicApi.Playlist item) {
        navigate(() -> renderPlaylist(item.id, item.title, "", "manual", false));
    }

    private void playbackActions(LinearLayout parent, String title, String key, String download,
                                 List<MusicApi.Track> tracks) {
        if (tracks.isEmpty()) return;
        LinearLayout actions = horizontal();
        rowAction(actions, "Слушать", "Слушать", "play", true, false,
            () -> withAccount(() -> startTracks(tracks, 0, false, false, albumPage)));
        if (download != null) rowAction(actions, "Скачать", download, "download", false, false,
            () -> withAccount(() -> enqueue(key, title, tracks)));
        parent.addView(actions, withTop(MATCH, 14));
    }

    private void rowAction(LinearLayout row, String text, String description, String icon,
                           boolean primary, boolean active, Runnable action) {
        int ink = primary ? INK : active ? VIOLET : TEXT;
        boolean stacked = compactActions();
        LinearLayout item = stacked ? vertical() : horizontal();
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(8), dp(8), dp(8), dp(8));
        item.addView(new Icon(this, icon, ink, 19), lp(22, 24));
        TextView caption = label(text, 14, ink, true);
        caption.setGravity(Gravity.CENTER);
        caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams captionSpace = lp(WRAP, WRAP);
        if (stacked) captionSpace.topMargin = dp(3);
        else captionSpace.leftMargin = dp(5);
        item.addView(caption, captionSpace);
        clickable(item, description, action, primary ? VIOLET : active ? ACTIVE_SURFACE : PANEL, 13);
        item.setSelected(active);
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, MATCH, 1);
        if (row.getChildCount() > 0) position.leftMargin = dp(10);
        row.addView(item, position);
        row.setMinimumHeight(dp(48));
    }

    private boolean compactActions() {
        android.content.res.Configuration configuration = getResources().getConfiguration();
        return configuration.screenWidthDp < 275 * configuration.fontScale;
    }

    private void renderPlaylist(long id, String name, String query, String sort, boolean editing) {
        MusicApi.User user = api.user;
        if (user == null) return;
        int target = openPage(name);
        LinearLayout section = vertical();
        body.addView(section, withTop(MATCH, 12));
        status(section, "Загружаем плейлист…", null);
        run(() -> {
            MusicApi.LibraryValue<JSONObject> data = api.libraryPlaylist(user.id, id, query, sort);
            return new MusicApi.LibraryValue<>(
                new AlbumData(data.value, api.tracks(data.value.getJSONArray("tracks"))), data.offline);
        }, response -> {
            if (view != target) return;
            offlineLibrary = response.offline;
            AlbumData result = response.value;
            section.removeAllViews();
            JSONObject data = result.details;
            String title = data.optString("title", name);
            LinearLayout identity = horizontal();
            String art = data.isNull("cover_url") ? "" : data.optString("cover_url");
            identity.addView(artCell(art, "library", 14, dp(72)), lp(72, 72));
            TextView caption = label("Треков: " + data.optInt("track_count"), 15, MUTED, false);
            caption.setPadding(dp(12), 0, 0, 0);
            identity.addView(caption, new LinearLayout.LayoutParams(0, WRAP, 1));
            section.addView(identity);
            String description = data.optString("description");
            if (!description.isEmpty()) section.addView(notice(description));
            if (offlineLibrary) {
                section.addView(offlineListNotice());
                addOfflinePlay(section, result.tracks, false);
                if (!query.isEmpty() || !sort.equals("manual")) section.addView(notice("Показан полный список в порядке плейлиста."));
                section.addView(heading("Треки"));
                showTracks(section, result.tracks, target);
                return;
            }
            playbackActions(section, title, "playlist:" + id,
                data.optBoolean("manual") ? "Скачать плейлист" : null, result.tracks);
            LinearLayout controls = linkGroup(section, "");
            groupedLink(controls, "Поиск и сортировка", "search", () -> playlistFilter(id, title, query, sort, editing));
            groupedLink(controls, "Редактировать плейлист", "settings", () -> playlistForm(id, title, description, !art.isEmpty()));
            groupedLink(controls, editing ? "Готово" : "Управление треками", "queue",
                () -> replacePlaylist(id, title, query, sort, !editing));
            section.addView(heading("Треки"));
            String correction = data.optString("corrected_query");
            if (!correction.isEmpty()) section.addView(notice("Результаты по запросу «" + correction + "»"));
            if (editing) playlistTrackControls(section, id, data, result.tracks, target);
            else showTracks(section, result.tracks, target);
        }, error -> { if (view == target) status(section, MusicApi.explain(error), () -> renderPlaylist(id, name, query, sort, editing)); });
    }

    private void replacePlaylist(long id, String title, String query, String sort, boolean editing) {
        screen = () -> renderPlaylist(id, title, query, sort, editing);
        screen.run();
    }

    private void playlistFilter(long id, String title, String query, String sort, boolean editing) {
        Dialog dialog = new Dialog(this);
        LinearLayout panel = accountPanel(dialog, "Поиск и сортировка");
        EditText text = formField(panel, "Поиск по плейлисту", query, false);
        String[] names = {"Мой порядок", "По названию", "По исполнителю", "Сначала новые", "Сначала старые", "По длительности"};
        String[] values = {"manual", "title", "artist", "newest", "oldest", "duration"};
        int[] selected = {java.util.Arrays.asList(values).indexOf(sort)};
        if (selected[0] < 0) selected[0] = 0;
        TextView order = settingsAction(panel, names[selected[0]], false, () -> {});
        order.setOnClickListener(view -> new AlertDialog.Builder(this).setTitle("Сортировка")
            .setSingleChoiceItems(names, selected[0], (choice, position) -> {
                selected[0] = position;
                order.setText(names[position]);
                choice.dismiss();
            }).show());
        settingsAction(panel, "Показать", true, () -> {
            dialog.dismiss();
            replacePlaylist(id, title, text.getText().toString().trim(), values[selected[0]], editing);
        });
        settingsDialog = dialog;
        showPanel(dialog, panel);
    }

    private void playlistTrackControls(LinearLayout section, long id, JSONObject data,
                                       List<MusicApi.Track> tracks, int target) {
        if (tracks.isEmpty()) { section.addView(notice("Здесь пока нет треков.")); return; }
        long revision = data.optLong("revision");
        Set<Long> selected = new java.util.LinkedHashSet<>();
        TextView apply = accountAction("Действия с выбранными", false);
        apply.setEnabled(false);
        apply.setOnClickListener(view -> {
            List<Long> ids = new ArrayList<>(selected);
            new AlertDialog.Builder(this).setTitle("Выбрано: " + ids.size())
                .setItems(new String[]{"Копировать", "Перенести", "Убрать из плейлиста"}, (dialog, position) -> {
                    if (position == 2) confirm("Убрать выбранные треки?", () ->
                        playlistOperation(id, revision, "remove", ids, null, null, target));
                    else playlistTarget(id, revision, position == 0 ? "copy" : "move", ids, target);
                }).show();
        });
        section.addView(apply, withTop(MATCH, 9));
        for (int i = 0; i < tracks.size(); i++) {
            MusicApi.Track track = tracks.get(i);
            LinearLayout row = horizontal();
            CheckBox select = new CheckBox(this);
            select.setTextColor(TEXT);
            select.setText(track.title);
            select.setOnCheckedChangeListener((button, checked) -> {
                if (checked) selected.add(track.id); else selected.remove(track.id);
                apply.setEnabled(!selected.isEmpty());
                apply.setText(selected.isEmpty() ? "Действия с выбранными" : "Действия · " + selected.size());
            });
            row.addView(select, new LinearLayout.LayoutParams(0, WRAP, 1));
            if (data.optBoolean("manual")) {
                if (i > 0) moveControl(row, "Поднять " + track.title, "↑", id, revision, track.id, tracks.get(i - 1).id, target);
                if (i + 1 < tracks.size()) {
                    Long before = i + 2 < tracks.size() ? tracks.get(i + 2).id : null;
                    moveControl(row, "Опустить " + track.title, "↓", id, revision, track.id, before, target);
                }
            }
            section.addView(row, lp(MATCH, 48));
        }
    }

    private void moveControl(LinearLayout row, String label, String icon, long id, long revision, long track, Long before, int target) {
        TextView control = label(icon, 22, VIOLET, true);
        control.setGravity(Gravity.CENTER);
        clickable(control, label, () -> playlistOperation(id, revision, "reorder", Collections.singletonList(track),
            before, null, target), PANEL, 9);
        row.addView(control, lp(38, 40));
    }

    private void playlistTarget(long id, long revision, String action, List<Long> tracks, int target) {
        run(api::playlists, items -> {
            if (view != target) return;
            items.removeIf(item -> item.id == id);
            if (items.isEmpty()) { failed("Нет другого плейлиста."); return; }
            String[] names = new String[items.size()];
            for (int i = 0; i < names.length; i++) names[i] = items.get(i).title;
            new AlertDialog.Builder(this).setTitle("Плейлист назначения").setItems(names, (dialog, position) ->
                playlistOperation(id, revision, action, tracks, null, items.get(position).id, target)).show();
        }, this::showError);
    }

    private int playlistWriteView = -1;

    private void playlistOperation(long id, long revision, String action, List<Long> tracks, Long before,
                                   Long destination, int target) {
        if (view != target || playlistWriteView == target) return;
        playlistWriteView = target;
        run(() -> { api.managePlaylist(id, revision, action, tracks, before, destination); return null; }, result -> {
            playlistWriteView = -1;
            refreshLibraryCache();
            if (view == target && screen != null) screen.run();
        }, error -> {
            playlistWriteView = -1;
            if (view != target) return;
            showError(error);
            if (error instanceof MusicApi.Failure && ((MusicApi.Failure) error).status == 409) screen.run();
        });
    }

    private void playlistForm(long id, String title, String description, boolean hasCover) {
        Dialog dialog = new Dialog(this);
        LinearLayout form = accountPanel(dialog, "Редактировать плейлист");
        EditText name = formField(form, "Название", title, false);
        EditText about = formField(form, "Описание", description, true);
        Map<String, Uri> files = new HashMap<>();
        fileControl(form, "Выбрать обложку", "image/*", "cover", files, dialog::isShowing);
        boolean[] clear = {false};
        if (hasCover) form.addView(settingsSwitch("Удалить текущую обложку", false, value -> clear[0] = value));
        int target = view;
        TextView save = settingsAction(form, "Сохранить", true, () -> {});
        save.setOnClickListener(button -> {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("title", name.getText().toString().trim());
            fields.put("description", about.getText().toString());
            Map<String, Uri> selected = new HashMap<>(files);
            if (clear[0] && !selected.containsKey("cover")) fields.put("cover-clear", "on");
            button.setEnabled(false);
            run(() -> api.multipart("playlists/" + id + "/", fields, selected), data -> {
                refreshLibraryCache();
                dialog.dismiss();
                api.refreshArtwork();
                if (view == target) replacePlaylist(id, data.optString("title", title), "", "manual", false);
            }, error -> { button.setEnabled(true); showError(error); });
        });
        settingsAction(form, "Удалить плейлист", false, () -> confirm("Удалить плейлист «" + title + "»?", () ->
            run(() -> { api.deletePlaylist(id); return null; }, ignored -> {
                refreshLibraryCache();
                dialog.dismiss();
                if (view == target) selectTab(2);
            }, this::showError)));
        settingsDialog = dialog;
        showPanel(dialog, form);
    }

    private void editProfile() { navigate(this::renderProfile); }

    private void renderProfile() {
        MusicApi.User user = api.user;
        if (user == null) { backFromDetail(); return; }
        int target = openPage("Редактировать профиль");
        LinearLayout section = vertical();
        body.addView(section, withTop(MATCH, 10));
        status(section, "Загружаем профиль…", null);
        run(() -> api.readProfile(user.id), profile -> {
            if (view == target) profileForm(section, target, profile);
        }, error -> { if (view == target) status(section, MusicApi.explain(error), this::renderProfile); });
    }

    private void profileForm(LinearLayout section, int target, MusicApi.User user) {
        section.removeAllViews();
        EditText name = formField(section, "Отображаемое имя", user.displayName, false);
        EditText bio = formField(section, "О себе", user.bio, true);
        TextView save = settingsAction(section, "Сохранить профиль", true, () -> {});
        save.setOnClickListener(button -> {
            String displayName = name.getText().toString().trim();
            String details = bio.getText().toString();
            button.setEnabled(false);
            run(() -> api.saveProfile(displayName, details), current -> {
                updateProfile();
                if (view == target) backFromDetail();
                failed("Профиль сохранён.");
            }, error -> { button.setEnabled(true); showError(error); });
        });
    }

    private EditText formField(LinearLayout form, String title, String value, boolean multiline) {
        form.addView(label(title, 14, MUTED, true), withTop(MATCH, 12));
        EditText input = edit(title, value, InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        if (multiline) input.setMinLines(3); else input.setSingleLine(true);
        input.setPadding(dp(12), dp(9), dp(12), dp(9));
        input.setBackground(surface(this, PANEL, 12));
        form.addView(input, withTop(MATCH, 5));
        return input;
    }

    private void confirm(String title, Runnable action) {
        new AlertDialog.Builder(this).setTitle(title).setNegativeButton("Отмена", null)
            .setPositiveButton("Подтвердить", (dialog, button) -> action.run()).show();
    }

    private void fileControl(LinearLayout section, String title, String mime, String key, Map<String, Uri> files, Current current) {
        TextView control = settingsAction(section, title, false, () -> {});
        control.setOnClickListener(view -> chooseDocument(mime, uri -> {
            if (!current.valid()) return;
            files.put(key, uri);
            control.setText(key.equals("audio") ? "Аудиофайл выбран" : "Обложка выбрана");
        }));
    }

    private void chooseDocument(String mime, Result<Uri> receive) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        fileSelection = receive;
        try { startActivityForResult(intent, PICK_DOCUMENT); }
        catch (ActivityNotFoundException missing) {
            fileSelection = null;
            failed("Приложение для выбора файла не найдено.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_DOCUMENT) return;
        Result<Uri> receive = fileSelection;
        fileSelection = null;
        if (result != RESULT_OK || receive == null || data == null) return;
        Uri uri = data.getData();
        if (uri != null && "content".equals(uri.getScheme()) && checkUriPermission(uri, Process.myPid(),
            Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) receive.accept(uri);
    }

    private void staffCatalog() {
        int target = openPage("Редактор каталога");
        screenLink(body, "Загрузить музыку", "plus", () -> editStaffTrack(0));
        LinearLayout results = vertical();
        String[] search = {""};
        boolean[] drafts = {false};
        Runnable first = () -> loadStaffList(results, target, ++queryTicket,
            "staff/tracks/?visibility=" + (drafts[0] ? "drafts" : ""), search[0], 1, false);
        inputSearch(body, "Название или исполнитель", "", query -> { search[0] = query; first.run(); });
        body.addView(settingsSwitch("Только черновики", false, enabled -> { drafts[0] = enabled; first.run(); }));
        body.addView(results, withTop(MATCH, 10));
        first.run();
    }

    private void staffUsers() {
        int target = openPage("Пользователи");
        LinearLayout results = vertical();
        inputSearch(body, "Поиск по логину", "", query ->
            loadStaffList(results, target, ++queryTicket, "staff/users/?", query, 1, true));
        body.addView(results, withTop(MATCH, 10));
        loadStaffList(results, target, ++queryTicket, "staff/users/?", "", 1, true);
    }

    private void loadStaffList(LinearLayout list, int target, int ticket, String path, String query, int page, boolean users) {
        if (page == 1) status(list, "Загружаем список…", null);
        run(() -> api.getMobile(path + "&q=" + MusicApi.encode(query) + "&page=" + page), data -> {
            if (view != target || queryTicket != ticket) return;
            if (page == 1) list.removeAllViews();
            else list.removeViewAt(list.getChildCount() - 1);
            JSONArray rows = data.optJSONArray("results");
            if (rows == null || rows.length() == 0) { list.addView(notice("Ничего не найдено.")); return; }
            for (int i = 0; i < rows.length(); i++) {
                JSONObject item = rows.optJSONObject(i);
                if (item == null) continue;
                if (users) {
                    String caption = item.optString("username") + (item.optBoolean("is_staff") ? " · Сотрудник" : "") +
                        (item.optBoolean("active") ? "" : " · Отключён");
                    list.addView(notice(caption));
                } else {
                    long id = item.optLong("id");
                    String caption = item.optString("title") + " · " + item.optString("artist") +
                        (item.optBoolean("published") ? "" : " · Черновик");
                    screenLink(list, caption, "settings", () -> editStaffTrack(id));
                }
            }
            if (data.optInt("page") < data.optInt("pages")) {
                LinearLayout more = pill("Показать ещё", null, false, () -> {});
                more.setOnClickListener(button -> {
                    button.setEnabled(false);
                    loadStaffList(list, target, ticket, path, query, page + 1, users);
                });
                list.addView(more, withTop(MATCH, 9));
            }
        }, error -> {
            if (view != target || queryTicket != ticket) return;
            if (page == 1) status(list, MusicApi.explain(error), () -> loadStaffList(list, target, ticket, path, query, page, users));
            else { list.getChildAt(list.getChildCount() - 1).setEnabled(true); showError(error); }
        });
    }

    private void serverStatus() {
        int target = openPage("Состояние сервера");
        LinearLayout panel = vertical();
        body.addView(panel, withTop(MATCH, 12));
        status(panel, "Загружаем состояние сервера…", null);
        run(api::diskStatus, data -> {
            if (view != target) return;
            panel.removeAllViews();
            panel.addView(heading(data.optString("label")));
            panel.addView(notice(data.optString("message")));
            String[] labels = {"Свободно", "Занято", "Объём раздела"};
            String[] keys = {"free_gb", "used_gb", "total_gb"};
            for (int i = 0; i < keys.length; i++)
                panel.addView(notice(labels[i] + " · " + (data.isNull(keys[i]) ? "—" : data.optString(keys[i]) + " ГБ")));
            screenLink(panel, "Обновить", "refresh", this::serverStatus);
        }, error -> { if (view == target) status(panel, MusicApi.explain(error), this::serverStatus); });
    }

    private void editStaffTrack(long id) { navigate(() -> renderStaffTrack(id)); }

    private void renderStaffTrack(long id) {
        int target = openPage(id == 0 ? "Загрузить музыку" : "Редактор трека");
        LinearLayout form = vertical();
        body.addView(form, withTop(MATCH, 10));
        if (id == 0) staffTrackForm(form, target, id, new JSONObject());
        else {
            status(form, "Загружаем трек…", null);
            run(() -> api.getMobile("staff/tracks/" + id + "/"), data -> {
                if (view == target) staffTrackForm(form, target, id, data);
            }, error -> { if (view == target) status(form, MusicApi.explain(error), () -> renderStaffTrack(id)); });
        }
    }

    private void staffTrackForm(LinearLayout form, int target, long id, JSONObject data) {
        form.removeAllViews();
        String[] labels = {"Название", "Исполнитель", "Альбом", "Жанр"};
        String[] keys = {"title", "artist", "album", "genre"};
        EditText[] fields = new EditText[keys.length];
        for (int i = 0; i < keys.length; i++) fields[i] = formField(form, labels[i], data.optString(keys[i]), false);
        Map<String, Uri> files = new HashMap<>();
        if (id == 0) fileControl(form, "Выбрать аудиофайл", "audio/*", "audio", files, () -> view == target);
        fileControl(form, "Выбрать обложку", "image/*", "cover", files, () -> view == target);
        boolean[] published = {data.optBoolean("published", true)};
        boolean canPublish = id == 0 || data.optBoolean("can_publish");
        if (canPublish) form.addView(settingsSwitch("Опубликовать", published[0], value -> published[0] = value));
        TextView save = settingsAction(form, id == 0 ? "Загрузить трек" : "Сохранить изменения", true, () -> {});
        save.setOnClickListener(button -> {
            if (id == 0 && !files.containsKey("audio")) { failed("Выбери аудиофайл."); return; }
            Map<String, String> values = new LinkedHashMap<>();
            for (int i = 0; i < keys.length; i++) values.put(keys[i], fields[i].getText().toString().trim());
            if (canPublish) values.put("published", Boolean.toString(published[0]));
            button.setEnabled(false);
            Map<String, Uri> selected = new HashMap<>(files);
            String path = id == 0 ? "staff/tracks/new/" : "staff/tracks/" + id + "/";
            run(() -> api.multipart(path, values, selected), result -> {
                api.refreshArtwork();
                if (view == target) backFromDetail();
                failed(id == 0 ? "Трек загружен." : "Трек сохранён.");
            }, error -> { button.setEnabled(true); showError(error); });
        });
        if (data.optBoolean("can_delete")) screenLink(form, "Удалить трек", "close", () -> confirm("Удалить трек из каталога?", () ->
            run(() -> { api.deleteStaffTrack(id); return null; }, result -> {
                if (view == target) backFromDetail();
            }, this::showError)));
    }

    private void collection(String title, String kind, String icon) {
        navigate(() -> renderCollection(title, kind));
    }

    private void renderCollection(String title, String kind) {
        int targetView = openPage(title);
        LinearLayout list = vertical();
        body.addView(list, withTop(MATCH, 12));
        MusicApi.User user = api.user;
        boolean favorites = kind.equals("liked");
        if (favorites && user == null) return;
        loadPages(list, targetView, () -> true, "", page -> favorites ? api.favorites(user.id, page) : api.collection(kind, page),
            1, new ArrayList<>(), kind.equals("releases") ? "Здесь появятся новые треки исполнителей из подписок." : "Здесь пока нет треков.");
    }

    private void addOfflinePlay(LinearLayout parent, List<MusicApi.Track> tracks, boolean favorites) {
        parent.addView(pill("Слушать скачанное", "play", true, () -> withAccount(() -> {
            long account = api.user.id;
            boolean album = albumPage;
            int target = view;
            List<MusicApi.Track> visible = new ArrayList<>(tracks);
            run(() -> savedTracks(account, favorites ? api.savedFavorites(account) : visible), saved -> {
                if (view != target || api.user == null || api.user.id != account) return;
                if (saved.isEmpty()) failed("В этом списке пока нет скачанных треков.");
                else startTracks(saved, 0, false, true, album);
            }, this::showError);
        })), withTop(MATCH, 7));
    }

    private List<MusicApi.Track> savedTracks(long account, List<MusicApi.Track> tracks) {
        List<MusicApi.Track> saved = new ArrayList<>();
        for (MusicApi.Track track : tracks) if (downloads.available(account, track.id) != null) saved.add(track);
        return saved;
    }

    private void showTracks(LinearLayout section, List<MusicApi.Track> tracks, int targetView) {
        if (tracks.isEmpty()) {
            section.addView(notice("Здесь пока нет треков."));
            return;
        }
        likesFrom(tracks);
        for (MusicApi.Track item : tracks) section.addView(trackRow(item, tracks));
        if (!downloadPage && !offlineLibrary) syncLikes(tracks, targetView);
    }

    private void openDownloads() { navigate(this::renderDownloads); }

    private void renderDownloads() {
        MusicApi.User user = api.user;
        if (user == null) return;
        openDetail("Скачано", "Музыка на этом устройстве", "", "download");
        downloadPage = true;
        usedStorage = label("", 14, MUTED, false);
        body.addView(usedStorage, withTop(MATCH, 12));
        downloadJobs = vertical();
        body.addView(downloadJobs, withTop(MATCH, 12));
        downloadedTracks = vertical();
        body.addView(downloadedTracks, withTop(MATCH, 12));
        downloadsChanged();
    }

    private void saveTrack(MusicApi.Track track) {
        enqueue("track:" + track.id, track.title, Collections.singletonList(track));
    }

    private void enqueue(String key, String title, List<MusicApi.Track> tracks) {
        MusicApi.User user = api.user;
        if (user == null) return;
        run(() -> {
            if (api.user == null || api.user.id != user.id) return false;
            if (!downloadQueue.enqueue(user.id, key, title, tracks)) return false;
            try {
                if (api.user == null || api.user.id != user.id) throw new IllegalStateException("Account changed");
                getApplicationContext().startForegroundService(new Intent(this, DownloadService.class));
            } catch (IllegalStateException | SecurityException blocked) {
                for (DownloadQueue.Job job : downloadQueue.jobs(user.id))
                    if (job.key.equals(key)) downloadQueue.cancel(job);
                throw new MusicApi.Failure(0, "Открой «Скачано» и повтори загрузку.");
            }
            return true;
        }, added -> Toast.makeText(this, added ? "Добавлено в «Скачано»." : "Загрузка уже в очереди.",
            Toast.LENGTH_SHORT).show(), error -> failed(error instanceof MusicApi.Failure ? error.getMessage()
                : "Не удалось добавить загрузку. Проверь свободное место на устройстве."));
    }

    private void openOfflineGroup(DownloadQueue.Job job) { navigate(() -> renderOfflineGroup(job)); }

    private void renderOfflineGroup(DownloadQueue.Job job) {
        openDetail(job.title, "Музыка на этом устройстве", "", "download");
        downloadPage = true;
        offlineGroup = job;
        albumPage = job.key.startsWith("album:");
        downloadedTracks = vertical();
        body.addView(downloadedTracks, withTop(MATCH, 12));
        refreshDownloadedTracks();
    }

    private void downloadsChanged() {
        if (dead) return;
        updateDownloadButton();
        refreshDownloadBadges();
        if (api.user == null || downloadedTracks == null) return;
        List<DownloadQueue.Job> jobs = downloadQueue.jobs(api.user.id);
        StringBuilder stamp = new StringBuilder().append(api.user.id);
        if (downloadJobs != null) {
            if (!new ArrayList<>(downloadCards.keySet()).equals(jobs)) {
                downloadCards.clear();
                downloadJobs.removeAllViews();
                if (!jobs.isEmpty()) downloadJobs.addView(heading("Загрузки"));
                for (DownloadQueue.Job job : jobs) {
                    DownloadCard card = new DownloadCard(job);
                    downloadCards.put(job, card);
                    downloadJobs.addView(card.panel, withTop(MATCH, 7));
                }
            }
            for (DownloadCard card : downloadCards.values()) card.update();
        }
        for (DownloadQueue.Job job : jobs)
            stamp.append('|').append(job.key).append(':').append(job.state).append(':').append(job.completed);
        String nextStamp = stamp.toString();
        if (!nextStamp.equals(downloadStamp)) {
            downloadStamp = nextStamp;
            refreshDownloadedTracks();
        }
    }

    private void refreshDownloadedTracks() {
        MusicApi.User user = api.user;
        if (user == null || downloadedTracks == null) return;
        int request = ++storageRequest;
        int targetView = view;
        DownloadQueue.Job group = offlineGroup;
        run(() -> {
            List<MusicApi.Track> tracks = group == null ? downloads.tracks(user.id) : downloadQueue.savedTracks(group);
            return new DownloadedContent(tracks, group == null ? downloads.bytes(user.id) : 0);
        }, result -> {
            if (view != targetView || storageRequest != request || api.user == null || api.user.id != user.id) return;
            if (usedStorage != null) {
                String space = android.text.format.Formatter.formatFileSize(this, result.bytes);
                usedStorage.setText("Занято " + space + " · Треков " + result.tracks.size());
                Set<Long> ids = new HashSet<>();
                for (MusicApi.Track track : result.tracks) ids.add(track.id);
                savedDownloadIds = ids;
                for (DownloadCard card : downloadCards.values()) card.update();
            }
            downloadedTracks.removeAllViews();
            likeControls.removeIf(control -> !control.button.isAttachedToWindow());
            if (result.tracks.isEmpty()) {
                downloadedTracks.addView(notice(group == null
                    ? "Чтобы сохранить трек, выбери «Скачать» в его меню." : "В этой подборке пока нет скачанных треков."));
                return;
            }
            downloadedTracks.addView(pill("Слушать", "play", true, () -> startTracks(result.tracks, 0, false, true, albumPage)));
            showTracks(downloadedTracks, result.tracks, targetView);
        }, this::showError);
    }

    private static final class DownloadedContent {
        final List<MusicApi.Track> tracks;
        final long bytes;
        DownloadedContent(List<MusicApi.Track> tracks, long bytes) { this.tracks = tracks; this.bytes = bytes; }
    }

    private final class DownloadCard {
        final DownloadQueue.Job job;
        final LinearLayout panel = vertical();
        final TextView state = label("", 13, MUTED, false);
        final ProgressBar progress = new ProgressBar(MainActivity.this, null, android.R.attr.progressBarStyleHorizontal);
        final LinearLayout controls = horizontal();
        DownloadQueue.State last;
        int lastSaved = -1;

        DownloadCard(DownloadQueue.Job job) {
            this.job = job;
            panel.setPadding(dp(13), dp(12), dp(13), dp(10));
            panel.setBackground(surface(MainActivity.this, PANEL, 15));
            panel.addView(label(job.title, 16, TEXT, true));
            panel.addView(state, withTop(MATCH, 5));
            progress.setMax(1000);
            progress.setProgressTintList(ColorStateList.valueOf(VIOLET));
            panel.addView(progress, lp(MATCH, 11));
            panel.addView(controls, lp(MATCH, WRAP));
        }

        void update() {
            DownloadQueue.State current = job.state;
            int saved = job.completed;
            if (!job.busy()) {
                saved = 0;
                for (MusicApi.Track track : job.tracks)
                    if (savedDownloadIds.contains(track.id)) saved++;
            }
            String count = "Скачано " + Math.min(saved, job.tracks.size()) + " / " + job.tracks.size();
            String text = count;
            if (current == DownloadQueue.State.RUNNING) {
                if (!job.current.isEmpty()) text += "\n" + job.current;
                if (job.percent >= 0) text += " · " + job.percent + "%";
            } else if (current == DownloadQueue.State.QUEUED) text += " · В очереди";
            else if (current == DownloadQueue.State.CANCELLING) text += " · Отменяем…";
            else if (!job.message.isEmpty()) text += "\n" + job.message;
            if (!TextUtils.equals(text, state.getText())) state.setText(text);
            progress.setVisibility(job.busy() ? View.VISIBLE : View.GONE);
            progress.setIndeterminate(current == DownloadQueue.State.RUNNING && job.percent < 0 && saved == 0);
            progress.setProgress(job.progress());
            if (last == current && lastSaved == saved) return;
            last = current;
            lastSaved = saved;
            controls.removeAllViews();
            if (job.group() && saved > 0) downloadAction("Открыть", () -> openOfflineGroup(job));
            if (current == DownloadQueue.State.RUNNING || current == DownloadQueue.State.QUEUED)
                downloadAction("Отменить", () -> run(() -> { downloadQueue.cancel(job); return null; }, ignored -> {}, MainActivity.this::showError));
            if (!job.busy() && saved < job.tracks.size())
                downloadAction("Повторить", () -> enqueue(job.key, job.title, job.tracks));
            if (!job.busy() && current != DownloadQueue.State.DONE)
                downloadAction("Убрать", () -> run(() -> { downloadQueue.dismiss(job); return null; }, ignored -> {}, MainActivity.this::showError));
        }

        private void downloadAction(String caption, Runnable action) {
            TextView button = label(caption, 13, VIOLET, true);
            button.setGravity(Gravity.CENTER);
            button.setMinimumHeight(dp(44));
            clickable(button, caption + " · " + job.title, action, Color.TRANSPARENT, 10);
            controls.addView(button, new LinearLayout.LayoutParams(0, WRAP, 1));
        }
    }

    private void removeDownload(MusicApi.Track track) {
        MusicApi.User user = api.user;
        if (user == null) return;
        run(() -> { downloads.remove(user.id, track.id); return null; }, ignored -> {
            Toast.makeText(this, "Загрузка удалена.", Toast.LENGTH_SHORT).show();
            downloadsChanged();
            refreshDownloadedTracks();
        }, this::showError);
    }

    private LinearLayout trackRow(MusicApi.Track item, List<MusicApi.Track> queue) {
        LinearLayout row = horizontal();
        LinearLayout track = horizontal();
        track.setMinimumHeight(dp(56));
        track.setPadding(0, dp(5), 0, dp(5));
        String art = offlineLibrary ? Downloads.COVER_PREFIX + item.id : item.art;
        track.addView(artCell(art, "wave", 8, dp(44)), lp(44, 44));
        LinearLayout info = vertical();
        info.setPadding(dp(10), 0, 0, 0);
        info.addView(oneLine(item.title, 15, TEXT, true));
        TextView artist = artistLabel(14, false, true);
        artistLinks(artist, item.artist);
        info.addView(artist, withTop(WRAP, 2));
        if (!downloadPage && api.user != null) {
            TextView downloaded = label("Скачано", 11, MUTED, true);
            info.addView(downloaded, withTop(MATCH, 3));
            downloaded.setVisibility(downloads.available(api.user.id, item.id) != null ? View.VISIBLE : View.GONE);
            downloadBadges.put(downloaded, item.id);
        }
        track.addView(info, new LinearLayout.LayoutParams(0, WRAP, 1));
        clickable(track, "Слушать " + item.title + ", " + item.artist,
            () -> withAccount(() -> playTrack(queue, item)), BG, 8);
        row.addView(track, new LinearLayout.LayoutParams(0, WRAP, 1));
        FrameLayout heart = button("heart", "Добавить в любимое", MUTED, Color.TRANSPARENT,
            () -> withAccount(() -> toggleLike(item)));
        LikeControl control = new LikeControl(item.id, heart);
        likeControls.add(control);
        sync(control);
        row.addView(heart, lp(48, 48));
        row.addView(button("dots", "Действия с треком " + item.title, MUTED, Color.TRANSPARENT,
            () -> trackMenu(item)), lp(48, 48));
        return row;
    }

    private void refreshDownloadBadges() {
        if (api.user == null || downloadBadges.isEmpty()) return;
        long account = api.user.id;
        downloadBadges.entrySet().removeIf(entry -> !entry.getKey().isAttachedToWindow());
        for (Map.Entry<TextView, Long> badge : downloadBadges.entrySet())
            badge.getKey().setVisibility(downloads.available(account, badge.getValue()) != null ? View.VISIBLE : View.GONE);
    }

    private void trackMenu(MusicApi.Track item) {
        List<String> labels = new ArrayList<>();
        List<Runnable> choices = new ArrayList<>();
        boolean saved = api.user != null && downloads.available(api.user.id, item.id) != null;
        labels.add(saved ? "Удалить загрузку" : "Скачать");
        choices.add(saved ? () -> removeDownload(item) : () -> withAccount(() -> saveTrack(item)));
        labels.add("Играть следующим");
        choices.add(() -> addToQueue(item, true));
        labels.add("В конец очереди");
        choices.add(() -> addToQueue(item, false));
        if (downloadPage) {
            trackMenuPanel(item.title, labels, choices);
            return;
        }
        if (!item.album.isEmpty()) {
            labels.add("Альбом · " + item.album);
            choices.add(() -> openAlbum(item));
        }
        labels.add("Поиск по исполнителю · " + item.artist);
        choices.add(() -> {
            query = item.artist.split(";")[0].trim();
            selectTab(1);
        });
        labels.add("Добавить в плейлист");
        choices.add(() -> withAccount(() -> addToPlaylist(item)));
        labels.add("Скрыть трек из рекомендаций");
        choices.add(() -> withAccount(() -> hideRecommendation(item, null)));
        for (String credit : item.artist.split(";")) {
            String artist = credit.replaceAll("[\\s\\p{Z}]+", " ").trim();
            if (artist.isEmpty()) continue;
            labels.add("Страница исполнителя · " + artist);
            choices.add(() -> openArtist(artist));
            labels.add("Скрыть исполнителя · " + artist);
            choices.add(() -> withAccount(() -> hideRecommendation(item, artist)));
        }
        if (api.user != null && api.user.staff) {
            labels.add("Редактор трека");
            choices.add(() -> editStaffTrack(item.id));
        }
        trackMenuPanel(item.title, labels, choices);
    }

    private void addToQueue(MusicApi.Track item, boolean next) {
        withAccount(() -> {
            if (player == null) { failed("Плеер запускается. Попробуй ещё раз."); return; }
            if (!player.enqueueTrack(item, next)) {
                failed("Для офлайн-очереди сначала скачай трек.");
                return;
            }
            Toast.makeText(this, next ? "Трек будет следующим." : "Трек добавлен в конец очереди.", Toast.LENGTH_SHORT).show();
        });
    }

    private void trackMenuPanel(String title, List<String> labels, List<Runnable> choices) {
        Dialog dialog = new Dialog(this);
        LinearLayout panel = actionPanel(dialog, title);
        LinearLayout menu = linkGroup(panel, "");
        for (int i = 0; i < labels.size(); i++) {
            Runnable choice = choices.get(i);
            groupedLink(menu, labels.get(i), null, () -> {
                dialog.dismiss();
                choice.run();
            });
        }
        showPanel(dialog, panel);
    }

    private void artistLinks(TextView label, String credits) {
        SpannableStringBuilder names = new SpannableStringBuilder();
        for (String credit : credits.split(";")) {
            String artist = credit.replaceAll("[\\s\\p{Z}]+", " ").trim();
            if (artist.isEmpty()) continue;
            if (names.length() > 0) names.append(", ");
            int start = names.length();
            names.append(artist);
            names.setSpan(new ClickableSpan() {
                @Override public void onClick(View view) { openArtist(artist); }
                @Override public void updateDrawState(TextPaint paint) {
                    paint.setColor(VIOLET);
                    paint.setUnderlineText(false);
                }
            }, start, names.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        label.setText(names);
        label.setMovementMethod(LinkMovementMethod.getInstance());
    }

    private void openArtist(String artist) {
        if (nowPlaying != null) nowPlaying.dismiss();
        navigate(() -> renderArtist(artist));
    }

    private void showAbout() {
        if (settingsDialog != null) settingsDialog.dismiss();
        Dialog dialog = new Dialog(this);
        settingsDialog = dialog;
        soundAvailability = null;
        LinearLayout panel = accountPanel(dialog, "О приложении");
        showPanel(dialog, panel);
    }

    private void addToPlaylist(MusicApi.Track item) {
        run(api::playlists, playlists -> {
            if (playlists.isEmpty()) {
                new AlertDialog.Builder(this).setTitle("Пока нет плейлистов").setPositiveButton("Создать",
                    (dialog, button) -> newPlaylist()).setNegativeButton("Закрыть", null).show();
                return;
            }
            String[] titles = new String[playlists.size()];
            for (int i = 0; i < titles.length; i++) titles[i] = playlists.get(i).title;
            new AlertDialog.Builder(this).setTitle("Добавить в плейлист").setItems(titles, (dialog, choice) ->
                run(() -> {
                    api.addToPlaylist(playlists.get(choice).id, item.id);
                    return null;
                }, ignored -> {
                    refreshLibraryCache();
                    failed("Трек добавлен в «" + playlists.get(choice).title + "».");
                }, this::showError)).show();
        }, this::showError);
    }

    private void newPlaylist() {
        Dialog dialog = new Dialog(this);
        LinearLayout fields = actionPanel(dialog, "Новый плейлист");
        EditText title = edit("Название", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        title.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(120)});
        fields.addView(accountField(title, false), withTop(MATCH, 12));
        TextView submit = settingsAction(fields, "Создать", true, () -> {});
        submit.setOnClickListener(button -> {
            String name = title.getText().toString().trim();
            if (name.isEmpty()) { title.setError("Введи название."); return; }
            button.setEnabled(false);
            run(() -> api.createPlaylist(name), item -> {
                refreshLibraryCache();
                if (dialog.isShowing()) {
                    dialog.dismiss();
                    selectTab(2);
                    openPlaylist(item);
                }
            }, error -> { title.setError(MusicApi.explain(error)); button.setEnabled(true); });
        });
        title.setImeOptions(EditorInfo.IME_ACTION_DONE);
        title.setOnEditorActionListener((field, action, event) ->
            action == EditorInfo.IME_ACTION_DONE && submit.performClick());
        showPanel(dialog, fields);
    }

    private void withAccount(Runnable action) {
        if (api.user != null) {
            if (action != null) action.run();
            else showAccount();
            return;
        }
        if (accountDialog != null && accountDialog.isShowing()) return;
        openAuth(action, false);
    }

    private void openAuth(Runnable action, boolean register) {
        Dialog dialog = new Dialog(this);
        LinearLayout fields = accountPanel(dialog, register ? "Регистрация" : "Вход в аккаунт");
        EditText login = edit("Логин", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText password = edit("Пароль", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText confirmation = register
            ? edit("Повтори пароль", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD) : null;
        login.setAutofillHints(View.AUTOFILL_HINT_USERNAME);
        password.setAutofillHints(register ? "newPassword" : View.AUTOFILL_HINT_PASSWORD);
        login.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        password.setImeOptions(register ? EditorInfo.IME_ACTION_NEXT : EditorInfo.IME_ACTION_DONE);
        fields.addView(accountField(login, false), withTop(MATCH, 20));
        fields.addView(accountField(password, true), withTop(MATCH, 10));
        if (confirmation != null) {
            confirmation.setAutofillHints("newPassword");
            confirmation.setImeOptions(EditorInfo.IME_ACTION_DONE);
            fields.addView(accountField(confirmation, true), withTop(MATCH, 10));
        }
        TextView feedback = label("", 14, 0xffffb8cc, false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        fields.addView(feedback, withTop(MATCH, 11));

        TextView submit = accountAction(register ? "Создать аккаунт" : "Войти", true);
        TextView changeMode = accountAction(register ? "Уже есть аккаунт? Войти" : "Создать аккаунт", false);
        fields.addView(submit, withTop(MATCH, 17));
        fields.addView(changeMode, withTop(MATCH, 5));
        TextWatcher clearFeedback = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (submit.isEnabled()) feedback.setVisibility(View.GONE);
            }
            @Override public void afterTextChanged(Editable value) {}
        };
        login.addTextChangedListener(clearFeedback);
        password.addTextChangedListener(clearFeedback);
        if (confirmation != null) confirmation.addTextChangedListener(clearFeedback);
        changeMode.setOnClickListener(v -> {
            dialog.dismiss();
            openAuth(action, !register);
        });
        submit.setOnClickListener(v -> {
            if (!submit.isEnabled()) return;
            String name = login.getText().toString().trim(), secret = password.getText().toString();
            String repeat = confirmation == null ? "" : confirmation.getText().toString();
            if (name.isEmpty()) { accountFeedback(feedback, "Введи логин.", true); login.requestFocus(); return; }
            if (secret.isEmpty()) { accountFeedback(feedback, "Введи пароль.", true); password.requestFocus(); return; }
            if (confirmation != null && !secret.equals(repeat)) {
                accountFeedback(feedback, "Пароли различаются.", true);
                confirmation.requestFocus();
                return;
            }
            submit.setEnabled(false);
            submit.setAlpha(.6f);
            changeMode.setEnabled(false);
            accountFeedback(feedback, register ? "Создаём аккаунт…" : "Выполняем вход…", false);
            run(() -> register ? api.register(name, secret, repeat) : api.login(name, secret), user -> {
                if (player != null) player.restorePlayback();
                refreshLibraryCache();
                boolean continueAction = dialog.isShowing();
                password.setText("");
                if (confirmation != null) confirmation.setText("");
                dialog.dismiss();
                restoring = false;
                updateProfile();
                if (action != null && continueAction) action.run();
                else if (screen != null) screen.run();
            }, error -> {
                accountFeedback(feedback, MusicApi.explain(error), true);
                submit.setEnabled(true);
                submit.setAlpha(1f);
                changeMode.setEnabled(true);
            });
        });
        login.setOnEditorActionListener((text, actionId, event) ->
            actionId == EditorInfo.IME_ACTION_NEXT && password.requestFocus());
        password.setOnEditorActionListener((text, actionId, event) ->
            confirmation != null ? actionId == EditorInfo.IME_ACTION_NEXT && confirmation.requestFocus()
                : actionId == EditorInfo.IME_ACTION_DONE && submit.performClick());
        if (confirmation != null) confirmation.setOnEditorActionListener((text, actionId, event) ->
            actionId == EditorInfo.IME_ACTION_DONE && submit.performClick());
        showAccountPanel(dialog, fields);
    }

    private LinearLayout accountPanel(Dialog dialog, String title) {
        LinearLayout panel = dialogSurface();
        LinearLayout header = horizontal();
        Icon mark = new Icon(this, "wave", INK, 25);
        mark.setBackground(surface(this, VIOLET, 12));
        header.addView(mark, lp(42, 42));
        TextView brand = oneLine("HeavySwagMusic", 14, MUTED, true);
        brand.setPadding(dp(10), 0, dp(6), 0);
        header.addView(brand, new LinearLayout.LayoutParams(0, WRAP, 1));
        header.addView(button("close", "Закрыть", MUTED, 0xff312541, dialog::dismiss), lp(44, 44));
        panel.addView(header, lp(MATCH, WRAP));
        TextView heading = label(title, 28, TEXT, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        panel.addView(heading, withTop(MATCH, 16));
        return panel;
    }

    private LinearLayout actionPanel(Dialog dialog, String title) {
        LinearLayout panel = dialogSurface();
        LinearLayout header = horizontal();
        TextView heading = label(title, 23, TEXT, true);
        heading.setPadding(0, 0, dp(8), 0);
        heading.setMaxLines(3);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(0, WRAP, 1));
        header.addView(button("close", "Закрыть", MUTED, 0xff312541, dialog::dismiss), lp(48, 48));
        panel.addView(header, lp(MATCH, WRAP));
        return panel;
    }

    private LinearLayout dialogSurface() {
        LinearLayout panel = vertical();
        panel.setPadding(dp(20), dp(17), dp(20), dp(14));
        android.graphics.drawable.GradientDrawable background = surface(this, 0xff231a30, 26);
        background.setStroke(dp(1), 0xff4e3a63);
        panel.setBackground(background);
        return panel;
    }

    private void showAccountPanel(Dialog dialog, LinearLayout panel) {
        accountDialog = dialog;
        showPanel(dialog, panel);
    }

    private void showPanel(Dialog dialog, LinearLayout panel) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(panel, new ScrollView.LayoutParams(MATCH, WRAP));
        dialog.setContentView(scroll);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.68f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        panel.setFocusableInTouchMode(true);
        panel.requestFocus();
        dialog.show();
        window.setLayout(Math.min(dp(410), getResources().getDisplayMetrics().widthPixels - dp(32)), WRAP);
        enter(panel, 0, 10);
    }

    private void showSettings(boolean sound) {
        if (settingsDialog != null) settingsDialog.dismiss();
        Dialog dialog = new Dialog(this);
        settingsDialog = dialog;
        soundAvailability = null;
        LinearLayout panel = accountPanel(dialog, "Настройки");
        LinearLayout sections = horizontal();
        TextView audio = accountAction("Звук", sound);
        TextView wave = accountAction("Рекомендации", !sound);
        audio.setSelected(sound);
        wave.setSelected(!sound);
        audio.setOnClickListener(view -> { if (!sound) showSettings(true); });
        wave.setOnClickListener(view -> { if (sound) showSettings(false); });
        sections.addView(audio, new LinearLayout.LayoutParams(0, WRAP, 1));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, WRAP, 1);
        right.leftMargin = dp(7);
        sections.addView(wave, right);
        panel.addView(sections, withTop(MATCH, 14));
        LinearLayout section = vertical();
        panel.addView(section, withTop(MATCH, 8));
        showPanel(dialog, panel);
        if (sound) renderSound(section);
        else {
            MusicApi.User user = api.user;
            if (user == null) {
                section.addView(notice("Войди в аккаунт для настройки рекомендаций."));
                settingsAction(section, "Войти", true, () -> {
                    dialog.dismiss();
                    withAccount(() -> showSettings(false));
                });
            } else {
                section.addView(settingsSwitch("Автопродолжение", preferences.autoplay(user.id),
                    checked -> {
                        preferences.setAutoplay(user.id, checked);
                        if (player != null) player.autoplayChanged();
                    }), withTop(MATCH, 4));
                section.addView(notice("После конца обычной очереди включать похожие треки."));
                settingsSlider(section, "Плавный переход в «Моей волне»", 0, 10, preferences.crossfade(), seconds -> {
                    preferences.setCrossfade(seconds);
                    if (player != null) player.crossfadeChanged();
                }, seconds -> seconds == 0 ? "Выключен" : seconds + " с");
                LinearLayout server = vertical();
                section.addView(server, withTop(MATCH, 6));
                loadRecommendationSettings(dialog, server, user.id);
            }
        }
    }

    private void renderSound(LinearLayout section) {
        section.removeAllViews();
        section.addView(heading("Эквалайзер"));
        TextView preset = settingsAction(section, "Пресет · " + PlayerPreferences.PRESETS[preferences.preset()], true, () ->
            new AlertDialog.Builder(this).setTitle("Пресет эквалайзера")
                .setSingleChoiceItems(PlayerPreferences.PRESETS, preferences.preset(), (dialog, chosen) -> {
                    dialog.dismiss();
                    preferences.setPreset(chosen);
                    applySoundSettings();
                    renderSound(section);
                }).setNegativeButton("Закрыть", null).show());
        int[] gains = preferences.gains();
        String[] bands = {"60 Гц", "230 Гц", "910 Гц", "3,6 кГц", "14 кГц"};
        int limit = PlayerPreferences.MAX_GAIN;
        for (int band = 0; band < gains.length; band++) {
            int index = band;
            settingsSlider(section, bands[band], -limit, limit, gains[band], value -> {
                preferences.setGain(index, value);
                preset.setText("Пресет · Свой");
                applySoundSettings();
            }, value -> (value > 0 ? "+" : "") + value + " дБ");
        }
        settingsSlider(section, "Стереобаланс", -100, 100, preferences.balance(), value -> {
            preferences.setBalance(value);
            applySoundSettings();
        }, value -> value == 0 ? "По центру" : (value < 0 ? "Влево " : "Вправо ") + Math.abs(value) + "%");
        settingsSlider(section, "Громкость плеера", 0, 100, preferences.volume(), value -> {
            preferences.setVolume(value);
            applySoundSettings();
        }, value -> value + "%");
        section.addView(settingsSwitch("Без звука", preferences.muted(), muted -> {
            preferences.setMuted(muted);
            applySoundSettings();
        }), withTop(MATCH, 5));
        soundAvailability = notice("На этом аудиовыходе эквалайзер недоступен.");
        section.addView(soundAvailability);
        updateSoundAvailability();
        settingsAction(section, "Сбросить настройки звука", false, () -> {
            preferences.resetSound();
            applySoundSettings();
            renderSound(section);
        });
    }

    private void applySoundSettings() {
        if (player != null) player.applySound();
        updateSoundAvailability();
    }

    private void updateSoundAvailability() {
        if (soundAvailability != null) soundAvailability.setVisibility(
            player != null && player.equalizerUnavailable() ? View.VISIBLE : View.GONE);
    }

    private interface SettingChange<T> { void update(T value); }
    private interface SettingLabel { String text(int value); }

    private void settingsSlider(LinearLayout section, String title, int min, int max, int value,
                                SettingChange<Integer> change, SettingLabel format) {
        LinearLayout legend = horizontal();
        legend.addView(label(title, 14, TEXT, true), new LinearLayout.LayoutParams(0, WRAP, 1));
        TextView current = label(format.text(value), 13, MUTED, false);
        legend.addView(current);
        section.addView(legend, withTop(MATCH, 9));
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setContentDescription(title);
        bar.setProgressTintList(ColorStateList.valueOf(VIOLET));
        bar.setThumbTintList(ColorStateList.valueOf(VIOLET));
        bar.setPadding(dp(9), 0, dp(9), 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar slider, int progress, boolean user) {
                if (!user) return;
                current.setText(format.text(progress + min));
                change.update(progress + min);
            }
            @Override public void onStartTrackingTouch(SeekBar slider) {}
            @Override public void onStopTrackingTouch(SeekBar slider) {}
        });
        section.addView(bar, lp(MATCH, 34));
    }

    private Switch settingsSwitch(String title, boolean checked, SettingChange<Boolean> change) {
        Switch control = new Switch(this);
        control.setText(title);
        control.setTextColor(TEXT);
        control.setTextSize(15);
        control.setMinimumHeight(dp(48));
        control.setChecked(checked);
        control.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{VIOLET, MUTED}));
        control.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0xff8660a6, 0xff635569}));
        control.setOnCheckedChangeListener((button, value) -> change.update(value));
        return control;
    }

    private TextView settingsAction(LinearLayout section, String title, boolean primary, Runnable action) {
        TextView control = accountAction(title, primary);
        control.setOnClickListener(view -> action.run());
        section.addView(control, withTop(MATCH, 7));
        return control;
    }

    private void loadRecommendationSettings(Dialog dialog, LinearLayout server, long account) {
        status(server, "Читаем настройки аккаунта…", null);
        run(() -> api.recommendationPreferences(account), model -> {
            if (!dialog.isShowing() || api.user == null || api.user.id != account) return;
            server.removeAllViews();
            server.addView(settingsSwitch("Персонализация Моей волны", model.enabled, enabled ->
                saveRecommendationSettings(dialog, server, account, enabled ? "enable" : "disable", 0)));
            server.addView(notice("Эта настройка действует и на сайте."));
            settingsAction(server, "Сбросить данные о прослушивании", false, () ->
                new AlertDialog.Builder(this).setTitle("Сбросить данные о прослушивании?")
                    .setMessage("Подборка заново учтёт новые прослушивания. Лайки, плейлисты и подписки сохранятся.")
                    .setNegativeButton("Отмена", null).setPositiveButton("Сбросить", (confirm, choice) ->
                        saveRecommendationSettings(dialog, server, account, "reset", 0)).show());
            if (!model.hidden.isEmpty()) {
                server.addView(heading("Скрыто из рекомендаций"));
                for (Map.Entry<Long, String> entry : model.hidden.entrySet()) {
                    settingsAction(server, "Снова предлагать · " + entry.getValue(), false, () ->
                        saveRecommendationSettings(dialog, server, account, "restore", entry.getKey()));
                }
            }
        }, error -> {
            if (dialog.isShowing()) status(server, MusicApi.explain(error), () -> loadRecommendationSettings(dialog, server, account));
        });
    }

    private void saveRecommendationSettings(Dialog dialog, LinearLayout server, long account, String action, long id) {
        status(server, "Сохраняем…", null);
        run(() -> {
            api.changeRecommendations(account, action, id, null);
            return null;
        }, ignored -> {
            updateRecommendationQueue(account);
            if (dialog.isShowing()) loadRecommendationSettings(dialog, server, account);
            if (action.equals("reset")) failed("Данные о прослушивании сброшены.");
        }, error -> {
            if (dialog.isShowing()) status(server, MusicApi.explain(error), () -> loadRecommendationSettings(dialog, server, account));
        });
    }

    private void hideRecommendation(MusicApi.Track item, String artist) {
        long account = api.user.id;
        run(() -> {
            api.changeRecommendations(account, artist == null ? "hide-track" : "hide-artist", item.id, artist);
            return null;
        }, ignored -> {
            updateRecommendationQueue(account);
            failed("Скрыто из рекомендаций. Вернуть можно в настройках.");
        }, this::showError);
    }

    private void updateRecommendationQueue(long account) {
        if (api.user == null || api.user.id != account) return;
        playRequest++;
        if (player != null) player.recommendationsChanged();
    }

    private LinearLayout accountField(EditText field, boolean secret) {
        LinearLayout box = horizontal();
        box.setMinimumHeight(dp(54));
        box.setPadding(dp(15), 0, secret ? dp(4) : dp(15), 0);
        android.graphics.drawable.GradientDrawable border = surface(this, 0xff171120, 14);
        border.setStroke(dp(1), 0xff473857);
        box.setBackground(border);
        field.setOnFocusChangeListener((v, hasFocus) ->
            border.setStroke(dp(1), hasFocus ? VIOLET : 0xff473857));
        field.setMinHeight(dp(54));
        field.setBackground(null);
        field.setPadding(0, dp(5), 0, dp(5));
        box.addView(field, new LinearLayout.LayoutParams(0, WRAP, 1));
        if (secret) {
            field.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            field.setTransformationMethod(PasswordTransformationMethod.getInstance());
            FrameLayout visibility = button("eye", "Показать пароль", MUTED, Color.TRANSPARENT, () -> {});
            visibility.setOnClickListener(v -> {
                boolean show = !visibility.isSelected();
                int start = field.getSelectionStart(), end = field.getSelectionEnd();
                field.setTransformationMethod(show ? null : PasswordTransformationMethod.getInstance());
                if (start >= 0 && end >= 0) field.setSelection(start, end);
                visibility.setSelected(show);
                ((Icon) visibility.getChildAt(0)).style(show ? "eye-off" : "eye", MUTED, false);
                visibility.setContentDescription(show ? "Скрыть пароль" : "Показать пароль");
            });
            box.addView(visibility, lp(44, 44));
        }
        return box;
    }

    private TextView accountAction(String text, boolean primary) {
        TextView action = label(text, 15, primary ? INK : VIOLET, true);
        action.setGravity(Gravity.CENTER);
        action.setMinimumHeight(dp(primary ? 49 : 44));
        action.setPadding(dp(10), dp(8), dp(10), dp(8));
        action.setBackground(ripple(this, primary ? VIOLET : Color.TRANSPARENT, 24));
        action.setFocusable(true);
        return action;
    }

    private void accountFeedback(TextView view, String text, boolean error) {
        view.setVisibility(View.VISIBLE);
        view.setTextColor(error ? 0xffffb8cc : MUTED);
        view.setText(text);
    }

    private void showAccount() {
        MusicApi.User user = api.user;
        if (user == null || (accountDialog != null && accountDialog.isShowing())) return;
        Dialog dialog = new Dialog(this);
        LinearLayout panel = accountPanel(dialog, "Аккаунт");
        panel.addView(label(user.name, 16, MUTED, false), withTop(MATCH, 10));
        settingsAction(panel, "Редактировать профиль", false, () -> {
            dialog.dismiss();
            editProfile();
        });
        TextView logout = accountAction("Выйти из аккаунта", true);
        panel.addView(logout, withTop(MATCH, 18));
        logout.setOnClickListener(v -> {
            logout.setEnabled(false);
            run(() -> {
                downloadQueue.cancelAccount(user.id);
                api.logout();
                return null;
            }, ignored -> {
                dialog.dismiss();
                playRequest++;
                if (player != null) player.clear();
                if (nowPlaying != null) nowPlaying.dismiss();
                likes.clear();
                pendingLikes.clear();
                updateProfile();
                selectTab(selectedTab);
            }, error -> {
                logout.setEnabled(true);
                showError(error);
            });
        });
        showAccountPanel(dialog, panel);
    }

    private void startWave() {
        int request = ++playRequest;
        run(() -> api.wave(new ArrayList<>()), tracks -> {
            if (playRequest != request) return;
            if (tracks.isEmpty()) failed("Для волны нет подходящих треков. Проверь настройки рекомендаций.");
            else startTracks(tracks, 0, true);
        }, this::showError);
    }

    private void startTracks(List<MusicApi.Track> queue, int index, boolean wave) {
        startTracks(queue, index, wave, false);
    }

    private void playTrack(List<MusicApi.Track> queue, MusicApi.Track track) {
        if (downloadPage || (!offlineLibrary && api.hasNetwork())) {
            startTracks(queue, queue.indexOf(track), false, downloadPage, albumPage);
            return;
        }
        long account = api.user.id;
        int request = ++playRequest;
        List<MusicApi.Track> snapshot = new ArrayList<>(queue);
        boolean album = albumPage;
        run(() -> {
            List<MusicApi.Track> saved = new ArrayList<>();
            if (downloads.available(account, track.id) == null) return saved;
            for (MusicApi.Track item : snapshot) if (downloads.available(account, item.id) != null) saved.add(item);
            return saved;
        }, saved -> {
            if (request != playRequest || api.user == null || api.user.id != account) return;
            if (saved.isEmpty()) failed("Чтобы слушать этот трек офлайн, сначала скачай его.");
            else startTracks(saved, saved.indexOf(track), false, true, album);
        }, this::showError);
    }

    private void startTracks(List<MusicApi.Track> queue, int index, boolean wave, boolean offline) {
        startTracks(queue, index, wave, offline, false);
    }

    private void startTracks(List<MusicApi.Track> queue, int index, boolean wave, boolean offline, boolean album) {
        playRequest++;
        if (player == null) {
            failed("Плеер запускается. Попробуй ещё раз.");
            return;
        }
        if (index < 0 || index >= queue.size()) return;
        if (!wave && !offline && !album && queue.get(index).id == displayedTrack) {
            player.toggle();
            return;
        }
        startService(new Intent(this, PlaybackService.class));
        likesFrom(queue);
        player.playQueue(queue, index, wave, offline, album);
        if (offline) return;
        if (index < 100) syncLikes(queue.subList(0, Math.min(queue.size(), 100)), view);
        else syncLikes(java.util.Collections.singletonList(queue.get(index)), view);
    }

    private void likesFrom(List<MusicApi.Track> tracks) {
        for (MusicApi.Track track : tracks) if (track.liked) likes.putIfAbsent(track.id, true);
    }

    private void syncLikes(List<MusicApi.Track> tracks, int targetView) {
        if (api.user == null) return;
        List<MusicApi.Track> missing = new ArrayList<>();
        for (MusicApi.Track track : tracks) if (!likes.containsKey(track.id)) missing.add(track);
        if (missing.isEmpty()) return;
        long user = api.user.id;
        run(() -> api.resolve(missing), result -> {
            if (api.user == null || api.user.id != user) return;
            for (MusicApi.Track track : result) if (!pendingLikes.contains(track.id)) likes.putIfAbsent(track.id, track.liked);
            if (view == targetView) refreshLikes();
            updatePlayerLike();
        }, error -> {});
    }

    private void toggleLike(MusicApi.Track item) {
        if (!pendingLikes.add(item.id)) return;
        boolean enable = !liked(item.id);
        long account = api.user.id;
        refreshLikes();
        run(() -> api.like(account, item, enable), result -> {
            pendingLikes.remove(item.id);
            if (api.user != null && api.user.id == account) likes.put(item.id, result);
            refreshLibraryCache();
            refreshLikes();
        }, error -> {
            pendingLikes.remove(item.id);
            refreshLikes();
            showError(error);
        });
    }

    private boolean liked(long id) { return Boolean.TRUE.equals(likes.get(id)); }

    private void refreshLikes() {
        for (LikeControl control : likeControls) sync(control);
        updatePlayerLike();
    }

    private static final class LikeControl {
        final long id;
        final FrameLayout button;
        LikeControl(long id, FrameLayout button) { this.id = id; this.button = button; }
    }

    private void sync(LikeControl control) {
        boolean liked = liked(control.id);
        ((Icon) control.button.getChildAt(0)).style("heart", liked ? VIOLET : MUTED, liked);
        control.button.setEnabled(!pendingLikes.contains(control.id));
        control.button.setContentDescription(liked ? "Убрать из любимого" : "Добавить в любимое");
    }

    private void openPlayer() {
        if (player == null || player.selected() == null) return;
        if (nowPlaying != null && nowPlaying.isShowing()) return;
        PlayerDialog dialog = new PlayerDialog(this);
        nowPlaying = dialog;
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout panel = vertical();
        playerPanel = panel;
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        boolean shortScreen = metrics.heightPixels < dp(650);
        panel.setPadding(dp(20), dp(16), dp(20), dp(shortScreen ? 28 : 39));
        tintPlayer(null);

        LinearLayout titleBar = horizontal();
        titleBar.addView(button("down", "Свернуть плеер", TEXT, 0x22ffffff, dialog::collapse), lp(44, 44));
        TextView heading = label("Сейчас играет", 15, TEXT, true);
        heading.setGravity(Gravity.CENTER);
        titleBar.addView(heading, new LinearLayout.LayoutParams(0, WRAP, 1));
        titleBar.addView(button("settings", "Настройки звука", TEXT, 0x22ffffff, () -> showSettings(true)), lp(44, 44));
        titleBar.addView(button("queue", "Очередь", TEXT, 0x22ffffff, this::openQueue), lp(44, 44));
        panel.addView(titleBar, lp(MATCH, 48));

        int coverSize = Math.min(dp(420), Math.min(metrics.widthPixels - panel.getPaddingLeft() -
            panel.getPaddingRight(), (int) (metrics.heightPixels * (shortScreen ? .40 : .45))));
        playerCover = artCell("", "wave", 24, coverSize);
        playerCover.setElevation(dp(9));
        LinearLayout.LayoutParams artSize = new LinearLayout.LayoutParams(coverSize, coverSize);
        artSize.gravity = Gravity.CENTER_HORIZONTAL;
        artSize.topMargin = dp(shortScreen ? 24 : 30);
        panel.addView(playerCover, artSize);

        LinearLayout metadata = horizontal();
        LinearLayout text = vertical();
        playerTitle = label("", 26, TEXT, true);
        playerTitle.setMaxLines(2);
        playerTitle.setEllipsize(TextUtils.TruncateAt.END);
        playerArtist = artistLabel(18, true, false);
        text.setPadding(0, 0, dp(12), 0);
        text.addView(playerTitle);
        text.addView(playerArtist, withTop(MATCH, 5));
        metadata.addView(text, new LinearLayout.LayoutParams(0, WRAP, 1));
        playerDownload = button("download", "Скачать", MUTED, 0x1affffff, () -> {
            MusicApi.Track item = player == null ? null : player.selected();
            if (item == null) return;
            withAccount(() -> {
                if (downloads.available(api.user.id, item.id) != null) trackMenu(item);
                else saveTrack(item);
            });
        });
        metadata.addView(playerDownload, lp(44, 44));
        playerLike = button("heart", "Добавить в любимое", MUTED, 0x1affffff, () -> {
            MusicApi.Track item = player == null ? null : player.selected();
            if (item != null) withAccount(() -> toggleLike(item));
        });
        LinearLayout.LayoutParams likeSize = lp(44, 44);
        likeSize.leftMargin = dp(7);
        metadata.addView(playerLike, likeSize);
        panel.addView(metadata, withTop(MATCH, 21));

        seek = new SeekBar(this);
        seek.setContentDescription("Позиция воспроизведения");
        seek.setProgressTintList(ColorStateList.valueOf(VIOLET));
        seek.setThumbTintList(ColorStateList.valueOf(VIOLET));
        seek.setPadding(0, 0, 0, 0);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                if (user) {
                    playerPosition.setText(formatTime(value));
                    if (!trackingSeek && player != null) player.seek(value);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { trackingSeek = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                trackingSeek = false;
                if (player != null) player.seek(bar.getProgress());
            }
        });
        panel.addView(seek, withTop(MATCH, 7));
        seek.setMinimumHeight(dp(32));
        LinearLayout times = horizontal();
        playerPosition = label("0:00", 12, MUTED, false);
        playerDuration = label("0:00", 12, MUTED, false);
        times.addView(playerPosition, new LinearLayout.LayoutParams(0, WRAP, 1));
        times.addView(playerDuration);
        panel.addView(times);
        panel.addView(new View(this), new LinearLayout.LayoutParams(MATCH, 0, 1));

        LinearLayout controls = horizontal();
        controls.setGravity(Gravity.CENTER);
        controls.setBackground(surface(this, 0x35251b35, 38));
        controls.setPadding(0, dp(8), 0, dp(8));
        FrameLayout shuffle = button("shuffle", "Перемешивание", MUTED, Color.TRANSPARENT, () -> {
            if (player != null) player.shuffle();
        });
        playerShuffle = (Icon) shuffle.getChildAt(0);
        controls.addView(shuffle, new LinearLayout.LayoutParams(0, dp(48), 1));
        controls.addView(button("previous", "Предыдущий трек", TEXT, Color.TRANSPARENT, () -> {
            if (player != null) player.previousTrack();
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        FrameLayout toggle = button("play", "Воспроизвести", INK, 0xffdcc0ff, () -> {
            if (player != null) player.toggle();
        });
        playerPlay = (Icon) toggle.getChildAt(0);
        controls.addView(toggle, lp(63, 63));
        controls.addView(button("next", "Следующий трек", TEXT, Color.TRANSPARENT, () -> {
            if (player != null) player.next(false);
        }), new LinearLayout.LayoutParams(0, dp(48), 1));
        FrameLayout repeat = button("repeat", "Повтор выключен", MUTED, Color.TRANSPARENT, () -> {
            if (player != null) player.repeat();
        });
        playerRepeat = (Icon) repeat.getChildAt(0);
        controls.addView(repeat, new LinearLayout.LayoutParams(0, dp(48), 1));
        panel.addView(controls, withTop(MATCH, 19));
        scroll.addView(panel, new ScrollView.LayoutParams(MATCH, WRAP));
        dialog.gestures(scroll, playerCover, seek,
            () -> { if (player != null) player.next(false); },
            () -> { if (player != null) player.previousTrack(); });

        dialog.setContentView(scroll);
        dialog.setOnDismissListener(closed -> {
            if (nowPlaying == dialog) {
                nowPlaying = null;
                playerCover = null;
                playerLike = null;
                playerDownload = null;
                playerPanel = null;
                seek = null;
                trackingSeek = false;
            }
        });
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(MATCH, MATCH);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(0xff33214a);
            window.setNavigationBarColor(BG);
        }
        updatePlayerTrack();
        enter(scroll, 0, 18);
        changed();
    }

    private void openQueue() {
        if (player == null || player.selected() == null) return;
        Dialog dialog = new Dialog(this);
        LinearLayout panel = actionPanel(dialog, "Очередь");
        panel.addView(notice("Удерживай трек, чтобы перетащить его."));
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(false);
        queueAdapter = new QueueAdapter();
        list.setAdapter(queueAdapter);
        list.setSelection(Math.max(0, player.selectedIndex() - 1));
        list.setOnTouchListener((view, event) -> {
            view.getParent().requestDisallowInterceptTouchEvent(true);
            return false;
        });
        int height = Math.min(dp(455), getResources().getDisplayMetrics().heightPixels / 2);
        panel.addView(list, new LinearLayout.LayoutParams(MATCH, height));
        queueDialog = dialog;
        dialog.setOnDismissListener(closed -> {
            if (queueDialog == dialog) { queueDialog = null; queueAdapter = null; }
        });
        showPanel(dialog, panel);
    }

    private final class QueueAdapter extends BaseAdapter {
        private List<MusicApi.Track> rows = player.queue();
        private int playingRow = player.selectedIndex();

        void refresh() {
            if (player == null) return;
            List<MusicApi.Track> latest = player.queue();
            int selected = player.selectedIndex();
            if (rows.equals(latest) && playingRow == selected) return;
            rows = latest;
            playingRow = selected;
            notifyDataSetChanged();
        }

        @Override public int getCount() { return rows.size(); }
        @Override public MusicApi.Track getItem(int at) { return rows.get(at); }
        @Override public long getItemId(int at) { return at; }

        @Override public View getView(int at, View recycled, android.view.ViewGroup parent) {
            MusicApi.Track track = getItem(at);
            List<MusicApi.Track> snapshot = rows;
            LinearLayout row = horizontal();
            row.setPadding(dp(2), dp(4), dp(2), dp(4));
            LinearLayout name = vertical();
            name.setPadding(dp(8), dp(7), 0, dp(7));
            name.addView(oneLine(track.title, 14, at == playingRow ? VIOLET : TEXT, true));
            name.addView(oneLine(track.artist, 12, MUTED, false), withTop(MATCH, 3));
            clickable(name, "Слушать " + track.title, () -> {
                if (player != null && player.queue().equals(snapshot)) player.selectFromQueue(at);
            }, at == playingRow ? ACTIVE_SURFACE : Color.TRANSPARENT, 10);
            name.setOnLongClickListener(view -> name.startDragAndDrop(ClipData.newPlainText("", ""),
                new View.DragShadowBuilder(name), new QueueDrag(snapshot, at), 0));
            row.setOnDragListener((view, event) -> {
                if (!(event.getLocalState() instanceof QueueDrag)) return false;
                if (event.getAction() == DragEvent.ACTION_DRAG_ENTERED) view.setBackground(surface(MainActivity.this, ACTIVE_SURFACE, 8));
                if (event.getAction() == DragEvent.ACTION_DRAG_EXITED || event.getAction() == DragEvent.ACTION_DRAG_ENDED)
                    view.setBackgroundColor(Color.TRANSPARENT);
                if (event.getAction() == DragEvent.ACTION_DROP) {
                    QueueDrag drag = (QueueDrag) event.getLocalState();
                    if (player != null && player.queue().equals(drag.rows)) player.moveQueueTrack(drag.from, at);
                }
                return true;
            });
            row.addView(name, new LinearLayout.LayoutParams(0, WRAP, 1));
            row.addView(button("up", "Поднять " + track.title, MUTED, Color.TRANSPARENT,
                () -> { if (player != null && player.queue().equals(snapshot)) player.moveQueueTrack(at, at - 1); }), lp(42, 48));
            row.addView(button("down", "Опустить " + track.title, MUTED, Color.TRANSPARENT,
                () -> { if (player != null && player.queue().equals(snapshot)) player.moveQueueTrack(at, at + 1); }), lp(42, 48));
            row.addView(button("close", "Убрать из очереди " + track.title, MUTED, Color.TRANSPARENT,
                () -> { if (player != null && player.queue().equals(snapshot)) player.removeQueueTrack(at); }), lp(42, 48));
            return row;
        }
    }

    private static final class QueueDrag {
        final List<MusicApi.Track> rows;
        final int from;
        QueueDrag(List<MusicApi.Track> rows, int from) { this.rows = rows; this.from = from; }
    }

    @Override public void changed() {
        if (queueAdapter != null) queueAdapter.refresh();
        updateWave();
        updateSoundAvailability();
        MusicApi.Track track = player == null ? null : player.selected();
        mini.setVisibility(track == null ? View.GONE : View.VISIBLE);
        if (track == null) {
            displayedTrack = -1;
            return;
        }
        if (displayedTrack != track.id) {
            displayedTrack = track.id;
            miniTitle.setText(track.title);
            artistLinks(miniArtist, track.artist);
            setArt(miniCover, track.art);
            updatePlayerTrack();
            if (!likes.containsKey(track.id)) syncLikes(java.util.Collections.singletonList(track), view);
        }
        boolean active = player.playing() || player.loading();
        miniPlay.style(active ? "pause" : "play", TEXT, false);
        ((View) miniPlay.getParent()).setContentDescription(active ? "Пауза" : "Воспроизвести");
        if (nowPlaying != null && nowPlaying.isShowing()) {
            playerPlay.style(active ? "pause" : "play", INK, false);
            ((View) playerPlay.getParent()).setContentDescription(active ? "Пауза" : "Воспроизвести");
            playerShuffle.style("shuffle", player.shuffling() ? VIOLET : MUTED, false);
            ((View) playerShuffle.getParent()).setSelected(player.shuffling());
            PlaybackService.Repeat repeat = player.repeatMode();
            playerRepeat.style("repeat", repeat == PlaybackService.Repeat.OFF ? MUTED : VIOLET,
                repeat == PlaybackService.Repeat.TRACK);
            View repeatButton = (View) playerRepeat.getParent();
            repeatButton.setSelected(repeat != PlaybackService.Repeat.OFF);
            repeatButton.setContentDescription(repeat == PlaybackService.Repeat.QUEUE ? "Повтор очереди" :
                repeat == PlaybackService.Repeat.TRACK ? "Повтор трека" : "Повтор выключен");
            updatePlayerLike();
        }
        positionChanged();
    }

    private void updateWave() {
        if (waveArt == null) return;
        boolean playing = player != null && player.waveQueue() && (player.playing() || player.loading());
        waveArt.setPlaying(playing);
        waveGlyph.style(playing ? "pause" : "play", INK, false);
        waveAction.setContentDescription(playing ? "Приостановить Мою волну" : "Слушать волну");
    }

    private void updatePlayerTrack() {
        if (playerCover == null || player == null || player.selected() == null) return;
        MusicApi.Track track = player.selected();
        playerTitle.setText(track.title);
        artistLinks(playerArtist, track.artist);
        setArt(playerCover, track.art);
        updateDownloadButton();
    }

    private void updateDownloadButton() {
        if (playerDownload == null || player == null || player.selected() == null || api.user == null) return;
        boolean saved = downloads.available(api.user.id, player.selected().id) != null;
        ((Icon)playerDownload.getChildAt(0)).style("download", saved ? VIOLET : MUTED, false);
        playerDownload.setContentDescription(saved ? "Скачано. Действия с треком" : "Скачать");
    }

    private void tintPlayer(Bitmap cover) {
        if (playerPanel == null) return;
        int color = 0xff41275f;
        if (cover != null) {
            int sample = cover.getPixel(cover.getWidth() / 2, cover.getHeight() / 3);
            color = Color.rgb(35 + Color.red(sample) / 4, 21 + Color.green(sample) / 4, 46 + Color.blue(sample) / 4);
        }
        playerPanel.setBackground(new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{color, 0xff21192e, BG}));
    }

    private void updatePlayerLike() {
        if (playerLike != null && player != null && player.selected() != null)
            sync(new LikeControl(player.selected().id, playerLike));
    }

    @Override public void positionChanged() {
        if (player == null || player.selected() == null) return;
        int elapsed = player.position(), duration = player.duration();
        miniProgress.setMax(Math.max(duration, 1));
        miniProgress.setProgress(elapsed);
        if (seek == null) return;
        if (!trackingSeek) {
            seek.setMax(Math.max(duration, 1));
            seek.setEnabled(duration > 0);
            seek.setProgress(elapsed);
            updateTimeLabel(playerPosition, elapsed);
        }
        updateTimeLabel(playerDuration, duration);
    }

    private void updateTimeLabel(TextView label, int milliseconds) {
        String time = formatTime(milliseconds);
        if (!TextUtils.equals(label.getText(), time)) label.setText(time);
    }

    private String formatTime(int milliseconds) {
        int seconds = milliseconds / 1000;
        return (seconds / 60) + ":" + (seconds % 60 < 10 ? "0" : "") + (seconds % 60);
    }

    @Override public void failed(String message) {
        if (dead) return;
        if (nowPlaying != null && nowPlaying.isShowing()) {
            new AlertDialog.Builder(this).setMessage(message).setNegativeButton("Закрыть", null).show();
        } else Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showError(Exception error) { failed(MusicApi.explain(error)); }

    private FrameLayout artCell(String path, String glyph, int radius, int edge) {
        FrameLayout box = new FrameLayout(this);
        box.setTag(Math.min(1024, ((Math.max(1, edge) + 63) / 64) * 64));
        box.setBackground(surface(this, 0xff3b2857, radius));
        box.setClipToOutline(true);
        box.addView(new Icon(this, glyph, 0xffd8bdff, 25), new FrameLayout.LayoutParams(MATCH, MATCH));
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(image, new FrameLayout.LayoutParams(MATCH, MATCH));
        setArt(box, path);
        return box;
    }

    private void setArt(FrameLayout box, String path) {
        ImageView image = (ImageView) box.getChildAt(1);
        image.setTag(path);
        image.setImageDrawable(null);
        if (box == playerCover) tintPlayer(null);
        if (path == null || path.isEmpty() || path.endsWith(".svg")) return;
        int edge = (int) box.getTag();
        boolean local = path.startsWith(Downloads.COVER_PREFIX);
        long account = api.user == null ? 0 : api.user.id;
        Bitmap cached = local ? null : api.cachedArt(path, edge);
        if (cached != null) {
            image.setImageBitmap(cached);
            if (box == playerCover) tintPlayer(cached);
            return;
        }
        images.execute(() -> {
            try {
                Bitmap bitmap = local ? downloads.artwork(account, path, edge) : api.artwork(path, edge);
                if (bitmap != null) main.post(() -> {
                    if (!dead && path.equals(image.getTag()) && (!local || (api.user != null && api.user.id == account))) {
                        image.setImageBitmap(bitmap);
                        if (box == playerCover) tintPlayer(bitmap);
                    }
                });
            } catch (Exception ignored) {}
        });
    }

    private LinearLayout card(String title, String subtitle, String art, String icon, Runnable action) {
        LinearLayout card = vertical();
        card.addView(artCell(art, icon, 14, dp(136)), lp(MATCH, 136));
        card.addView(oneLine(title, 14, TEXT, true), withTop(7));
        card.addView(oneLine(subtitle, 12, MUTED, false), withTop(2));
        clickable(card, title + ", " + subtitle, action, BG, 13);
        return card;
    }

    private LinearLayout shelf(LinearLayout section) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        LinearLayout shelf = horizontal();
        shelf.setGravity(Gravity.TOP);
        scroll.addView(shelf, new HorizontalScrollView.LayoutParams(WRAP, WRAP));
        section.addView(scroll, lp(MATCH, WRAP));
        return shelf;
    }

    private LinearLayout.LayoutParams shelfSpace() {
        LinearLayout.LayoutParams params = lp(136, WRAP);
        params.rightMargin = dp(11);
        return params;
    }

    private void status(LinearLayout target, String text, Runnable retry) {
        target.removeAllViews();
        target.addView(notice(text));
        if (retry != null) target.addView(pill("Повторить", null, false, retry), withTop(6));
    }

    private TextView notice(String text) {
        TextView label = label(text, 15, MUTED, false);
        label.setPadding(0, dp(10), 0, dp(8));
        return label;
    }

    private TextView heading(String text) {
        TextView heading = label(text, 22, TEXT, true);
        heading.setPadding(0, dp(11), 0, dp(9));
        return heading;
    }

    private LinearLayout pill(String text, String icon, boolean primary, Runnable action) {
        LinearLayout pill = horizontal();
        pill.setPadding(dp(15), 0, dp(15), 0);
        pill.setMinimumHeight(dp(44));
        int color = primary ? INK : TEXT;
        if (icon != null) pill.addView(new Icon(this, icon, color, 19), lp(23, 32));
        TextView name = label(text, 14, color, true);
        if (icon != null) name.setPadding(dp(6), 0, 0, 0);
        pill.addView(name);
        clickable(pill, text, action, primary ? VIOLET : PANEL, 22);
        return pill;
    }

    private FrameLayout button(String icon, String name, int color, int background, Runnable action) {
        FrameLayout button = new FrameLayout(this);
        button.addView(new Icon(this, icon, color, 22), new FrameLayout.LayoutParams(MATCH, MATCH));
        clickable(button, name, action, background, 50);
        return button;
    }

    private void clickable(View view, String label, Runnable action, int color, int radius) {
        view.setBackground(ripple(this, color, radius));
        view.setContentDescription(label);
        view.setOnClickListener(clicked -> action.run());
        view.setFocusable(true);
    }

    private EditText edit(String hint, String value, int inputType) {
        EditText edit = new EditText(this);
        edit.setTextSize(15);
        edit.setTextColor(TEXT);
        edit.setHintTextColor(MUTED);
        edit.setHint(hint);
        edit.setInputType(inputType);
        edit.setSingleLine(true);
        if (android.os.Build.VERSION.SDK_INT >= 29 && edit.getTextCursorDrawable() != null) {
            android.graphics.drawable.Drawable cursor = edit.getTextCursorDrawable().mutate();
            cursor.setTint(VIOLET);
            edit.setTextCursorDrawable(cursor);
        }
        edit.setText(value);
        return edit;
    }

    private TextView label(String text, float size, int color, boolean bold) {
        return styleLabel(new TextView(this), text, size, color, bold);
    }

    private TextView styleLabel(TextView label, String text, float size, int color, boolean bold) {
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setIncludeFontPadding(false);
        label.setTypeface(Typeface.create(bold ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return label;
    }

    private TextView oneLine(String text, float size, int color, boolean bold) {
        TextView view = label(text, size, color, bold);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private TextView artistLabel(float size, boolean bold, boolean singleLine) {
        TextView view = styleLabel(new ArtistCreditView(this), "", size, VIOLET, bold);
        if (singleLine) {
            view.setSingleLine(true);
            view.setEllipsize(TextUtils.TruncateAt.END);
        }
        return view;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams withTop(int space) {
        return withTop(WRAP, space);
    }

    private LinearLayout.LayoutParams withTop(int width, int space) {
        LinearLayout.LayoutParams layout = lp(width, WRAP);
        layout.topMargin = dp(space);
        return layout;
    }

    private LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width < 0 ? width : dp(width), height < 0 ? height : dp(height));
    }

    private int dp(float value) { return MusicStyle.dp(this, value); }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        focus.clearFocus();
    }

    private interface Job<T> { T run() throws Exception; }
    private interface Result<T> { void accept(T result); }

    private <T> void run(Job<T> task, Result<T> complete, Result<Exception> rejected) {
        network.execute(() -> {
            try {
                T result = task.run();
                main.post(() -> { if (!dead) complete.accept(result); });
            } catch (Exception error) {
                main.post(() -> { if (!dead) rejected.accept(error); });
            }
        });
    }

    @Override public void onBackPressed() {
        if (detail) backFromDetail();
        else if (selectedTab != 0) selectTab(0);
        else super.onBackPressed();
    }

    private void backFromDetail() {
        hideKeyboard();
        if (screenHistory.isEmpty()) selectTab(selectedTab);
        else {
            screen = screenHistory.pop();
            screen.run();
        }
    }

    @Override protected void onDestroy() {
        dead = true;
        downloadQueue.forget(downloadObserver);
        if (player != null) player.observe(null);
        if (didBind) unbindService(connection);
        if (queueDialog != null) queueDialog.dismiss();
        if (settingsDialog != null) settingsDialog.dismiss();
        if (nowPlaying != null) nowPlaying.dismiss();
        if (accountDialog != null) accountDialog.dismiss();
        main.removeCallbacksAndMessages(null);
        network.shutdownNow();
        libraryWorker.shutdownNow();
        images.shutdownNow();
        super.onDestroy();
    }
}
