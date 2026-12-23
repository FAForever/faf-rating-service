package com.faforever.server.testutil;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.rating.dto.GamePlayerStats;

public class DtoCreator {

    public static GamePlayerStats gamePlayerStats(long id, int playerId, int teamIndex, GameOutcome outcome) {
        return new GamePlayerStats(id, playerId, teamIndex, outcome);
    }
}
