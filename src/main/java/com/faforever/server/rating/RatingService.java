package com.faforever.server.rating;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.domain.GameValidity;
import com.faforever.server.domain.LeaderboardRatingEntity;
import com.faforever.server.domain.LeaderboardRatingJournalEntity;
import com.faforever.server.message.service.RatingUpdate;
import com.faforever.server.rating.RatingMetrics.GameResult;
import com.faforever.server.rating.RatingMetrics.GlobalAdjustment;
import com.faforever.server.rating.dto.GamePlayerStats;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.Leaderboard;
import com.faforever.server.rating.dto.PlayerRating;
import io.micrometer.core.annotation.Timed;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@ApplicationScoped
class RatingService {

    private static final Leaderboard GLOBAL_LEADERBOARD = new Leaderboard(1, "global", null);

    private static final double INITIALIZER_DEVIATION_INCREASE = 150;
    private static final double MAX_INITIALIZED_DEVIATION = 250;

    private final TwoTeamTrueSkillService twoTeamTrueSkillService;

    private final Emitter<RatingUpdate> ratingUpdateEmitter;

    private final RatingServiceRepository ratingServiceRepository;

    private final RatingMetrics ratingMetrics;

    private final double adjustmentMaxRating;

    public RatingService(TwoTeamTrueSkillService twoTeamTrueSkillService,
                         @Channel("rating-update") Emitter<RatingUpdate> ratingUpdateEmitter,
                         RatingServiceRepository ratingServiceRepository, RatingMetrics ratingMetrics,
                         @ConfigProperty(name = "faf.rating.adjustment-max-rating") double adjustmentMaxRating) {
        this.twoTeamTrueSkillService = twoTeamTrueSkillService;
        this.ratingUpdateEmitter = ratingUpdateEmitter;
        this.ratingServiceRepository = ratingServiceRepository;
        this.ratingMetrics = ratingMetrics;
        this.adjustmentMaxRating = adjustmentMaxRating;
    }

    @Timed(value = "faf.rating.rate", histogram = true)
    void rate(GameRateDetails gameRateDetails) {
        // This is done for backwards compatibility reasons. Technically the game service should fully own the validity
        // column, however since UNKNOWN_RESULT really indicates a rating problem the rating service owns it. Ideally
        // the rating validity is moved out of the game validity
        if (!hasKnownResult(gameRateDetails.teams())) {
            LOG.warn("Game {} has no known result, marking it {}: {}", gameRateDetails.gameId(),
                     GameValidity.UNKNOWN_RESULT,
                     gameRateDetails.teams().stream().map(GameRateDetails.Team::outcome).toList());
            ratingServiceRepository.updateGameValidity(gameRateDetails.gameId(), GameValidity.UNKNOWN_RESULT);
            ratingMetrics.gameResult(gameRateDetails.leaderboard(), GameResult.UNKNOWN);
            return;
        }

        Set<Integer> playerIds = playerIds(gameRateDetails.teams());
        RatingChanges changes = calculate(gameRateDetails, ratingServiceRepository.loadLeaderboardRatings(playerIds));
        ratingServiceRepository.saveNewLeaderboardRatings(changes.ratings, changes.journalEntries);
        changes.updates.forEach(ratingUpdateEmitter::send);

        Leaderboard leaderboard = gameRateDetails.leaderboard();
        boolean draw = gameRateDetails.teams().stream().noneMatch(team -> team.outcome() == GameOutcome.VICTORY);
        ratingMetrics.gameResult(leaderboard, draw ? GameResult.DRAW : GameResult.DECIDED);
        LOG.info("Rated {} game ({}): {} {} ratings, {} global ratings adjusted", leaderboard.technicalName(),
                 draw ? "draw" : "decided", playerIds.size(), leaderboard.technicalName(),
                 changes.ratings.size() - playerIds.size());
    }

