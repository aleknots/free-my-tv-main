package io.freemytv;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.tv.TvContract;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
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

/**
 * The tvOS Top Shelf: what each app on the shelf publishes to the TV (Android TV's "Continue watching" row and the
 * apps' own channels, the rows the stock home screen shows), read from the TV provider. READ_EPG_DATA (a normal
 * permission) lets the provider hand over every program marked searchable, which is what apps publish for the home
 * screen. Nothing leaves the TV: the images come from the addresses the apps themselves gave.
 * One query for all apps every few minutes; images only for the app in focus, a few kept ready.
 */
final class TopShelf {
    interface Listener { void onTopShelf(); }

    /** One title: what the hero shows and what OK opens. */
    static final class Entry {
        String pkg, title, meta, label, image, intentUri, key;
        /** How much was watched (0 to 1), or -1. */
        float progress = -1;
    }

    static final long MAX_AGE_MS = 3 * 60_000;
    /** Titles per app (the carousel's dots). */
    static final int PER_APP = 8;
    /** Images kept ready (each is a full-screen texture on the GPU plus its small glass copies). */
    private static final int CACHED = 4;
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    private static TopShelf instance;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService queries = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new ArrayList<>();
    private volatile Map<String, List<Entry>> byApp = Collections.emptyMap();
    private long loadedAt;
    private boolean loading;
    private final LinkedHashMap<String, Backdrop> ready = new LinkedHashMap<>(8, 0.75f, true);
    private final Set<String> fetching = new HashSet<>(), failed = new HashSet<>();

    private TopShelf(Context c) {
        context = c.getApplicationContext();
    }

