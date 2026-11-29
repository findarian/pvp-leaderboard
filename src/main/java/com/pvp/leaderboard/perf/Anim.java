/*
 * Copyright (c) 2021, Matsyir <https://github.com/matsyir>
 * Copyright (c) 2020, Mazhar <https://twitter.com/maz_rs>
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
import net.runelite.api.HeadIcon;
import net.runelite.api.Prayer;
import net.runelite.api.gameval.AnimationID;

/** Attack animations: the style, whether it is a special attack, a spell's base damage and the hitsplats it makes.
 *  Adapted from PvP Performance Tracker's AnimationData. */
enum Anim
{
    MELEE_VIGGORAS_CHAINMACE, MELEE_DAGGER_SLASH, MELEE_SPEAR_STAB, MELEE_SWORD_STAB, MELEE_SCIM_SLASH,
    MELEE_FANG_STAB, MELEE_FANG_SPEC, MELEE_GENERIC_SLASH, MELEE_BATTLEAXE_SLASH, MELEE_MACE_STAB,
    MELEE_BATTLEAXE_CRUSH, MELEE_2H_CRUSH, MELEE_2H_SLASH, MELEE_STAFF_CRUSH_2, MELEE_STAFF_CRUSH_3, MELEE_PUNCH,
    MELEE_KICK, MELEE_STAFF_STAB, MELEE_SPEAR_CRUSH, MELEE_STAFF_SLASH, MELEE_BLUE_MOON_FEND, MELEE_BLUE_MOON_JAB,
    MELEE_BLUE_MOON_SWIPE, MELEE_DLONG_SPEC, MELEE_DRAGON_MACE_SPEC, MELEE_DRAGON_DAGGER_SPEC,
    MELEE_DRAGON_WARHAMMER_SPEC, MELEE_VOIDWAKER_SPEC, MELEE_ABYSSAL_WHIP, MELEE_GRANITE_MAUL,
    MELEE_GRANITE_MAUL_SPEC, MELEE_DHAROKS_GREATAXE_CRUSH, MELEE_DHAROKS_GREATAXE_SLASH, MELEE_AHRIMS_STAFF_CRUSH,
    MELEE_OBBY_MAUL_CRUSH, MELEE_ABYSSAL_DAGGER_STAB, MELEE_ABYSSAL_BLUDGEON_CRUSH, MELEE_ABYSSAL_DAGGER_SPEC,
    MELEE_LEAF_BLADED_BATTLEAXE_CRUSH, MELEE_INQUISITORS_MACE, MELEE_BARRELCHEST_ANCHOR_CRUSH,
    MELEE_LEAF_BLADED_BATTLEAXE_SLASH, MELEE_GODSWORD_SLASH, MELEE_GODSWORD_CRUSH, MELEE_DRAGON_CLAWS_SPEC,
    MELEE_VLS_SPEC, MELEE_ELDER_MAUL, MELEE_ZAMORAK_GODSWORD_SPEC, MELEE_ZAMORAK_GODSWORD_OR_SPEC,
    MELEE_SARADOMIN_GODSWORD_SPEC, MELEE_SARADOMIN_GODSWORD_OR_SPEC, MELEE_BANDOS_GODSWORD_SPEC,
    MELEE_BANDOS_GODSWORD_OR_SPEC, MELEE_ARMADYL_GODSWORD_SPEC, MELEE_ARMADYL_GODSWORD_OR_SPEC,
    MELEE_ARMADYL_GODSWORD_LMS_SPEC, MELEE_SCYTHE, MELEE_GHAZI_RAPIER_STAB, MELEE_ANCIENT_GODSWORD_SPEC,
    MELEE_SOULREAPER_AXE_CRUSH, MELEE_SOULREAPER_AXE_SLASH, MELEE_SOULREAPER_AXE_SPEC, MELEE_DUAL_MACUACHUITL,
    MELEE_ELDER_MAUL2, MELEE_BURNING_CLAWS_SPEC, MELEE_ARKAN_BLADE_SPEC, MELEE_VERACS_FLAIL, MELEE_TORAGS_HAMMERS,
    MELEE_GUTHANS_WARSPEAR_STAB, MELEE_GUTHANS_WARSPEAR_SLASH, MELEE_GUTHANS_WARSPEAR_CRUSH, RANGED_SHORTBOW,
    RANGED_RUNE_KNIFE_PVP, RANGED_MAGIC_SHORTBOW_SPEC, RANGED_CROSSBOW_PVP, RANGED_BLOWPIPE, RANGED_DARTS,
    RANGED_BALLISTA, RANGED_DRAGON_THROWNAXE_SPEC, RANGED_RUNE_CROSSBOW, RANGED_BALLISTA_2, RANGED_RUNE_KNIFE,
    RANGED_DRAGON_KNIFE, RANGED_DRAGON_KNIFE_POISONED, RANGED_DRAGON_KNIFE_SPEC, RANGED_ZARYTE_CROSSBOW,
    RANGED_ZARYTE_CROSSBOW_PVP, RANGED_VENATOR, RANGED_ECLIPSE_ATLATL, RANGED_ECLIPSE_ATLATL_SPEC,
    RANGED_KARILS_CROSSBOW, RANGED_HUNTERS_SUNLIGHT_CROSSBOW, RANGED_DARK_BOW, RANGED_DARK_BOW_SPEC,
    RANGED_DRAGON_CROSSBOW_SPEC, MAGIC_STANDARD_BIND, MAGIC_STANDARD_STRIKE_BOLT_BLAST, MAGIC_STANDARD_BIND_STAFF,
    MAGIC_STANDARD_STRIKE_BOLT_BLAST_STAFF, MAGIC_STANDARD_WAVE_STAFF, MAGIC_STANDARD_SURGE_STAFF,
    MAGIC_STANDARD_GOD_SPELL, MAGIC_ANCIENT_SINGLE_TARGET, MAGIC_ANCIENT_MULTI_TARGET, MAGIC_ANCIENT_SMOKE_RUSH,
    MAGIC_ANCIENT_SHADOW_RUSH, MAGIC_ANCIENT_BLOOD_RUSH, MAGIC_ANCIENT_ICE_RUSH, MAGIC_ANCIENT_SMOKE_BLITZ,
    MAGIC_ANCIENT_SHADOW_BLITZ, MAGIC_ANCIENT_BLOOD_BLITZ, MAGIC_ANCIENT_ICE_BLITZ, MAGIC_ANCIENT_SMOKE_BURST,
    MAGIC_ANCIENT_SHADOW_BURST, MAGIC_ANCIENT_BLOOD_BURST, MAGIC_ANCIENT_ICE_BURST, MAGIC_ANCIENT_SMOKE_BARRAGE,
    MAGIC_ANCIENT_SHADOW_BARRAGE, MAGIC_ANCIENT_BLOOD_BARRAGE, MAGIC_ANCIENT_ICE_BARRAGE,
    MAGIC_VOLATILE_NIGHTMARE_STAFF_SPEC;

