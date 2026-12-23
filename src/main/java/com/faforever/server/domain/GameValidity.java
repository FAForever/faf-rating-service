package com.faforever.server.domain;

import jakarta.persistence.EnumeratedValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum GameValidity {
    VALID(0),
    TOO_MANY_DESYNCS(1),
    WRONG_VICTORY_CONDITION(2),
    NO_FOG_OF_WAR(3),
    CHEATS_ENABLED(4),
    PREBUILT_ENABLED(5),
    NORUSH_ENABLED(6),
    BAD_UNIT_RESTRICTIONS(7),
    BAD_MAP(8),
    TOO_SHORT(9),
    BAD_MOD(10),
    COOP_NOT_RANKED(11),
    MUTUAL_DRAW(12),
    SINGLE_PLAYER(13),
    FFA_NOT_RANKED(14),
    UNEVEN_TEAMS_NOT_RANKED(15),
    UNKNOWN_RESULT(16),
    UNLOCKED_TEAMS(17),
    MULTI_TEAM(18),
    HAS_AI_PLAYERS(19),
    CIVILIANS_REVEALED(20),
    WRONG_DIFFICULTY(21),
    EXPANSION_DISABLED(22),
    SPAWN_NOT_FIXED(23),
    OTHER_UNRANK(24),
    HOST_SET_UNRANKED(25);

    @EnumeratedValue
    private final int value;
}