    static synchronized TopShelf get(Context c) {
        if (instance == null) instance = new TopShelf(c);
        return instance;
    }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }

    private void notifyListeners() {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) l.onTopShelf();
        });
    }

    /** The titles an app publishes (empty when none, or before the first read). */
    List<Entry> of(String pkg) {
        List<Entry> l = pkg == null ? null : byApp.get(pkg);
        return l == null ? Collections.emptyList() : l;
    }

    /** Reads the provider again when the last read is older than `maxAge` (main thread; the query runs in the background). */
    void refreshIfStale(long maxAge) {
        if (loading || loadedAt != 0 && SystemClock.elapsedRealtime() - loadedAt < maxAge) return;
        refresh();
    }

    void refresh() {
        if (loading) return;
        loading = true;
        queries.execute(() -> {
            Map<String, List<Entry>> next = null;
            try {
                next = read();
            } catch (RuntimeException e) {
                AppLog.w("top shelf: " + e.getMessage());
            }
            final Map<String, List<Entry>> result = next;
            main.post(() -> {
                loading = false;
                loadedAt = SystemClock.elapsedRealtime();
                if (result != null) {
                    byApp = result;
                    for (Listener l : new ArrayList<>(listeners)) l.onTopShelf();
                }
            });
        });
    }

    // MARK: - The TV provider

    private Map<String, List<Entry>> read() {
        ContentResolver cr = context.getContentResolver();
        // Channels: which ones the person keeps on the home screen (browsable) and their names.
        Map<Long, String> channelName = new HashMap<>();
        Set<Long> shown = new HashSet<>();
        try (Cursor c = cr.query(TvContract.Channels.CONTENT_URI, null, null, null, null)) {
            if (c != null) {
                int id = c.getColumnIndex(TvContract.Channels._ID), name = c.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME);
                int browsable = c.getColumnIndex(TvContract.Channels.COLUMN_BROWSABLE), type = c.getColumnIndex(TvContract.Channels.COLUMN_TYPE);
                while (c.moveToNext()) {
                    if (type >= 0 && !TvContract.Channels.TYPE_PREVIEW.equals(c.getString(type))) continue;
                    long cid = c.getLong(id);
                    channelName.put(cid, name < 0 ? "" : str(c, name));
                    if (browsable < 0 || c.getInt(browsable) != 0) shown.add(cid);
                }
            }
        } catch (RuntimeException e) {
            AppLog.w("top shelf channels: " + e.getMessage());
        }
        Map<String, List<Entry>> out = new HashMap<>();
        Map<String, Set<String>> titles = new HashMap<>();
        // First what the person was watching (newest first), then each channel's titles in the app's own order.
        try (Cursor c = cr.query(TvContract.WatchNextPrograms.CONTENT_URI, null, null, null, null)) {
            if (c != null) {
                List<Object[]> rows = new ArrayList<>();
                int at = c.getColumnIndex(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS);
                AppLog.w("top shelf: " + c.getCount() + " Continue Watching rows");
                while (c.moveToNext()) {
                    Entry e = entry(c);
                    if (e == null) continue;
                    e.label = Ui.tr("Continue Watching");
                    rows.add(new Object[] {at < 0 ? 0L : c.getLong(at), e});
                }
                Collections.sort(rows, (a, b) -> Long.compare((Long) b[0], (Long) a[0]));
                for (Object[] r : rows) add(out, titles, (Entry) r[1]);
            }
        } catch (RuntimeException e) {
            AppLog.w("top shelf watch next: " + e.getMessage());
        }
        try (Cursor c = cr.query(TvContract.PreviewPrograms.CONTENT_URI, null, null, null, null)) {
            if (c != null) {
                int channel = c.getColumnIndex(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID);
                int weight = c.getColumnIndex(TvContract.PreviewPrograms.COLUMN_WEIGHT);
                List<Object[]> rows = new ArrayList<>();
                AppLog.w("top shelf: " + c.getCount() + " channel program rows");
                while (c.moveToNext()) {
                    long cid = channel < 0 ? -1 : c.getLong(channel);
                    if (!shown.contains(cid)) continue;   // a channel the person took off the home screen
                    Entry e = entry(c);
                    if (e == null) continue;
                    e.label = channelName.containsKey(cid) ? channelName.get(cid) : "";
                    rows.add(new Object[] {cid, weight < 0 ? 0 : c.getInt(weight), e});
                }
                // Each channel together, the heaviest title first (the order the app asks for).
                Collections.sort(rows, (a, b) -> {
                    int byChannel = Long.compare((Long) a[0], (Long) b[0]);
                    return byChannel != 0 ? byChannel : Integer.compare((Integer) b[1], (Integer) a[1]);
                });
                for (Object[] r : rows) add(out, titles, (Entry) r[2]);
            }
        } catch (RuntimeException e) {
            AppLog.w("top shelf previews: " + e.getMessage());
        }
        // Apps whose own rows the TV keeps to itself (only its privileged apps may read them, as on TCL's Android 11):
        // what's trending on that service in the region, from TMDB, when there's a key.
        Map<String, List<Entry>> hot = trending();
        for (Map.Entry<String, List<Entry>> app : hot.entrySet()) if (!out.containsKey(app.getKey())) out.put(app.getKey(), app.getValue());
        StringBuilder found = new StringBuilder();
        for (Map.Entry<String, List<Entry>> app : out.entrySet()) found.append(' ').append(app.getKey()).append('=').append(app.getValue().size());
        AppLog.w("top shelf: " + channelName.size() + " channels (" + shown.size() + " on the home screen);" + found);
        return out;
    }

    private static void add(Map<String, List<Entry>> out, Map<String, Set<String>> titles, Entry e) {
        List<Entry> list = out.get(e.pkg);
        if (list == null) out.put(e.pkg, list = new ArrayList<>());
        Set<String> seen = titles.get(e.pkg);
        if (seen == null) titles.put(e.pkg, seen = new HashSet<>());
        if (list.size() >= PER_APP || !seen.add(e.title.toLowerCase(Ui.locale()))) return;   // the same title in two rows
        list.add(e);
    }

    /** A program row as an entry; null without a package, a title, an image or a way to open it. */
    private static Entry entry(Cursor c) {
        int browsable = c.getColumnIndex("browsable");
        if (browsable >= 0 && c.getInt(browsable) == 0) return null;
        Entry e = new Entry();
        e.pkg = str(c, c.getColumnIndex("package_name"));
        e.title = str(c, c.getColumnIndex("title"));
        e.intentUri = str(c, c.getColumnIndex("intent_uri"));
        // The wide picture first (the hero is 16:9); the poster when that's all there is.
        String thumb = str(c, c.getColumnIndex("thumbnail_uri")), poster = str(c, c.getColumnIndex("poster_art_uri"));
        int aspect = c.getColumnIndex("poster_art_aspect_ratio");
        boolean wide = aspect < 0 || c.isNull(aspect) || c.getInt(aspect) == TvContract.PreviewPrograms.ASPECT_RATIO_16_9;
        e.image = wide && !poster.isEmpty() ? poster : !thumb.isEmpty() ? thumb : poster;
        if (e.pkg.isEmpty() || e.title.isEmpty() || e.image.isEmpty() || e.intentUri.isEmpty()) return null;
        e.key = e.pkg + "|" + e.image;
        e.meta = meta(c);
        int position = c.getColumnIndex("last_playback_position_millis"), duration = c.getColumnIndex("duration_millis");
        if (position >= 0 && duration >= 0 && !c.isNull(position) && c.getLong(duration) > 0) {
            e.progress = Math.max(0, Math.min(1, c.getLong(position) / (float) c.getLong(duration)));
        }
        return e;
    }

    /** "S1:E2 · The Episode" for an episode, else the description (the hero cuts it to two lines). */
    private static String meta(Cursor c) {
        String season = str(c, c.getColumnIndex("season_display_number")), episode = str(c, c.getColumnIndex("episode_display_number"));
        String episodeTitle = str(c, c.getColumnIndex("episode_title"));
        StringBuilder sb = new StringBuilder();
        if (!season.isEmpty() && !episode.isEmpty()) sb.append(Ui.trf("S{s}:E{e}", "s", season, "e", episode));
        else if (!episode.isEmpty()) sb.append(Ui.trf("Episode {n}", "n", episode));
        if (!episodeTitle.isEmpty()) sb.append(sb.length() > 0 ? " · " : "").append(episodeTitle);
        if (sb.length() > 0) return sb.toString();
        return str(c, c.getColumnIndex("short_description"));
    }

    private static String str(Cursor c, int column) {
        if (column < 0 || c.isNull(column)) return "";
        String s = c.getString(column);
        return s == null ? "" : s.trim();
    }

    // MARK: - TMDB: what's trending on each streaming app

    /** TV app → its name on TMDB's watch providers (lowercase; the shortest name that contains it wins, not "… with Ads"). */
    private static final String[][] SERVICES = {
        {"com.netflix.ninja", "netflix"},
        {"com.amazon.amazonvideo.livingroom", "prime video"},
        {"com.disney.disneyplus", "disney"},
        {"com.apple.atve.androidtv.appletv", "apple tv"},
        {"com.globo.globotv", "globoplay"},
        {"com.wbd.stream", "max"},
        {"com.hbo.hbonow", "max"},
        {"com.cbs.ott", "paramount"},
        {"com.crunchyroll.crunchyroid", "crunchyroll"},
        {"com.mercadolibre.android.mplay_tv", "mercado play"},
    };
    private static final long TRENDING_EVERY = 6 * 3600_000L, TRENDING_RETRY = 15 * 60_000L;
    private Map<String, List<Entry>> trending = Collections.emptyMap();
    private long trendingAt;
    private String trendingFor = "";   // the key and language the list was made with

    /** The cached list, made again every few hours (in the query thread: network allowed). */
    private Map<String, List<Entry>> trending() {
        String key = Recs.key();
        if (key.isEmpty()) return Collections.emptyMap();
        String stamp = key.hashCode() + "|" + Recs.lang() + "|" + Recs.REGION;
        long now = SystemClock.elapsedRealtime();
        boolean fresh = stamp.equals(trendingFor) && trendingAt != 0
                && now - trendingAt < (trending.isEmpty() ? TRENDING_RETRY : TRENDING_EVERY);
        if (fresh) return trending;
        trendingAt = now;
        trendingFor = stamp;
        try {
            trending = fetchTrending(key);
        } catch (IOException | org.json.JSONException | RuntimeException e) {
            AppLog.w("top shelf trending: " + e.getMessage());
        }
        return trending;
    }

    private Map<String, List<Entry>> fetchTrending(String key) throws IOException, org.json.JSONException {
        android.content.pm.PackageManager pm = context.getPackageManager();
        // TMDB's provider ids for this region (movies and shows share them).
        Map<String, Integer> ids = new HashMap<>();
        Map<String, Integer> nameLength = new HashMap<>();
        for (String kind : new String[] {"tv", "movie"}) {
            org.json.JSONArray list = Recs.request("/watch/providers/" + kind + "?language=" + Recs.lang()
                    + "&watch_region=" + Recs.REGION, key).optJSONArray("results");
            for (int i = 0; list != null && i < list.length(); i++) {
                org.json.JSONObject p = list.optJSONObject(i);
                if (p == null) continue;
                String name = p.optString("provider_name").toLowerCase(java.util.Locale.ROOT);
                for (String[] s : SERVICES) {
                    if (!name.contains(s[1]) || s[1].equals("max") && !name.matches("(hbo )?max.*")) continue;
                    Integer was = nameLength.get(s[0]);
                    if (was == null || name.length() < was) {
                        ids.put(s[0], p.optInt("provider_id"));
                        nameLength.put(s[0], name.length());
                    }
                }
            }
        }
        Map<String, List<Entry>> out = new HashMap<>();
        for (String[] s : SERVICES) {
            Integer id = ids.get(s[0]);
            if (id == null || out.containsKey(s[0]) || pm.getLeanbackLaunchIntentForPackage(s[0]) == null) continue;
            List<Entry> shows = discover("tv", id, s[0], key), movies = discover("movie", id, s[0], key);
            List<Entry> both = new ArrayList<>();
            for (int i = 0; both.size() < PER_APP && (i < shows.size() || i < movies.size()); i++) {   // a show, a movie…
                if (i < shows.size()) both.add(shows.get(i));
                if (i < movies.size() && both.size() < PER_APP) both.add(movies.get(i));
            }
            if (!both.isEmpty()) out.put(s[0], both);
        }
        return out;
    }

    /** The service's most popular shows (or movies) in the region right now, with a wide image. */
    private static List<Entry> discover(String kind, int provider, String pkg, String key) throws IOException, org.json.JSONException {
        boolean tv = kind.equals("tv");
        org.json.JSONArray results = Recs.request("/discover/" + kind + "?language=" + Recs.lang() + "&watch_region=" + Recs.REGION
                + "&with_watch_providers=" + provider + "&with_watch_monetization_types=flatrate&sort_by=popularity.desc"
                + "&include_adult=false&page=1", key).optJSONArray("results");
        List<Entry> out = new ArrayList<>();
        for (int i = 0; results != null && i < results.length() && out.size() < PER_APP / 2; i++) {
            org.json.JSONObject r = results.optJSONObject(i);
            if (r == null) continue;
            String title = r.optString(tv ? "name" : "title").trim(), backdrop = r.optString("backdrop_path");
            if (title.isEmpty() || backdrop.isEmpty() || "null".equals(backdrop)) continue;
            Entry e = new Entry();
            e.pkg = pkg;
            e.title = title;
            e.image = "https://image.tmdb.org/t/p/" + (Backdrop.W <= 1280 ? "w1280" : "original") + backdrop;
            e.key = pkg + "|" + e.image;
            e.label = Ui.tr("Trending");
            String date = r.optString(tv ? "first_air_date" : "release_date");
            String year = date.length() >= 4 ? date.substring(0, 4) : "";
            String what = tv ? Ui.tr("Series") : Ui.tr("Movie");
            String overview = r.optString("overview").trim();
            e.meta = what + (year.isEmpty() ? "" : " · " + year) + (overview.isEmpty() ? "" : " · " + overview);
            e.intentUri = "";   // TMDB doesn't know the app's own address: OK opens the app
            out.add(e);
        }
        return out;
    }

    // MARK: - Opening a title

    /**
     * The app's own address for the title, kept to that app: an intent pointing at another package, or carrying
     * permission grants, opens the app's home instead.
     */
    static Intent intent(Entry e) {
        if (e.intentUri == null || e.intentUri.isEmpty()) return null;   // a TMDB title: the app's home
        Intent i;
        try {
            i = e.intentUri.startsWith("intent:") || e.intentUri.startsWith("#Intent")
                    ? Intent.parseUri(e.intentUri, Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, Uri.parse(e.intentUri));
        } catch (java.net.URISyntaxException | RuntimeException ex) {
            return null;
        }
        if (i.getComponent() != null && !e.pkg.equals(i.getComponent().getPackageName())) return null;
        if (i.getPackage() != null && !e.pkg.equals(i.getPackage())) return null;
        i.setSelector(null);
        i.setPackage(e.pkg);
        i.setFlags(i.getFlags() & ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        return i;
    }

    // MARK: - Images

    /** The entry's backdrop when it's ready; otherwise null, and it starts loading (the listener hears when it's there). */
    Backdrop backdrop(Entry e) {
        if (e == null) return null;
        synchronized (ready) {
            Backdrop b = ready.get(e.key);
            if (b != null || failed.contains(e.key) || !fetching.add(e.key)) return b;
        }
        final String key = e.key, address = e.image;
        images.execute(() -> {
            Backdrop b = null;
            try {
                Bitmap bitmap = decode(load(address));
                if (bitmap != null) b = Backdrop.make(bitmap, false);
            } catch (IOException | RuntimeException | OutOfMemoryError ex) {
                AppLog.w("top shelf image: " + ex.getMessage());
            }
            synchronized (ready) {
                fetching.remove(key);
                if (b == null) {
                    failed.add(key);
                } else {
                    ready.put(key, b);
                    while (ready.size() > CACHED) ready.remove(ready.keySet().iterator().next());
                }
            }
            if (b != null) notifyListeners();
        });
        return null;
    }

    /** Whether the entry's image is in memory already. */
    boolean isReady(Entry e) {
        synchronized (ready) {
            return e != null && ready.containsKey(e.key);
        }
    }

    /** Whether the entry's image can't be loaded (a bad address): the carousel skips it. */
    boolean hasFailed(Entry e) {
        synchronized (ready) {
            return e != null && failed.contains(e.key);
        }
    }

    private byte[] load(String address) throws IOException {
        Uri uri = Uri.parse(address);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme();
        if (scheme.equals("https")) {
            HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            try (InputStream in = c.getInputStream()) {
                return read(in);
            } finally {
                c.disconnect();
            }
        }
        if (scheme.equals("content") || scheme.equals("android.resource")) {
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("no image at " + scheme);
                return read(in);
            } catch (SecurityException e) {
                throw new IOException("image not shared: " + e.getMessage());
            }
        }
        throw new IOException("unsupported image address (" + scheme + ")");
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);
        byte[] buffer = new byte[16384];
        int n, total = 0;
        while ((n = in.read(buffer)) > 0) {
            total += n;
            if (total > MAX_BYTES) throw new IOException("image too large");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** Decoded no bigger than needed for the screen. */
    private static Bitmap decode(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (bounds.outWidth / (opts.inSampleSize * 2) >= Backdrop.W) opts.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }
}
