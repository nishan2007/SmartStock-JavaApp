package services;

import services.LanApiClient.TvAd;
import services.LanApiClient.TvPlayback;
import services.LanApiClient.TvScreen;
import services.LanApiClient.TvSettings;
import services.LanApiClient.TvPlaylist;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Store-local screen assignments. The authenticated device owns its outputs. */
final class DeckersTvStore {
    private static final com.google.gson.Gson GSON = LanJson.create();
    private DeckersTvStore() {}

    static List<TvScreen> screens(Connection c, int location) throws SQLException {
        return screens(c, location, null);
    }

    static List<TvScreen> screens(Connection c, int location, UUID requestingDevice) throws SQLException {
        return screens(c, location, requestingDevice, null);
    }

    static List<TvScreen> screens(Connection c, int location, UUID requestingDevice, DeckersTvLive live) throws SQLException {
        var result = new ArrayList<TvScreen>();
        try (var ps = c.prepareStatement("""
                SELECT t.*, coalesce(nullif(d.device_name,''), nullif(d.hostname,''), d.device_id::text) computer,
                       t.last_seen > now() - interval '60 seconds' online,
                       coalesce(pl.product_ids,t.product_ids) selected_ids
                FROM deckers_tv_screens t JOIN devices d USING(device_id)
                LEFT JOIN deckers_tv_playlists pl ON pl.location_id=t.location_id AND pl.playlist_id=t.playlist_id
                WHERE t.location_id=? AND d.last_store_id=t.location_id AND d.is_approved AND NOT d.is_blocked
                  AND d.access_mode IN ('CLIENT','SERVER')
                ORDER BY (t.output_key=?),computer,t.output_key,t.screen_id
                """)) {
            ps.setInt(1, location);
            ps.setString(2, LanApiClient.TV_MAIN);
            try (var r = ps.executeQuery()) {
                while (r.next()) {
                    result.add(new TvScreen(r.getString("screen_id"), r.getString("computer"),
                            r.getString("output_key"), r.getString("label"),
                            List.of((Integer[]) r.getArray("selected_ids").getArray()), r.getInt("seconds"),
                            r.getBoolean("enabled"), r.getLong("revision"), r.getBoolean("online"),
                            r.getObject("device_id").equals(requestingDevice),
                            live == null ? null : live.current(location, r.getObject("device_id", UUID.class),
                                    r.getString("output_key")),
                            r.getBoolean("catalog_ads") ? LanApiClient.TV_CATALOG : r.getString("playlist_id"),
                            GSON.fromJson(r.getString("presentation"), DeckersTvStyle.class)));
                }
            }
        }
        return result;
    }

    static List<TvPlaylist> playlists(Connection c, int location) throws SQLException {
        var result = new ArrayList<TvPlaylist>();
        try (var ps = c.prepareStatement("""
                SELECT playlist_id,name,product_ids,revision FROM deckers_tv_playlists
                WHERE location_id=? ORDER BY lower(name)
                """)) {
            ps.setInt(1, location);
            try (var r = ps.executeQuery()) {
                while (r.next()) result.add(new TvPlaylist(r.getString(1), r.getString(2),
                        List.of((Integer[])r.getArray(3).getArray()), r.getLong(4)));
            }
        }
        return result;
    }

    private static boolean validIds(List<Integer> ids) {
        return ids != null && ids.size() <= 200 && ids.stream().allMatch(id -> id != null && id > 0)
                && ids.stream().distinct().count() == ids.size();
    }

    static TvPlaylist savePlaylist(Connection c, int location, TvPlaylist list) throws SQLException {
        if (list == null || list.name() == null || list.name().isBlank() || list.name().length() > 64
                || !validIds(list.ids()) || list.ids().isEmpty()) throw new IllegalArgumentException();
        boolean create = list.id() == null;
        String sql = create ? """
                INSERT INTO deckers_tv_playlists(name,product_ids,location_id) VALUES (?,?,?)
                RETURNING playlist_id,revision
                """ : """
                UPDATE deckers_tv_playlists SET name=?,product_ids=?,revision=revision+1
                WHERE location_id=? AND playlist_id=? AND revision=? RETURNING playlist_id,revision
                """;
        try (var ps = c.prepareStatement(sql)) {
            ps.setString(1, list.name().strip());
            ps.setArray(2, c.createArrayOf("integer", list.ids().toArray()));
            ps.setInt(3, location);
            if (!create) {
                ps.setObject(4, UUID.fromString(list.id()));
                ps.setLong(5, list.revision());
            }
            try (var r = ps.executeQuery()) {
                return r.next() ? new TvPlaylist(r.getString(1), list.name().strip(), list.ids(), r.getLong(2)) : null;
            }
        }
    }

