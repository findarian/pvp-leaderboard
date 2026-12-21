package com.pvp.leaderboard.tournament;

import com.google.gson.*;
import java.util.*;
import static com.pvp.leaderboard.util.JsonLenient.*;

/** A kit: its id, its name, its arena build and spellbook, its rows, and whether an item's variants count
 *  ({@code any}) or only the ids listed ({@code exact}), per row when the row says. */
public final class GearSet {
    public static final String VARIANTS_ANY = "any";
    public static final String VARIANTS_EXACT = "exact";
    /** The arena builds, in the kit screens' panel order. */
    public static final List<String> BUILDS = List.of("main", "zerker", "pure");
    static final List<String> SPELLBOOKS = List.of("standard", "ancient", "lunar", "arceuus");

    public final String setId;
    public final String name;
    public final String build;
    /** Null when the kit takes any spellbook. */
    public final String spellbook;
    public final String variants;
    public final List<GearItem> items;

    private GearSet(String setId, String name, String build, String spellbook, String variants, List<GearItem> items) {
        this.setId = setId;
        this.name = name;
        this.build = build;
        this.spellbook = spellbook;
        this.variants = variants;
        this.items = items;
    }

    /** The kit, or null without a {@code set_id}, a known build or a usable row; a junk row is skipped. */
    public static GearSet fromJson(JsonElement e) {
        if (e == null || !e.isJsonObject()) return null;
        var o = e.getAsJsonObject();
        String setId = optString(o, "set_id").trim();
        String build = optString(o, "build");
        List<GearItem> items = new ArrayList<>();
        for (var item : optArray(o, "items")) {
            GearItem parsed = GearItem.fromJson(item);
            if (parsed != null) items.add(parsed);
        }
        if (setId.isEmpty() || !BUILDS.contains(build) || items.isEmpty()) return null;
        String name = optString(o, "name").trim();
        String book = optString(o, "spellbook");
        return new GearSet(setId, name.isEmpty() ? setId : name, build, SPELLBOOKS.contains(book) ? book : null,
            VARIANTS_EXACT.equals(optString(o, "variants", VARIANTS_ANY)) ? VARIANTS_EXACT : VARIANTS_ANY,
            Collections.unmodifiableList(items));
    }

    /** The row's mode, else the kit's. */
    public String variantsFor(GearItem item) {
        return item.variants != null ? item.variants : variants;
    }

    public static String buildLabel(String build) {
        if ("main".equals(build)) return "Max/Med";
        if ("zerker".equals(build)) return "Zerker";
        if ("pure".equals(build)) return "1 Def Pure";
        return build;
    }

    /** The build a kit screen's text names; null for none. */
    public static String buildFromText(String text) {
        String t = plain(text);
        if (t.contains("max/med") || t.contains("max-med")) return "main";
        if (t.contains("zerker")) return "zerker";
        if (t.contains("1 def pure") || t.contains("1 def")) return "pure";
        return null;
    }

    public static String bookLabel(String key) {
        if (key == null) return null;
        switch (key) {
            case "standard": return "Standard";
            case "ancient": return "Ancient Magicks";
            case "lunar": return "Lunar";
            case "arceuus": return "Arceuus";
            default: return key;
        }
    }

    /** The spellbook a kit screen's text names; null for none. */
    public static String bookOfText(String text) {
        String t = plain(text);
        if (t.contains("ancient")) return "ancient";
        if (t.contains("lunar")) return "lunar";
        if (t.contains("arceuus")) return "arceuus";
        if (t.contains("standard") || t.contains("normal") || t.contains("modern")) return "standard";
        return null;
    }

    /** The spellbook a loadout's spellbook varbit holds; null for none. */
    public static String bookOfVarbit(int value) {
        return value >= 0 && value < SPELLBOOKS.size() ? SPELLBOOKS.get(value) : null;
    }

    private static String plain(String text) {
        if (text == null) return "";
        return text.replaceAll("<[^>]*>", "").replace(' ', ' ').trim().toLowerCase(Locale.ROOT);
    }
}
