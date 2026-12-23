package com.faforever.server.rating.dto;

import com.faforever.server.domain.GameOutcome;

/// A player's result in a game, with the id of its `game_player_stats` row so rating changes can refer back to it.
public record GamePlayerStats(
        long id,
        int playerId,
        int teamIndex,
        GameOutcome outcome
) {}
