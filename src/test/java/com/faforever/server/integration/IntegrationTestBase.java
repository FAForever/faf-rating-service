package com.faforever.server.integration;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.domain.GameValidity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/// Tagged `integration`, so `./gradlew test -PskipIntegrationTests` can leave the integration tests out.
@Tag(IntegrationTestBase.TAG)
abstract class IntegrationTestBase {

    static final String TAG = "integration";

    static final String GAME_RESULTS_CREATE = "success.gameResults.create";
    static final String RATING_UPDATE = "success.rating.update";

    // The fixed ids of db/integration-test-data.sql
    /// Rated 1500 ± 100 on the global leaderboard, and nowhere else.
    static final int PLAYER_1_ID = 100;
    /// Rated 1400 ± 100 on the global leaderboard, and nowhere else.
    static final int PLAYER_2_ID = 101;
    /// Not rated on any leaderboard.
    static final int NEWCOMER_ID = 102;
    /// Rated 1450 ± 100 on the global leaderboard, and nowhere else.
    static final int PLAYER_3_ID = 103;
    /// The game's team for players without a team: each of them plays for themselves.
    static final int FFA_TEAM = 1;
    // Inserted by the faf-db migrations
    static final int GLOBAL_LEADERBOARD_ID = 1;
    static final String GLOBAL = "global";
    /// Has no initializer.
    static final int LADDER_1V1_LEADERBOARD_ID = 2;
    static final String LADDER_1V1 = "ladder_1v1";
    /// Initialized from the global leaderboard.
    static final int TMM_2V2_LEADERBOARD_ID = 3;
    static final String TMM_2V2 = "tmm_2v2";

    // The teams of a two player game; team 1 is the game's "no team" (FFA)
    static final int TEAM_A = 2;
    static final int TEAM_B = 3;

    private static final AtomicInteger GAME_IDS = new AtomicInteger(1000);

    @Inject
    RabbitMQTestClient rabbit;

    @Inject
    JsonMapper jsonMapper;

    @Inject
    TestDatabase testDatabase;

    @BeforeEach
    void setUp() {
        testDatabase.loadTestData();
        rabbit.clear();
    }

    @AfterEach
    void tearDown() {
        testDatabase.cleanUp();
    }

    /// A game id no other test has used, so a late message can't be mistaken for one of this test's.
    static int newGameId() {
        return GAME_IDS.incrementAndGet();
    }

    static TestDatabase.GamePlayer player(int playerId, int team, GameOutcome result) {
        return new TestDatabase.GamePlayer(playerId, team, result);
    }

    /// Records a finished game and publishes its results, as faf-game-service does when a game ends.
    int finishGame(String leaderboard, GameValidity validity,
                   TestDatabase.GamePlayer... players) {
        int gameId = newGameId();
        testDatabase.insertGame(gameId, validity, players);
        publishGameResults(gameId, leaderboard);
        return gameId;
    }

    void publishGameResults(int gameId, String leaderboard) {
        rabbit.publishToLobby(GAME_RESULTS_CREATE, """
                {"game_id": %d, "rating_type": "%s"}
                """.formatted(gameId, leaderboard));
    }

    /// The next rating update for the game. The service rates one game at a time and sends a game's updates after
    /// saving them, so once one arrives, every game published before it has been handled.
    JsonNode nextRatingUpdate(int gameId) throws InterruptedException {
        return nextRatingUpdate(forGame(gameId));
    }

    /// The game's next `count` rating updates, in the order they were sent.
    List<JsonNode> ratingUpdates(int gameId, int count) throws InterruptedException {
        List<JsonNode> updates = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            updates.add(nextRatingUpdate(gameId));
        }
        return updates;
    }

    static JsonNode update(List<JsonNode> updates, int playerId, String leaderboard) {
        return updates.stream()
                      .filter(update -> update.path("player_id").asInt() == playerId &&
                                        update.path("rating_type").asString().equals(leaderboard))
                      .findFirst()
                      .orElseThrow(() -> new AssertionError(
                              "No %s update for player %d in %s".formatted(leaderboard, playerId, updates)));
    }

    JsonNode nextRatingUpdate(Predicate<JsonNode> filter) throws InterruptedException {
        return json(rabbit.lobbyMessages().next(RATING_UPDATE, received -> filter.test(json(received))));
    }

    static Predicate<JsonNode> forGame(int gameId) {
        return message -> message.path("game_id").asInt() == gameId;
    }

    static Predicate<JsonNode> forPlayer(int gameId, int playerId, String leaderboard) {
        return forGame(gameId).and(message -> message.path("player_id").asInt() == playerId &&
                                              message.path("rating_type").asString().equals(leaderboard));
    }

    JsonNode json(RabbitMQTestClient.Received received) {
        return jsonMapper.readTree(received.body());
    }
}