    private RatingChanges calculate(GameRateDetails gameRateDetails, List<LeaderboardRatingEntity> existingRatings) {
        Leaderboard leaderboard = gameRateDetails.leaderboard();
        List<GameRateDetails.Team> teams = gameRateDetails.teams();
        List<RatedPlayer> players = ratedPlayers(teams);
        Set<Integer> playerIds = playerIds(teams);
        Map<RatingKey, LeaderboardRatingEntity> ratingEntities = existingRatings.stream()
                                                                                .collect(Collectors.toMap(RatingKey::of,
                                                                                                          Function.identity()));

        Map<Integer, PlayerRating> currentRatings = currentRatings(playerIds, ratingEntities, leaderboard);
        Map<Integer, PlayerRating> newRatings = twoTeamTrueSkillService.rate(teams, currentRatings);

        RatingChanges changes = new RatingChanges(gameRateDetails.gameId());
        for (RatedPlayer player : players) {
            int playerId = player.stats().playerId();
            applyRating(changes, ratingEntities, leaderboard, player, requireRating(currentRatings, playerId),
                        requireRating(newRatings, playerId));
        }

        if (leaderboard.id() != GLOBAL_LEADERBOARD.id()) {
            Map<Integer, PlayerRating> currentGlobalRatings = currentRatings(playerIds, ratingEntities,
                                                                             GLOBAL_LEADERBOARD);
            for (RatedPlayer player : players) {
                int playerId = player.stats().playerId();
                PlayerRating currentGlobalRating = requireRating(currentGlobalRatings, playerId);
                adjustedGlobalRating(teams, leaderboard, playerId, currentRatings, currentGlobalRating)
                        .ifPresent(adjustedRating -> applyRating(changes, ratingEntities, GLOBAL_LEADERBOARD, player,
                                                                 currentGlobalRating, adjustedRating));
            }
        }
        return changes;
    }

    static boolean hasKnownResult(List<GameRateDetails.Team> teams) {
        Map<GameOutcome, Long> teamsByOutcome = teams.stream()
                                                     .collect(Collectors.groupingBy(GameRateDetails.Team::outcome,
                                                                                    Collectors.counting()));
        long victoriousTeams = teamsByOutcome.getOrDefault(GameOutcome.VICTORY, 0L);
        if (teamsByOutcome.containsKey(GameOutcome.UNKNOWN) && victoriousTeams != 1) {
            return false;
        }
        if (victoriousTeams > 1) {
            return false;
        }
        return !teamsByOutcome.containsKey(GameOutcome.DRAW) || teamsByOutcome.size() == 1;
    }

    private void applyRating(RatingChanges changes, Map<RatingKey, LeaderboardRatingEntity> ratingEntities,
                             Leaderboard leaderboard, RatedPlayer player, PlayerRating startingRating,
                             PlayerRating newRating) {
        int playerId = player.stats().playerId();
        LeaderboardRatingEntity ratingEntity = ratingEntities.get(new RatingKey(playerId, leaderboard.id()));
        if (ratingEntity == null) {
            ratingEntity = new LeaderboardRatingEntity(playerId, leaderboard.id(), startingRating.mean(),
                                                       startingRating.deviation());
            ratingMetrics.ratingCreated(leaderboard);
        }

        GameOutcome outcome = player.outcome();
        LeaderboardRatingJournalEntity journalEntry = ratingEntity.updateRating(player.stats().id(), newRating,
                                                                                outcome == GameOutcome.VICTORY);
        LOG.debug("Player {} ({}) {} rating: {} -> {}", playerId, outcome, leaderboard.technicalName(), startingRating,
                  newRating);
        ratingMetrics.ratingChanged(leaderboard, outcome, journalEntry.getBeforeMean(), journalEntry.getAfterMean());
        changes.ratings.add(ratingEntity);
        changes.journalEntries.add(journalEntry);
        changes.updates.add(new RatingUpdate(changes.gameId, playerId, leaderboard.technicalName(),
                                             journalEntry.getAfterMean(), journalEntry.getAfterDeviation(),
                                             journalEntry.getBeforeMean(), journalEntry.getBeforeDeviation(),
                                             outcome));
    }

    private Optional<PlayerRating> adjustedGlobalRating(List<GameRateDetails.Team> teams, Leaderboard leaderboard,
                                                        int playerId, Map<Integer, PlayerRating> currentRatings,
                                                        PlayerRating currentGlobalRating) {
        PlayerRating currentRating = requireRating(currentRatings, playerId);
        if (currentRating.displayedRating() < currentGlobalRating.displayedRating()) {
            LOG.debug("Not adjusting player {} global rating, their {} rating {} displays below their global rating {}",
                      playerId, leaderboard.technicalName(), currentRating, currentGlobalRating);
            ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.BELOW_GLOBAL);
            return Optional.empty();
        }

        Map<Integer, PlayerRating> ratingsWithGlobal = new HashMap<>(currentRatings);
        ratingsWithGlobal.put(playerId, currentGlobalRating);
        PlayerRating adjustedRating = requireRating(twoTeamTrueSkillService.rate(teams, ratingsWithGlobal), playerId);

