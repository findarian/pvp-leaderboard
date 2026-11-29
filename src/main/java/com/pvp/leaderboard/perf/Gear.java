/*
 * Copyright (c) 2020, Mazhar <https://twitter.com/maz_rs>
 * Copyright (c) 2020, Matsyir <https://github.com/matsyir>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.pvp.leaderboard.perf;

import java.util.*;
import net.runelite.api.gameval.ItemID;
import static net.runelite.api.gameval.ItemID.*;

/** Gear the maths needs by name, with the variants (Last Man Standing copies, poisoned and ornament versions) whose
 *  stats are read from the first id; the ammo; the rings. Adapted from PvP Performance Tracker's EquipmentData,
 *  RangeAmmoData and RingData. */
enum Gear
{
    DRAGON_CROSSBOW, KARILS_CROSSBOW, HUNTERS_SUNLIGHT_CROSSBOW, DRAGON_HUNTER_CROSSBOW, MAGIC_SHORTBOW,
    MAGIC_SHORTBOW_I, SCORCHING_BOW, TOXIC_BLOWPIPE, VOLATILE_NIGHTMARE_STAFF, SMOKE_BATTLESTAFF, WILDERNESS_SCEPTRE,
    VOID_MAGE_HELM, VOID_RANGE_HELM, VOID_MELEE_HELM, VOID_ELITE_BODY, VOID_ELITE_LEGS, VOID_GLOVES, VOID_BODY,
    VOID_LEGS, CRYSTAL_BOW, CRYSTAL_BOW_I, DRAGON_LONGSWORD, ARKAN_BLADE, SOULREAPER_AXE, RUNE_CROSSBOW,
    ARMADYL_CROSSBOW, DARK_BOW, HEAVY_BALLISTA, STATIUS_WARHAMMER, VESTAS_LONGSWORD, ARMADYL_GODSWORD, DRAGON_CLAWS,
    DRAGON_DAGGER, GRANITE_MAUL, AMULET_OF_FURY, BANDOS_TASSETS, BLESSED_SPIRIT_SHIELD, DHAROKS_HELM,
    DHAROKS_PLATEBODY, DHAROKS_PLATELEGS, DHAROKS_GREATAXE, GUTHANS_HELM, GUTHANS_PLATEBODY, GUTHANS_CHAINSKIRT,
    GUTHANS_WARSPEAR, KARILS_COIF, KARILS_TOP, KARILS_SKIRT, TORAGS_HELM, TORAGS_PLATEBODY, TORAGS_PLATELEGS,
    TORAGS_HAMMERS, VERACS_HELM, VERACS_PLATESKIRT, AHRIMS_HOOD, OBSIDIAN_HELMET, OBSIDIAN_PLATEBODY,
    OBSIDIAN_PLATELEGS, TZHAAR_SWORD, TZHAAR_KNIFE, TZHAAR_MACE, TZHAAR_MAUL, BERSERKER_NECKLACE,
    AMULET_OF_THE_DAMNED, AMULET_OF_BLOOD_FURY, MORRIGANS_JAVELIN, SPIRIT_SHIELD, HELM_OF_NEITIZNOT, AMULET_OF_GLORY,
    ABYSSAL_WHIP, DRAGON_DEFENDER, BLACK_DHIDE_BODY, RUNE_PLATELEGS, CLIMBING_BOOTS, BARROWS_GLOVES, ELDER_MAUL,
    INFERNAL_CAPE, GHRAZI_RAPIER, ZURIELS_STAFF, STAFF_OF_THE_DEAD, KODAI_WAND, AHRIMS_STAFF, MYSTIC_ROBE_TOP,
    MYSTIC_ROBE_BOTTOM, AHRIMS_ROBE_TOP, AHRIMS_ROBE_SKIRT, AMULET_OF_FIRE, OCCULT_NECKLACE, MAGES_BOOK,
    ETERNAL_BOOTS, IMBUED_ZAMORAK_CAPE, IMBUED_GUTHIX_CAPE, IMBUED_SARADOMIN_CAPE, TOME_OF_FIRE, WIZARD_BOOTS,
    GUTHIX_HALO, ZAMORAK_HALO, SARADOMIN_HALO, GHOSTLY_HOOD, GHOSTLY_ROBETOP, GHOSTLY_ROBE, BERSERKER_HELM,
    INFINITY_BOOTS, TORMENTED_BRACELET, NECKLACE_OF_ANGUISH, ELDER_CHAOS_TOP, ELDER_CHAOS_ROBE, ELDER_CHAOS_HOOD,
    FREMENNIK_KILT, SPIKED_MANACLES, RANGERS_TUNIC, GUTHIX_CHAPS, ZAMORAK_CHAPS, SARADOMIN_CHAPS, THIRD_AGE_MAGE_HAT,
    ANCIENT_GODSWORD, RUNE_DEFENDER, ZARYTE_CROSSBOW, BOW_OF_FAERDHINEN, LIGHT_BALLISTA, VERACS_FLAIL,
    VERACS_BRASSARD, UNHOLY_BOOK, ANCESTRAL_ROBE_TOP, ANCESTRAL_ROBE_BOTTOM, INQUISITORS_GREAT_HELM,
    INQUISITORS_HAUBERK, INQUISITORS_PLATESKIRT, INQUISITORS_MACE, THIRD_AGE_RANGE_TOP, THIRD_AGE_RANGE_LEGS,
    THIRD_AGE_RANGE_COIF, DRAGON_WARHAMMER, VOIDWAKER, DUAL_MACUAHUITL, BLOOD_MOON_CHESTPLATE, BLOOD_MOON_HELM,
    BLOOD_MOON_TASSETS, BLUE_MOON_SPEAR, BLUE_MOON_CHESTPLATE, BLUE_MOON_HELM, BLUE_MOON_TASSETS, ECLIPSE_ATLATL,
    ECLIPSE_MOON_CHESTPLATE, ECLIPSE_MOON_HELM, ECLIPSE_MOON_TASSETS, CRYSTAL_HELM, CRYSTAL_BODY, CRYSTAL_LEGS,
    AVERNIC_TREADS_MAX, OSMUMTENS_FANG, ELIDINIS_WARD_F, NOXIOUS_HALBERD, PURGING_STAFF, DRAGONFIRE_SHIELD,
    TWISTED_BUCKLER, MASORI_BODY_F, MASORI_CHAPS_F, TORVA_PLATELEGS, VIRTUS_MASK, VIRTUS_ROBE_TOP,
    VIRTUS_ROBE_BOTTOM, BURNING_CLAWS, ARANEA_BOOTS, ABYSSAL_DAGGER;

