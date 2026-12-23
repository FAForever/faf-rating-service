package com.faforever.server.rating;

import com.faforever.server.config.TrueSkillProperties;
import com.faforever.server.domain.GameOutcome;
import com.faforever.server.rating.dto.GamePlayerStats;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.PlayerRating;
import de.gesundkrank.jskills.GameInfo;
import de.gesundkrank.jskills.IPlayer;
import de.gesundkrank.jskills.ITeam;
import de.gesundkrank.jskills.Player;
import de.gesundkrank.jskills.Rating;
import de.gesundkrank.jskills.Team;
import de.gesundkrank.jskills.trueskill.TwoTeamTrueSkillCalculator;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// Calculates TrueSkill rating changes for a game.
///
/// It keeps no state between calls, so the [RatingHandler] can call [#rate] from several threads at once.
@Slf4j
@ApplicationScoped
class TwoTeamTrueSkillService {

    // jskills ranks teams from 1 (best); teams with the same rank drew
    private static final int WINNER_RANK = 1;
    private static final int LOSER_RANK = 2;

    private final GameInfo gameInfo;

    TwoTeamTrueSkillService(TrueSkillProperties trueSkillProperties) {
        this.gameInfo = new GameInfo(trueSkillProperties.initialMean(), trueSkillProperties.initialDeviation(),
                                     trueSkillProperties.beta(), trueSkillProperties.dynamicsFactor(),
                                     trueSkillProperties.drawProbability());
    }

    PlayerRating initialRating() {
        Rating defaultRating = gameInfo.getDefaultRating();
        return new PlayerRating(defaultRating.getMean(), defaultRating.getStandardDeviation());
    }

    /// Returns the new rating of every player in the game, by player id.
    ///
    /// Players missing from `currentRatings` start from the initial rating. A team with a player who won is the victor;
    /// if every player lost, the game is a draw.
    ///
    /// @throws IllegalArgumentException when there are fewer than two teams or more than one team won
    Map<Integer, PlayerRating> rate(List<GameRateDetails.Team> teams, Map<Integer, PlayerRating> currentRatings) {
        if (teams.size() != 2) {
            throw new IllegalArgumentException(
                    "%d teams, need exactly 2".formatted(teams.size()));
        }
        int[] ranks = ranks(teams);

        Map<Integer, IPlayer> players = new HashMap<>();
        List<ITeam> ratingTeams = new ArrayList<>(teams.size());
        for (GameRateDetails.Team team : teams) {
            Team ratingTeam = new Team();
            for (GamePlayerStats stats : team.playerStats()) {
                int playerId = stats.playerId();
                IPlayer player = new Player<>(playerId);
                players.put(playerId, player);
                PlayerRating rating = currentRatings.getOrDefault(playerId, initialRating());
                ratingTeam.addPlayer(player, new Rating(rating.mean(), rating.deviation()));
            }
            ratingTeams.add(ratingTeam);
        }

        LOG.debug("Rating with teams {} and ranks {}", ratingTeams, ranks);
        Map<IPlayer, Rating> newRatings = new TwoTeamTrueSkillCalculator().calculateNewRatings(gameInfo, ratingTeams, ranks);

        Map<Integer, PlayerRating> result = new HashMap<>();
        players.forEach((playerId, player) -> {
            Rating newRating = newRatings.get(player);
            if (newRating == null) {
                LOG.warn("JSkills returned no new rating for player id {}", playerId);
                return;
            }
            result.put(playerId, new PlayerRating(newRating.getMean(), newRating.getStandardDeviation()));
        });
        return result;
    }

    private static int[] ranks(List<GameRateDetails.Team> teams) {
        boolean[] victorious = new boolean[teams.size()];
        int victoriousTeams = 0;
        for (int i = 0; i < teams.size(); i++) {
            victorious[i] = teams.get(i).outcome() == GameOutcome.VICTORY;
            if (victorious[i]) {
                victoriousTeams++;
            }
        }
        if (victoriousTeams > 1) {
            throw new IllegalArgumentException("Has inconsistent outcomes: %s".formatted(teams.stream()
                                                                                                         .map(GameRateDetails.Team::outcome)
                                                                                                         .toList()));
        }

        int[] ranks = new int[teams.size()];
        if (victoriousTeams == 1) {
            for (int i = 0; i < ranks.length; i++) {
                ranks[i] = victorious[i] ? WINNER_RANK : LOSER_RANK;
            }
            return ranks;
        }

        Arrays.fill(ranks, WINNER_RANK);
        return ranks;
    }
}