    private static final Map<Integer, Anim> BY_ID = new HashMap<>();

    int id;
    Style style;
    boolean spec;
    int spell;
    int hits;

    static
    {
        try (var in = new Scanner(Anim.class.getResourceAsStream("anims.tsv"), "UTF-8"))
        {
            while (in.hasNext())
            {
                Anim a = valueOf(in.next());
                a.id = in.nextInt();
                a.style = Style.valueOf(in.next());
                a.spec = in.nextInt() > 0;
                a.spell = in.nextInt();
                a.hits = in.nextInt();
                in.nextLine();
                if (a.id > 0) BY_ID.putIfAbsent(a.id, a);
            }
        }
    }

    /** The attack an animation is, or null. */
    static Anim of(int animationId)
    {
        return BY_ID.get(animationId);
    }

    /** A standard spellbook strike, bolt, blast, wave or surge (the fire spells' animations). */
    boolean standardSpell()
    {
        return this == MAGIC_STANDARD_STRIKE_BOLT_BLAST || this == MAGIC_STANDARD_STRIKE_BOLT_BLAST_STAFF
            || this == MAGIC_STANDARD_WAVE_STAFF || this == MAGIC_STANDARD_SURGE_STAFF;
    }

    /** Either Ancient cast, or the spell its graphic showed. */
    boolean ancient()
    {
        return compareTo(MAGIC_ANCIENT_SINGLE_TARGET) >= 0 && compareTo(MAGIC_ANCIENT_ICE_BARRAGE) <= 0;
    }

    boolean soulreaper()
    {
        return this == MELEE_SOULREAPER_AXE_CRUSH || this == MELEE_SOULREAPER_AXE_SLASH || this == MELEE_SOULREAPER_AXE_SPEC;
    }

    enum Style
    {
        STAB, SLASH, CRUSH, RANGED, MAGIC;

        boolean melee()
        {
            return ordinal() < 3;
        }

        /** The overhead that blocks this style. */
        HeadIcon protection()
        {
            return melee() ? HeadIcon.MELEE : this == RANGED ? HeadIcon.RANGED : HeadIcon.MAGIC;
        }

        /** The offensive prayers that suit this style. */
        Prayer[] prayers()
        {
            return melee() ? new Prayer[]{Prayer.ZEAL, Prayer.PIETY, Prayer.ULTIMATE_STRENGTH}
                : this == RANGED ? new Prayer[]{Prayer.RIGOUR, Prayer.DEADEYE, Prayer.EAGLE_EYE}
                : new Prayer[]{Prayer.AUGURY, Prayer.MYSTIC_VIGOUR, Prayer.MYSTIC_MIGHT};
        }
    }
}
