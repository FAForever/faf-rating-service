package com.faforever.server.integration;

import com.faforever.server.domain.GameValidity;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static com.faforever.server.domain.GameOutcome.DEFEAT;
import static com.faforever.server.domain.GameOutcome.VICTORY;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/// Checks the exchanges, routing keys and message properties the application consumes and publishes with.
@QuarkusTest
@WithTestResource(FafDbMigrationResource.class)
class MessageRoutingIntegrationTest extends IntegrationTestBase {

    @Test
    void ratingUpdatesArePublishedPersistentlyToTheLobbyExchange() throws InterruptedException {
        int gameId = finishGame(GLOBAL, GameValidity.VALID,
                                player(PLAYER_1_ID, TEAM_A, VICTORY), player(PLAYER_2_ID, TEAM_B, DEFEAT));

        RabbitMQTestClient.Received update = rabbit.lobbyMessages()
                                                   .next(RATING_UPDATE,
                                                         received -> forGame(gameId).test(json(received)));

        assertThat(update.routingKey(), is(RATING_UPDATE));
        assertThat(update.contentType(), is("application/json"));
        assertThat(update.deliveryMode(), is(2));
    }
}
