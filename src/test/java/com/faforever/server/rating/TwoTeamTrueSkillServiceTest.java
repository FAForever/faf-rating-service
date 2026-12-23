package com.faforever.server.rating;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.rating.dto.GamePlayerStats;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.PlayerRating;
import io.quarkus.test.component.QuarkusComponentTest;
import io.quarkus.test.component.TestConfigProperty;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.faforever.server.domain.GameOutcome.DEFEAT;
import static com.faforever.server.domain.GameOutcome.DRAW;
import static com.faforever.server.domain.GameOutcome.VICTORY;
import static com.faforever.server.testutil.DtoCreator.gamePlayerStats;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@QuarkusComponentTest
@TestConfigProperty(key = "faf.rating.trueskill.initial-mean", value = "1500")
@TestConfigProperty(key = "faf.rating.trueskill.initial-deviation", value = "500")
@TestConfigProperty(key = "faf.rating.trueskill.beta", value = "240")
@TestConfigProperty(key = "faf.rating.trueskill.dynamics-factor", value = "10")
@TestConfigProperty(key = "faf.rating.trueskill.draw-probability", value = "0.10")
class TwoTeamTrueSkillServiceTest {

    private static final double INITIAL_MEAN = 1500;
    private static final double INITIAL_DEVIATION = 500;

    @Inject
    TwoTeamTrueSkillService ratingService;

    @Test
    void oneVsOneWinnerGainsWhatLoserLoses() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, VICTORY)),
                team(stats(2, 3, DEFEAT))
        ), Map.of());

        PlayerRating winner = rating(ratings, 1);
        PlayerRating loser = rating(ratings, 2);
        assertThat(winner.mean(), greaterThan(INITIAL_MEAN));
        assertThat(loser.mean(), lessThan(INITIAL_MEAN));
        assertThat(winner.mean() - INITIAL_MEAN, closeTo(INITIAL_MEAN - loser.mean(), 1e-6));
        assertThat(winner.deviation(), lessThan(INITIAL_DEVIATION));
        assertThat(loser.deviation(), lessThan(INITIAL_DEVIATION));
    }

    @Test
    void secondTeamCanWin() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, DEFEAT)),
                team(stats(2, 3, VICTORY))
        ), Map.of());

        assertThat(rating(ratings, 1).mean(), lessThan(INITIAL_MEAN));
        assertThat(rating(ratings, 2).mean(), greaterThan(INITIAL_MEAN));
    }

    @Test
    void teamWithAnyVictoryWins() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, VICTORY), stats(2, 2, DEFEAT)),
                team(stats(3, 3, DEFEAT), stats(4, 3, DEFEAT))
        ), Map.of());

        assertThat(ratings.size(), equalTo(4));
        assertThat(rating(ratings, 1).mean(), greaterThan(INITIAL_MEAN));
        assertThat(rating(ratings, 2).mean(), greaterThan(INITIAL_MEAN));
        assertThat(rating(ratings, 3).mean(), lessThan(INITIAL_MEAN));
        assertThat(rating(ratings, 4).mean(), lessThan(INITIAL_MEAN));
    }

    @Test
    void unevenTeamsAreRated() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, VICTORY)),
                team(stats(2, 3, DEFEAT), stats(3, 3, DEFEAT))
        ), Map.of());

        assertThat(ratings.size(), equalTo(3));
        assertThat(rating(ratings, 1).mean(), greaterThan(INITIAL_MEAN));
        assertThat(rating(ratings, 2).mean(), lessThan(INITIAL_MEAN));
        assertThat(rating(ratings, 3).mean(), lessThan(INITIAL_MEAN));
    }

    @Test
    void allDefeatedIsADraw() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, DEFEAT)),
                team(stats(2, 3, DEFEAT))
        ), Map.of());

        assertThat(rating(ratings, 1).mean(), closeTo(INITIAL_MEAN, 1e-6));
        assertThat(rating(ratings, 2).mean(), closeTo(INITIAL_MEAN, 1e-6));
        assertThat(rating(ratings, 1).deviation(), lessThan(INITIAL_DEVIATION));
        assertThat(rating(ratings, 2).deviation(), lessThan(INITIAL_DEVIATION));
    }

    @Test
    void allDrawnIsADraw() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, DRAW)),
                team(stats(2, 3, DRAW))
        ), Map.of());

        assertThat(rating(ratings, 1).mean(), closeTo(INITIAL_MEAN, 1e-6));
        assertThat(rating(ratings, 2).mean(), closeTo(INITIAL_MEAN, 1e-6));
    }

    @Test
    void drawMovesRatingsTowardsEachOther() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, DEFEAT)),
                team(stats(2, 3, DEFEAT))
        ), Map.of(1, new PlayerRating(1800, 100), 2, new PlayerRating(1200, 100)));

        assertThat(rating(ratings, 1).mean(), lessThan(1800.0));
        assertThat(rating(ratings, 2).mean(), greaterThan(1200.0));
    }

    @Test
    void usesCurrentRatings() {
        Map<Integer, PlayerRating> ratings = ratingService.rate(List.of(
                team(stats(1, 2, VICTORY)),
                team(stats(2, 3, DEFEAT))
        ), Map.of(1, new PlayerRating(2000, 80)));

        PlayerRating winner = rating(ratings, 1);
        PlayerRating loser = rating(ratings, 2);
        assertThat(winner.mean(), greaterThan(2000.0));
        // Rating changes scale with each player's variance, so the established player moves less than the new one
        assertThat(winner.mean() - 2000, lessThan(INITIAL_MEAN - loser.mean()));
        assertThat(loser.deviation(), lessThan(INITIAL_DEVIATION));
    }

    @Test
    void bothTeamsVictoriousIsRejected() {
        List<GameRateDetails.Team> teams = List.of(
                team(stats(1, 2, VICTORY)),
                team(stats(2, 3, VICTORY))
        );

        assertThrows(IllegalArgumentException.class, () -> ratingService.rate(teams, Map.of()));
    }

    @Test
    void noTeamsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> ratingService.rate(List.of(), Map.of()));
    }

    @Test
    void singleTeamIsRejected() {
        List<GameRateDetails.Team> teams = List.of(
                team(stats(1, 2, VICTORY), stats(2, 2, DEFEAT))
        );

        assertThrows(IllegalArgumentException.class, () -> ratingService.rate(teams, Map.of()));
    }

    @Test
    void moreThanTwoTeamsAreRejected() {
        List<GameRateDetails.Team> teams = List.of(
                team(stats(1, 2, VICTORY)),
                team(stats(2, 3, DEFEAT)),
                team(stats(3, 4, DEFEAT))
        );

        assertThrows(IllegalArgumentException.class, () -> ratingService.rate(teams, Map.of()));
    }

    private static PlayerRating rating(Map<Integer, PlayerRating> ratings, int playerId) {
        PlayerRating rating = ratings.get(playerId);
        assertNotNull(rating, "No rating for player " + playerId);
        return rating;
    }

    private static GameRateDetails.Team team(GamePlayerStats... playerStats) {
        return new GameRateDetails.Team(List.of(playerStats));
    }

    private static GamePlayerStats stats(int playerId, int teamIndex, GameOutcome outcome) {
        return gamePlayerStats(1000 + playerId, playerId, teamIndex, outcome);
    }
}