    static boolean removePlaylist(Connection c, int location, String id, long revision) throws SQLException {
        try (var ps = c.prepareStatement("""
                DELETE FROM deckers_tv_playlists p WHERE location_id=? AND playlist_id=? AND revision=?
                  AND NOT EXISTS (SELECT 1 FROM deckers_tv_screens t
                        WHERE t.location_id=p.location_id AND t.playlist_id=p.playlist_id)
                """)) {
            ps.setInt(1, location);
            ps.setObject(2, UUID.fromString(id));
            ps.setLong(3, revision);
            return ps.executeUpdate() == 1;
        } catch (SQLException conflict) {
            if ("23503".equals(conflict.getSQLState())) return false; // Assignment raced the delete.
            throw conflict;
        }
    }

    static boolean assign(Connection c, int location, TvSettings[] assignments) throws SQLException {
        if (assignments == null || assignments.length == 0 || assignments.length > 200
                || java.util.Arrays.stream(assignments).anyMatch(a -> a == null || a.id() == null
                    || a.playlistId() == null || !a.enabled() || a.mainConfirmed())) throw new IllegalArgumentException();
        java.util.Arrays.sort(assignments, java.util.Comparator.comparing(TvSettings::id));
        if (!c.getAutoCommit()) throw new SQLException("Playlist assignment requires its own transaction.");
        c.setAutoCommit(false);
        try {
            for (var assignment : assignments) {
                if (!configure(c, location, assignment)) {
                    c.rollback();
                    return false;
                }
            }
            c.commit();
            return true;
        } catch (SQLException | RuntimeException failure) {
            c.rollback();
            throw failure;
        } finally {
            c.setAutoCommit(true);
        }
    }

    static boolean configure(Connection c, int location, TvSettings settings) throws SQLException {
        if (settings == null || settings.id() == null || settings.label() == null || settings.label().length() > 64
                || settings.seconds() < 3 || settings.seconds() > 120 || !validIds(settings.ids())
                || (settings.enabled() && settings.ids().isEmpty() && settings.playlistId() == null)) {
            throw new IllegalArgumentException("Check screen name, duration and product selection.");
        }
        boolean catalog = LanApiClient.TV_CATALOG.equals(settings.playlistId());
        UUID playlist = catalog || settings.playlistId() == null ? null : UUID.fromString(settings.playlistId());
        try (var ps = c.prepareStatement("""
                UPDATE deckers_tv_screens t SET label=?, product_ids=?, seconds=?, enabled=?, revision=revision+1,
                    playlist_id=?,catalog_ads=?,presentation=coalesce(CAST(? AS jsonb), t.presentation)
                FROM devices d WHERE t.device_id=d.device_id AND d.is_approved AND NOT d.is_blocked
                  AND d.access_mode IN ('CLIENT','SERVER') AND d.last_store_id=t.location_id
                  AND t.location_id=? AND t.screen_id=? AND t.revision=?
                  AND (t.output_key<>? OR ?)
                  AND (CAST(? AS uuid) IS NULL OR EXISTS (
                      SELECT 1 FROM deckers_tv_playlists pl WHERE pl.location_id=t.location_id
                        AND pl.playlist_id=? AND pl.revision=?))
                """)) {
            ps.setString(1, settings.label().strip());
            ps.setArray(2, c.createArrayOf("integer", settings.playlistId() == null ? settings.ids().toArray() : new Integer[0]));
            ps.setInt(3, settings.seconds());
            ps.setBoolean(4, settings.enabled());
            ps.setObject(5, playlist);
            ps.setBoolean(6, catalog);
            ps.setString(7, settings.style() == null ? null : GSON.toJson(settings.style()));
            ps.setInt(8, location);
            ps.setObject(9, UUID.fromString(settings.id()));
            ps.setLong(10, settings.revision());
            ps.setString(11, LanApiClient.TV_MAIN);
            ps.setBoolean(12, !settings.enabled() || settings.mainConfirmed());
            ps.setObject(13, playlist);
            ps.setObject(14, playlist);
            ps.setLong(15, settings.playlistRevision());
            return ps.executeUpdate() == 1;
        }
    }

    static void announce(Connection c, int location, UUID device, String output) throws SQLException {
        try (var ps = c.prepareStatement("""
                INSERT INTO deckers_tv_screens(location_id,device_id,output_key) VALUES (?,?,?)
                ON CONFLICT (location_id,device_id,output_key) DO UPDATE SET last_seen=now()
                WHERE deckers_tv_screens.last_seen < now() - interval '20 seconds'
                """)) {
            ps.setInt(1, location);
            ps.setObject(2, device);
            ps.setString(3, output);
            ps.executeUpdate();
        }
    }

