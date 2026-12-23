package com.faforever.server.rating.dto;

import com.faforever.server.domain.GameOutcome;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public record GameRateDetails(
        int gameId,
        Leaderboard leaderboard,
        List<Team> teams
) {

    public record Team(
            List<GamePlayerStats> playerStats
    ) {
        /// The team's result: [GameOutcome#VICTORY] if a player won, else [GameOutcome#DRAW] if a player drew, else
        /// [GameOutcome#UNKNOWN] if a player's result is unknown, else [GameOutcome#DEFEAT]. Like faf-game-service,
        /// `MUTUAL_DRAW` counts as a draw and `CONFLICTING` as unknown.
        public GameOutcome outcome() {
            Set<GameOutcome> playerOutcomes = playerStats.stream()
                                                         .map(GamePlayerStats::outcome)
                                                         .map(Team::normalize)
                                                         .collect(Collectors.toSet());
            if (playerOutcomes.contains(GameOutcome.VICTORY)) {
                return GameOutcome.VICTORY;
            }

            if (playerOutcomes.contains(GameOutcome.DRAW)) {
                return GameOutcome.DRAW;
            }

            if (playerOutcomes.contains(GameOutcome.UNKNOWN)) {
                return GameOutcome.UNKNOWN;
            }

            return GameOutcome.DEFEAT;
        }

        private static GameOutcome normalize(GameOutcome outcome) {
            return switch (outcome) {
                case MUTUAL_DRAW -> GameOutcome.DRAW;
                case CONFLICTING -> GameOutcome.UNKNOWN;
                case VICTORY, DEFEAT, DRAW, UNKNOWN -> outcome;
            };
        }
    }

}
