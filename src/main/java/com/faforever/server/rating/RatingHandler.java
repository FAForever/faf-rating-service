package com.faforever.server.rating;

import com.faforever.server.message.service.GameResultsCreate;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.Leaderboard;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.reactive.messaging.Incoming;

import java.util.List;

@Slf4j
@ApplicationScoped
@RequiredArgsConstructor
class RatingHandler {

    private final RatingHandlerRepository ratingHandlerRepository;
    private final RatingService ratingService;

    @Incoming("game-results-create")
    @Blocking
    void onRateRequest(GameResultsCreate message) {
        int gameId = message.gameId();
        if (!ratingHandlerRepository.isGameValid(gameId)) {
            LOG.warn("Invalid game sent in message to be rated");
            return;
        }

        Leaderboard leaderboard = ratingHandlerRepository.findLeaderboard(message.leaderboardTechnicalName())
                                                         .orElseThrow(() -> new IllegalArgumentException(
                                                                 "No leaderboard with name %s".formatted(
                                                                         message.leaderboardTechnicalName())));

        List<GameRateDetails.Team> teams = ratingHandlerRepository.loadTeamDetails(gameId);
        ratingService.rate(new GameRateDetails(gameId, leaderboard, teams));
    }


}