    static final int DEFAULT_RING = NZONE_BERZERKER_RING;
    private static final Map<Integer, Gear> BY_ID = new HashMap<>();

    /** The first item id of the row: the one the stats are read from. */
    int id;

    static
    {
        try (var in = new Scanner(Gear.class.getResourceAsStream("gear.tsv"), "UTF-8"))
        {
            while (in.hasNext())
            {
                Gear g = valueOf(in.next());
                for (String pair : in.nextLine().trim().split(" "))
                {
                    int item = Integer.parseInt(pair.substring(pair.indexOf('=') + 1));
                    if (g.id == 0) g.id = item;
                    BY_ID.putIfAbsent(item, g);
                }
            }
        }
    }

    static Gear of(int itemId)
    {
        return BY_ID.get(itemId);
    }

    /** The ammo a weapon fires: the worn ammo when it suits the weapon, else the weapon's usual ammo; null for none. */
    static Ammo ammo(Gear weapon, int worn)
    {
        Ammo a = Ammo.of(worn);
        return a != null && fits(weapon, a) ? a : usual(weapon);
    }

    private static boolean fits(Gear w, Ammo a)
    {
        if (w == RUNE_CROSSBOW) return a.kind == Ammo.BOLT;
        if (w == ARMADYL_CROSSBOW || w == DRAGON_CROSSBOW || w == DRAGON_HUNTER_CROSSBOW || w == ZARYTE_CROSSBOW)
            return a.kind == Ammo.DRAGON_BOLT || a.kind == Ammo.BOLT;
        if (w == HEAVY_BALLISTA || w == LIGHT_BALLISTA) return a == Ammo.DRAGON_JAVELIN;
        if (w == TOXIC_BLOWPIPE) return a.kind == Ammo.DART;
        if (w == DARK_BOW || w == MAGIC_SHORTBOW || w == MAGIC_SHORTBOW_I || w == SCORCHING_BOW)
            return a == Ammo.AMETHYST_ARROWS || a == Ammo.DRAGON_ARROW || a.seeking();
        if (w == KARILS_CROSSBOW) return a == Ammo.BOLT_RACK;
        return w == HUNTERS_SUNLIGHT_CROSSBOW && a == Ammo.MOONLIGHT_ANTLER_BOLTS;
    }

    private static Ammo usual(Gear w)
    {
        if (w == RUNE_CROSSBOW) return Ammo.DIAMOND_BOLTS_E;
        if (w == ARMADYL_CROSSBOW || w == DRAGON_CROSSBOW || w == DRAGON_HUNTER_CROSSBOW || w == ZARYTE_CROSSBOW)
            return Ammo.OPAL_DRAGON_BOLTS_E;
        if (w == TOXIC_BLOWPIPE) return Ammo.DRAGON_DARTS;
        if (w == HEAVY_BALLISTA || w == LIGHT_BALLISTA) return Ammo.DRAGON_JAVELIN;
        if (w == DARK_BOW || w == SCORCHING_BOW) return Ammo.DRAGON_ARROW;
        if (w == KARILS_CROSSBOW) return Ammo.BOLT_RACK;
        if (w == HUNTERS_SUNLIGHT_CROSSBOW) return Ammo.MOONLIGHT_ANTLER_BOLTS;
        return w == MAGIC_SHORTBOW || w == MAGIC_SHORTBOW_I ? Ammo.AMETHYST_ARROWS : null;
    }

