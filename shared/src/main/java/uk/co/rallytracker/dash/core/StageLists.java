package uk.co.rallytracker.dash.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The shared event library: an event's stage list (names, lengths, bogeys) in events/<name>.json in the log
 * bucket, saved once and downloaded onto each car's trip meter (and readable by the web app).
 */
public final class StageLists {
    public static final String PREFIX = "events/";

    private StageLists() {}

    static String key(String name) {
        return PREFIX + Layouts.checkName(name) + ".json";
    }

    static IOException refused(String what, Uploader.S3Reply r) {
        String why = r.code == 403 ? "refused (403): run aws\\setup-layout-library.ps1 once more so cars may use the event library"
                : r.code == 404 ? "not found (404)" : "error " + r.code;
        return new IOException(what + " " + why + " " + Uploader.shorten(r.text()));
    }

    /** [{name, modified}], by name. */
    public static List<Map<String, Object>> list(Uploader up) throws IOException {
        Uploader.S3Reply r = up.s3("GET", "", "list-type=2&prefix=" + Layouts.encodeQuery(PREFIX), null, null);
        if (r.code != 200) throw refused("Listing the events", r);
        List<Map<String, Object>> out = new ArrayList<>();
        Matcher m = Pattern.compile("<Contents>(.*?)</Contents>", Pattern.DOTALL).matcher(r.text());
        while (m.find()) {
            Matcher k = Pattern.compile("<Key>(.*?)</Key>").matcher(m.group(1));
            Matcher t = Pattern.compile("<LastModified>(.*?)</LastModified>").matcher(m.group(1));
            if (!k.find()) continue;
            String key = k.group(1).replace("&amp;", "&");
            if (!key.startsWith(PREFIX) || !key.endsWith(".json") || key.indexOf('/', PREFIX.length()) >= 0) continue;
            out.add(Json.obj("name", key.substring(PREFIX.length(), key.length() - 5), "modified", t.find() ? t.group(1) : null));
        }
        out.sort((x, y) -> String.valueOf(x.get("name")).compareToIgnoreCase(String.valueOf(y.get("name"))));
        return out;
    }

    public static void put(Uploader up, String name, List<Map<String, Object>> stages) throws IOException {
        byte[] body = Json.write(Json.obj("name", name, "stages", stages, "saved_ms", System.currentTimeMillis())).getBytes(StandardCharsets.UTF_8);
        Uploader.S3Reply r = up.s3("PUT", key(name), "", body, "application/json");
        if (r.code / 100 != 2) throw refused("Saving " + name, r);
    }

    /** The stages of a saved event, checked. */
    public static List<Map<String, Object>> get(Uploader up, String name) throws IOException {
        Uploader.S3Reply r = up.s3("GET", key(name), "", null, null);
        if (r.code != 200) throw refused("Loading " + name, r);
        Object o = Json.parse(r.text());
        if (!(o instanceof Map)) throw new IOException(name + " is not an event");
        return Trip.cleanStages(((Map<?, ?>) o).get("stages"));
    }

    public static void delete(Uploader up, String name) throws IOException {
        Uploader.S3Reply r = up.s3("DELETE", key(name), "", null, null);
        if (r.code / 100 != 2) throw refused("Removing " + name, r);
    }
}