        if (currentGlobalRating.displayedRating() >= adjustedRating.displayedRating()) {
            LOG.debug("Not adjusting player {} global rating, it wouldn't go up: {} -> {}", playerId,
                      currentGlobalRating, adjustedRating);
            ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.NOT_HIGHER);
            return Optional.empty();
        }
        if (adjustedRating.displayedRating() > adjustmentMaxRating) {
            LOG.debug("Not adjusting player {} global rating, it would display above {}: {} -> {}", playerId,
                      adjustmentMaxRating, currentGlobalRating, adjustedRating);
            ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.ABOVE_MAXIMUM);
            return Optional.empty();
        }
        ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.APPLIED);
        return Optional.of(adjustedRating);
    }

    private Map<Integer, PlayerRating> currentRatings(Set<Integer> playerIds,
                                                      Map<RatingKey, LeaderboardRatingEntity> ratingEntities,
                                                      Leaderboard leaderboard) {
        List<Leaderboard> initializerChain = new ArrayList<>();
        for (Leaderboard current = leaderboard; current != null; current = current.initializer()) {
            initializerChain.add(current);
        }
        return playerIds.stream()
                        .collect(Collectors.toMap(Function.identity(),
                                                  playerId -> currentRating(playerId, ratingEntities,
                                                                            initializerChain)));
    }

    private PlayerRating currentRating(int playerId, Map<RatingKey, LeaderboardRatingEntity> ratingEntities,
                                       List<Leaderboard> initializerChain) {
        Leaderboard leaderboard = initializerChain.getFirst();
        for (Leaderboard source : initializerChain) {
            LeaderboardRatingEntity ratingEntity = ratingEntities.get(new RatingKey(playerId, source.id()));
            if (ratingEntity == null) {
                continue;
            }
            PlayerRating rating = new PlayerRating(ratingEntity.getMean(), ratingEntity.getDeviation());
            if (source.id() == leaderboard.id()) {
                return rating;
            }
            LOG.debug("Player {} has no {} rating, starting from their {} rating", playerId,
                      leaderboard.technicalName(), source.technicalName());
            return initializedFrom(rating);
        }
        LOG.debug("Player {} has no {} rating, starting from the initial rating", playerId,
                  leaderboard.technicalName());
        return twoTeamTrueSkillService.initialRating();
    }

    /// A rating taken from an initializer leaderboard, with its deviation raised by
    /// [#INITIALIZER_DEVIATION_INCREASE] up to [#MAX_INITIALIZED_DEVIATION]. A deviation already above the maximum is
    /// left alone.
    private static PlayerRating initializedFrom(PlayerRating rating) {
        if (rating.deviation() > MAX_INITIALIZED_DEVIATION) {
            return rating;
        }
        return new PlayerRating(rating.mean(),
                                Math.min(rating.deviation() + INITIALIZER_DEVIATION_INCREASE,
                                         MAX_INITIALIZED_DEVIATION));
    }

    private static List<RatedPlayer> ratedPlayers(List<GameRateDetails.Team> teams) {
        GameRateDetails.@Nullable Team winningTeam = teams.stream()
                                                          .filter(team -> team.outcome() == GameOutcome.VICTORY)
                                                          .findFirst()
                                                          .orElse(null);
        return teams.stream().flatMap(team -> {
            GameOutcome outcome = winningTeam == null ? GameOutcome.DRAW :
                                  winningTeam == team ? GameOutcome.VICTORY : GameOutcome.DEFEAT;
            return team.playerStats().stream().map(stats -> new RatedPlayer(stats, outcome));
        }).toList();
    }

    private static Set<Integer> playerIds(List<GameRateDetails.Team> teams) {
        return teams.stream()
                    .flatMap(team -> team.playerStats().stream())
                    .map(GamePlayerStats::playerId)
                    .collect(Collectors.toSet());
    }

    private static PlayerRating requireRating(Map<Integer, PlayerRating> ratings, int playerId) {
        PlayerRating rating = ratings.get(playerId);
        if (rating == null) {
            throw new IllegalStateException("No rating for player %d".formatted(playerId));
        }
        return rating;
    }

    private record RatedPlayer(GamePlayerStats stats, GameOutcome outcome) {}

    private record RatingKey(int playerId, int leaderboardId) {
        static RatingKey of(LeaderboardRatingEntity ratingEntity) {
            return new RatingKey(ratingEntity.getPlayerId(), ratingEntity.getLeaderboardId());
        }
    }

    private static final class RatingChanges {

        private final int gameId;
        final List<LeaderboardRatingEntity> ratings = new ArrayList<>();
        final List<LeaderboardRatingJournalEntity> journalEntries = new ArrayList<>();
        final List<RatingUpdate> updates = new ArrayList<>();

        private RatingChanges(int gameId) {
            this.gameId = gameId;
        }
    }
}
