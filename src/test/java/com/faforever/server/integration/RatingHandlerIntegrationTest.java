package com.faforever.server.integration;

import com.faforever.server.domain.GameValidity;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;

import static com.faforever.server.domain.GameOutcome.DEFEAT;
import static com.faforever.server.domain.GameOutcome.UNKNOWN;
import static com.faforever.server.domain.GameOutcome.VICTORY;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;

@QuarkusTest
@WithTestResource(FafDbMigrationResource.class)
class RatingHandlerIntegrationTest extends IntegrationTestBase {

    // The database stores ratings as FLOAT, the messages carry doubles
    private static final double FLOAT_PRECISION = 0.01;

    @Test
    void gameIsRatedOnItsLeaderboard() throws InterruptedException {
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        List<JsonNode> updates = ratingUpdates(gameId, 2);

        JsonNode winner = update(updates, PLAYER_1_ID, GLOBAL);
        assertThat(winner.path("outcome").asString(), is("VICTORY"));
        assertThat(winner.path("old_rating_mean").asDouble(), is(1500.0));
        assertThat(winner.path("old_rating_deviation").asDouble(), is(100.0));
        assertThat(winner.path("new_rating_mean").asDouble(), greaterThan(1500.0));
        JsonNode loser = update(updates, PLAYER_2_ID, GLOBAL);
        assertThat(loser.path("outcome").asString(), is("DEFEAT"));
        assertThat(loser.path("new_rating_mean").asDouble(), lessThan(1400.0));

        TestDatabase.Rating winnerRating = testDatabase.rating(PLAYER_1_ID, GLOBAL_LEADERBOARD_ID).orElseThrow();
        assertThat(winnerRating.mean(), closeTo(winner.path("new_rating_mean").asDouble(), FLOAT_PRECISION));
        assertThat(winnerRating.deviation(),
                   closeTo(winner.path("new_rating_deviation").asDouble(), FLOAT_PRECISION));
        assertThat(winnerRating.totalGames(), is(1));
        assertThat(winnerRating.wonGames(), is(1));
        TestDatabase.Rating loserRating = testDatabase.rating(PLAYER_2_ID, GLOBAL_LEADERBOARD_ID).orElseThrow();
        assertThat(loserRating.totalGames(), is(1));
        assertThat(loserRating.wonGames(), is(0));

        List<TestDatabase.JournalEntry> journal = testDatabase.journal(gameId);
        assertThat(journal.stream().map(TestDatabase.JournalEntry::playerId).toList(),
                   containsInAnyOrder(PLAYER_1_ID, PLAYER_2_ID));
        TestDatabase.JournalEntry winnerEntry = journal.stream()
                                                       .filter(entry -> entry.playerId() == PLAYER_1_ID)
                                                       .findFirst()
                                                       .orElseThrow();
        assertThat(winnerEntry.leaderboardId(), is(GLOBAL_LEADERBOARD_ID));
        assertThat(winnerEntry.beforeMean(), is(1500.0));
        assertThat(winnerEntry.beforeDeviation(), is(100.0));
        assertThat(winnerEntry.afterMean(), closeTo(winnerRating.mean(), FLOAT_PRECISION));
    }

    @Test
    void ffaPlayersEachPlayForThemselves() throws InterruptedException {
        // Grouped together, the two players would be a single team, which can't be rated
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(PLAYER_1_ID, FFA_TEAM, VICTORY), player(PLAYER_2_ID, FFA_TEAM, DEFEAT));

        List<JsonNode> updates = ratingUpdates(gameId, 2);

        JsonNode winner = update(updates, PLAYER_1_ID, GLOBAL);
        assertThat(winner.path("outcome").asString(), is("VICTORY"));
        assertThat(winner.path("new_rating_mean").asDouble(), greaterThan(1500.0));
        JsonNode loser = update(updates, PLAYER_2_ID, GLOBAL);
        assertThat(loser.path("outcome").asString(), is("DEFEAT"));
        assertThat(loser.path("new_rating_mean").asDouble(), lessThan(1400.0));
        assertThat(testDatabase.rating(PLAYER_1_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().wonGames(), is(1));
        assertThat(testDatabase.rating(PLAYER_2_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().wonGames(), is(0));
    }

    @Test
    void teamsOfSeveralPlayersAreRatedTogether() throws InterruptedException {
        // Player 2 lost their own army, but their team won
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_A, DEFEAT),
                                player(NEWCOMER_ID, TEAM_B, DEFEAT), player(PLAYER_3_ID, TEAM_B, DEFEAT));

