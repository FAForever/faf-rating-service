package com.faforever.server.integration;

import com.faforever.server.domain.GameValidity;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.json.JSONException;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.Customization;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.RegularExpressionValueMatcher;
import org.skyscreamer.jsonassert.comparator.CustomComparator;

import static com.faforever.server.domain.GameOutcome.DEFEAT;
import static com.faforever.server.domain.GameOutcome.VICTORY;

/// Pins the JSON the other services receive, as published through the broker. A failure here means another service
/// would see the change.
@QuarkusTest
@WithTestResource(FafDbMigrationResource.class)
class ServiceContractIntegrationTest extends IntegrationTestBase {

    // The new rating comes from TrueSkill; RatingHandlerIntegrationTest checks its values
    private static final RegularExpressionValueMatcher<Object> NUMBER =
            new RegularExpressionValueMatcher<>("\\d+(\\.\\d+)?");

    @Test
    void ratingUpdate() throws InterruptedException, JSONException {
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        String update = rabbit.lobbyMessages()
                              .next(RATING_UPDATE, received -> forPlayer(gameId, PLAYER_1_ID, GLOBAL)
                                      .test(json(received)))
                              .body();

        JSONAssert.assertEquals("""
                                {"game_id": %d, "player_id": %d, "rating_type": "global",
                                 "new_rating_mean": 0, "new_rating_deviation": 0,
                                 "old_rating_mean": 1500.0, "old_rating_deviation": 100.0,
                                 "outcome": "VICTORY"}
                                """.formatted(gameId, PLAYER_1_ID), update,
                                new CustomComparator(JSONCompareMode.NON_EXTENSIBLE,
                                                     new Customization("new_rating_mean", NUMBER),
                                                     new Customization("new_rating_deviation", NUMBER)));
    }
}