    enum Ammo
    {
        RUNITE_BOLTS(XBOWS_CROSSBOW_BOLTS_RUNITE, 115, 0, 1, 0, 0),
        RUBY_BOLTS_E(XBOWS_CROSSBOW_BOLTS_ADAMANTITE_TIPPED_RUBY_ENCHANTED, 103, 0, 1, 0, 0),
        ONYX_BOLTS_E(XBOWS_CROSSBOW_BOLTS_RUNITE_TIPPED_ONYX_ENCHANTED, 120, 0, 1, 0, 0),
        RUBY_DRAGON_BOLTS_E(DRAGON_BOLTS_ENCHANTED_RUBY, 122, 1, 1, 0, 0),
        ONYX_DRAGON_BOLTS_E(DRAGON_BOLTS_ENCHANTED_ONYX, 122, 1, 1, 0, 0),
        DRAGONSTONE_BOLTS_E(XBOWS_CROSSBOW_BOLTS_RUNITE_TIPPED_DRAGONSTONE_ENCHANTED, 117, 0, 1, .2, .06),
        DIAMOND_BOLTS_E(XBOWS_CROSSBOW_BOLTS_ADAMANTITE_TIPPED_DIAMOND_ENCHANTED, 105, 0, 1.015, 0, 0),
        DRAGONSTONE_DRAGON_BOLTS_E(DRAGON_BOLTS_ENCHANTED_DRAGONSTONE, 122, 1, 1, .2, .06),
        OPAL_DRAGON_BOLTS_E(DRAGON_BOLTS_ENCHANTED_OPAL, 122, 1, 1, .1, .05),
        DIAMOND_DRAGON_BOLTS_E(DRAGON_BOLTS_ENCHANTED_DIAMOND, 122, 1, 1.015, 0, 0),
        ADAMANT_DARTS(ADAMANT_DART, 10, 2),
        RUNE_DARTS(RUNE_DART, 14, 2),
        DRAGON_DARTS(DRAGON_DART, 20, 2),
        AMETHYST_ARROWS(AMETHYST_ARROW, 55, 3),
        DRAGON_ARROW(ItemID.DRAGON_ARROW, 60, 3),
        SEEKING_BRONZE_ARROW(ItemID.SEEKING_BRONZE_ARROW, 7, 4),
        SEEKING_IRON_ARROW(ItemID.SEEKING_IRON_ARROW, 10, 4),
        SEEKING_STEEL_ARROW(ItemID.SEEKING_STEEL_ARROW, 16, 4),
        SEEKING_MITHRIL_ARROW(ItemID.SEEKING_MITHRIL_ARROW, 22, 4),
        SEEKING_ADAMANT_ARROW(ItemID.SEEKING_ADAMANT_ARROW, 31, 4),
        SEEKING_RUNE_ARROW(ItemID.SEEKING_RUNE_ARROW, 49, 4),
        SEEKING_AMETHYST_ARROW(ItemID.SEEKING_AMETHYST_ARROW, 55, 4),
        SEEKING_DRAGON_ARROW(ItemID.SEEKING_DRAGON_ARROW, 60, 4),
        SEEKING_BROAD_ARROWS(SEEKING_SLAYER_BROAD_ARROWS, 28, 4),
        DRAGON_JAVELIN(ItemID.DRAGON_JAVELIN, 150, 3),
        BOLT_RACK(BARROWS_KARIL_AMMO, 55, 3),
        MOONLIGHT_ANTLER_BOLTS(MOONLIGHT_ANTELOPE_BOLT, 60, 3);

        static final int BOLT = 0, DRAGON_BOLT = 1, DART = 2, SEEKING = 4;

        final int id;
        final int str;
        final int kind;
        /** The damage multiplier of a bolt's effect (diamond). */
        final double dmg;
        private final double specLvl;
        private final double specChance;

        Ammo(int id, int str, int kind)
        {
            this(id, str, kind, 1, 0, 0);
        }

        Ammo(int id, int str, int kind, double dmg, double specLvl, double specChance)
        {
            this.id = id;
            this.str = str;
            this.kind = kind;
            this.dmg = dmg;
            this.specLvl = specLvl;
            this.specChance = specChance;
        }

        /** The ammo an item is; Last Man Standing's dragonstone bolts (e) and opal dragon bolts (e) are those bolts. */
        static Ammo of(int itemId)
        {
            int id = itemId == BR_DSTONE_BOLTS_E ? DRAGONSTONE_BOLTS_E.id
                : itemId == BR_DRAGON_BOLTS_ENCHANTED_OPAL ? OPAL_DRAGON_BOLTS_E.id : itemId;
            for (Ammo a : values())
            {
                if (a.id == id) return a;
            }
            return null;
        }

        /** The average damage a bolt's effect adds at {@code range} (dragonstone, opal). */
        double bonusMax(int range)
        {
            return range * specLvl * specChance;
        }

        boolean seeking()
        {
            return kind == SEEKING;
        }
    }
}