        List<JsonNode> updates = ratingUpdates(gameId, 4);

        for (int winnerId : List.of(PLAYER_1_ID, PLAYER_2_ID)) {
            JsonNode winner = update(updates, winnerId, GLOBAL);
            assertThat(winner.path("outcome").asString(), is("VICTORY"));
            assertThat(winner.path("new_rating_mean").asDouble(),
                       greaterThan(winner.path("old_rating_mean").asDouble()));
            TestDatabase.Rating rating = testDatabase.rating(winnerId, GLOBAL_LEADERBOARD_ID).orElseThrow();
            assertThat(rating.totalGames(), is(1));
            assertThat(rating.wonGames(), is(1));
        }
        for (int loserId : List.of(NEWCOMER_ID, PLAYER_3_ID)) {
            JsonNode loser = update(updates, loserId, GLOBAL);
            assertThat(loser.path("outcome").asString(), is("DEFEAT"));
            assertThat(loser.path("new_rating_mean").asDouble(),
                       lessThan(loser.path("old_rating_mean").asDouble()));
            TestDatabase.Rating rating = testDatabase.rating(loserId, GLOBAL_LEADERBOARD_ID).orElseThrow();
            assertThat(rating.totalGames(), is(1));
            assertThat(rating.wonGames(), is(0));
        }
        // Rating changes scale with each player's variance, so the newcomer moves furthest
        double newcomerChange = 1500 - update(updates, NEWCOMER_ID, GLOBAL).path("new_rating_mean").asDouble();
        double player3Change = 1450 - update(updates, PLAYER_3_ID, GLOBAL).path("new_rating_mean").asDouble();
        assertThat(newcomerChange, greaterThan(player3Change));
        assertThat(testDatabase.journal(gameId).stream().map(TestDatabase.JournalEntry::playerId).toList(),
                   containsInAnyOrder(PLAYER_1_ID, PLAYER_2_ID, NEWCOMER_ID, PLAYER_3_ID));
    }

    @Test
    void playerWithoutRatingStartsFromTheInitialRating() throws InterruptedException {
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(NEWCOMER_ID, TEAM_A, VICTORY), player(PLAYER_1_ID, TEAM_B, DEFEAT));

        JsonNode update = nextRatingUpdate(forPlayer(gameId, NEWCOMER_ID, GLOBAL));

        assertThat(update.path("old_rating_mean").asDouble(), is(1500.0));
        assertThat(update.path("old_rating_deviation").asDouble(), is(500.0));
        TestDatabase.Rating rating = testDatabase.rating(NEWCOMER_ID, GLOBAL_LEADERBOARD_ID).orElseThrow();
        assertThat(rating.totalGames(), is(1));
        assertThat(rating.wonGames(), is(1));
    }

    @Test
    void initializerRatingSeedsNewLeaderboardRating() throws InterruptedException {
        int gameId = finishGame(TMM_2V2, GameValidity.VALID,
                                player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        List<JsonNode> updates = ratingUpdates(gameId, 2);

        // The global ratings, with the deviation raised by 150 up to 250
        JsonNode player1 = update(updates, PLAYER_1_ID, TMM_2V2);
        assertThat(player1.path("old_rating_mean").asDouble(), is(1500.0));
        assertThat(player1.path("old_rating_deviation").asDouble(), is(250.0));
        JsonNode player2 = update(updates, PLAYER_2_ID, TMM_2V2);
        assertThat(player2.path("old_rating_mean").asDouble(), is(1400.0));
        assertThat(player2.path("old_rating_deviation").asDouble(), is(250.0));
        assertThat(testDatabase.rating(PLAYER_1_ID, TMM_2V2_LEADERBOARD_ID).orElseThrow().totalGames(), is(1));
        // Both tmm_2v2 ratings display below the global ones, so the global ratings aren't adjusted
        assertThat(testDatabase.rating(PLAYER_1_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().totalGames(), is(0));
        assertThat(testDatabase.rating(PLAYER_2_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().totalGames(), is(0));
    }

    @Test
    void globalRatingIsAdjustedAfterLeaderboardGame() throws InterruptedException {
        int gameId = finishGame(LADDER_1V1, GameValidity.VALID,
                                player(NEWCOMER_ID, TEAM_A, VICTORY), player(PLAYER_1_ID, TEAM_B, DEFEAT));

        List<JsonNode> updates = ratingUpdates(gameId, 3);

        // Both start ladder_1v1 at the initial rating. The newcomer's global rating is the initial rating too, so it
        // goes up with the win. Player 1's ladder rating displays below their global rating, so theirs isn't adjusted
        assertThat(updates.stream()
                          .map(update -> update.path("rating_type").asString() + ":" + update.path("player_id")
                                                                                             .asInt())
                          .toList(),
                   contains(LADDER_1V1 + ":" + NEWCOMER_ID, LADDER_1V1 + ":" + PLAYER_1_ID,
                            GLOBAL + ":" + NEWCOMER_ID));
        JsonNode globalUpdate = update(updates, NEWCOMER_ID, GLOBAL);
        assertThat(globalUpdate.path("outcome").asString(), is("VICTORY"));
        assertThat(globalUpdate.path("old_rating_mean").asDouble(), is(1500.0));
        assertThat(globalUpdate.path("old_rating_deviation").asDouble(), is(500.0));

        TestDatabase.Rating newcomerGlobal = testDatabase.rating(NEWCOMER_ID, GLOBAL_LEADERBOARD_ID).orElseThrow();
        assertThat(newcomerGlobal.mean(), closeTo(globalUpdate.path("new_rating_mean").asDouble(), FLOAT_PRECISION));
        assertThat(newcomerGlobal.totalGames(), is(1));
        assertThat(testDatabase.rating(PLAYER_1_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().totalGames(), is(0));
        assertThat(testDatabase.journal(gameId).stream().map(TestDatabase.JournalEntry::leaderboardId).toList(),
                   containsInAnyOrder(LADDER_1V1_LEADERBOARD_ID, LADDER_1V1_LEADERBOARD_ID, GLOBAL_LEADERBOARD_ID));
    }

    @Test
    void everyPlayerDefeatedIsADraw() throws InterruptedException {
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(PLAYER_1_ID, TEAM_A, DEFEAT), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        List<JsonNode> updates = ratingUpdates(gameId, 2);

        assertThat(updates.stream().map(update -> update.path("outcome").asString()).toList(),
                   everyItem(is("DRAW")));
        assertThat(testDatabase.rating(PLAYER_1_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().wonGames(), is(0));
        // A draw against a lower rated player costs rating
        assertThat(update(updates, PLAYER_1_ID, GLOBAL).path("new_rating_mean").asDouble(), lessThan(1500.0));
    }

    @Test
    void invalidGameIsNotRated() throws InterruptedException {
        int invalidGameId = finishGame(GLOBAL, GameValidity.TOO_SHORT,
                                       player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));
        int validGameId = finishGame(GLOBAL, GameValidity.VALID,
                                     player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        // Games are rated in order, so an update for the invalid game would arrive first
        JsonNode first = json(rabbit.lobbyMessages().next(RATING_UPDATE));

        assertThat(first.path("game_id").asInt(), is(validGameId));
        assertThat(testDatabase.journal(invalidGameId), is(List.of()));
        assertThat(testDatabase.validity(invalidGameId), is(GameValidity.TOO_SHORT.getValue()));
    }

    @Test
    void gameWithoutKnownResultIsMarkedAndNotRated() throws InterruptedException {
        int unknownGameId = finishGame(GLOBAL, GameValidity.VALID,
                                       player(PLAYER_1_ID, TEAM_A, DEFEAT), player(PLAYER_2_ID, TEAM_B, UNKNOWN));
        int validGameId = finishGame(GLOBAL, GameValidity.VALID,
                                     player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        JsonNode first = json(rabbit.lobbyMessages().next(RATING_UPDATE));

        assertThat(first.path("game_id").asInt(), is(validGameId));
        assertThat(testDatabase.validity(unknownGameId), is(GameValidity.UNKNOWN_RESULT.getValue()));
        assertThat(testDatabase.journal(unknownGameId), is(List.of()));
        assertThat(testDatabase.rating(PLAYER_1_ID, GLOBAL_LEADERBOARD_ID).orElseThrow().totalGames(), is(1));
    }
}