    static TvPlayback playback(Connection c, int location, UUID device, String output) throws SQLException {
        return playback(c, location, device, output, null);
    }

    private static final String SCREEN = """
            SELECT s.location_id,s.seconds,s.revision,s.enabled,s.presentation,s.catalog_ads,
                   coalesce(pl.product_ids,s.product_ids) ids
            FROM deckers_tv_screens s LEFT JOIN deckers_tv_playlists pl
              ON pl.location_id=s.location_id AND pl.playlist_id=s.playlist_id
            WHERE s.location_id=? AND s.device_id=? AND s.output_key=?
            """;
    private static final String PREVIEW = """
            SELECT CAST(? AS integer) location_id,10 seconds,0 revision,true enabled,'{}'::jsonb presentation,
                   true catalog_ads, '{}'::integer[] ids
            """;

    // Preview, player and protected asset requests all use the same location/stock/approval rules.
    // Keep the settings row even if no product qualifies, so the player can distinguish standby from stopped.
    private static final String ROTATION = """
            SELECT t.seconds,t.revision,t.enabled,t.presentation,eligible.*
            FROM target t LEFT JOIN LATERAL (
                SELECT p.product_id,p.name,p.size,p.color,p.flavor,p.price,
                       coalesce(ad.art,p.image_url) image_url,ad.kind,ad.ord
                FROM (
                    SELECT u.id,u.ord,NULL::text art,NULL::text kind
                    FROM unnest(t.ids) WITH ORDINALITY AS u(id,ord)
                    WHERE NOT t.catalog_ads AND t.enabled
                    UNION ALL
                    SELECT a.product_id,a.product_id,a.image_reference,a.image_kind
                    FROM product_image_coverage a JOIN image_assets asset
                      ON 'smartstock-asset:' || asset.asset_id::text=a.image_reference
                    WHERE t.catalog_ads AND t.enabled AND a.image_kind=? AND asset.category='PRODUCT'
                      AND asset.access_level='PUBLIC' AND asset.lifecycle_status NOT IN ('DELETED','DELETE_PENDING')
                ) ad
                JOIN products p ON p.product_id=ad.id
                JOIN inventory i ON i.product_id=p.product_id AND i.location_id=t.location_id
                WHERE p.is_active AND p.product_type='INVENTORY' AND i.quantity_on_hand>0
                  AND p.price>0 AND btrim(p.name)<>'' AND p.sku<>'SMARTSTOCK-MISC'
                  AND (ad.art IS NULL OR p.image_url=ad.art OR p.additional_image_urls @> jsonb_build_array(ad.art))
                  AND (CAST(? AS text) IS NULL OR coalesce(ad.art,p.image_url)=?)
            ) eligible ON true ORDER BY eligible.ord
            """;

    static List<TvAd> catalogPreview(Connection c, int location, String format) throws SQLException {
        return rotation(c, location, null, null, format, null, true).ads();
    }

    static TvPlayback playback(Connection c, int location, UUID device, String output, String format) throws SQLException {
        return rotation(c, location, device, output, format, null, false);
    }

    static boolean assignedImage(Connection c, int location, UUID device, String output, String format,
                                 String reference) throws SQLException {
        return reference != null && !rotation(c, location, device, output, format, reference, false).ads().isEmpty();
    }

    private static TvPlayback rotation(Connection c, int location, UUID device, String output, String format,
                                       String reference, boolean preview) throws SQLException {
        var ads = new ArrayList<TvAd>();
        String sql = "WITH target AS (" + (preview ? PREVIEW : SCREEN) + ") " + ROTATION;
        try (var ps = c.prepareStatement(sql)) {
            int index = 1;
            ps.setInt(index++, location);
            if (!preview) {
                ps.setObject(index++, device);
                ps.setString(index++, output);
            }
            ps.setString(index++, format);
            ps.setString(index++, reference);
            ps.setString(index, reference);
            try (var r = ps.executeQuery()) {
                if (!r.next()) return new TvPlayback(10, List.of());
                int seconds = r.getInt("seconds");
                long revision = r.getLong("revision");
                boolean enabled = r.getBoolean("enabled");
                var style = GSON.fromJson(r.getString("presentation"), DeckersTvStyle.class);
                do {
                    if (r.getObject("product_id") == null) continue;
                    ads.add(new TvAd(r.getInt("product_id"), r.getString("name"), r.getString("size"),
                            r.getString("color"), r.getString("flavor"), r.getBigDecimal("price"),
                            r.getString("image_url"), r.getString("kind")));
                } while (r.next());
                return new TvPlayback(seconds, ads, revision, enabled, style);
            }
        }
    }
}
