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
import io.quarkus.test.InjectMock;
import io.quarkus.test.component.QuarkusComponentTest;
import io.quarkus.test.component.SkipInject;
import io.quarkus.test.component.TestConfigProperty;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.faforever.server.domain.GameOutcome.DEFEAT;
import static com.faforever.server.domain.GameOutcome.DRAW;
import static com.faforever.server.domain.GameOutcome.VICTORY;
import static com.faforever.server.testutil.DtoCreator.gamePlayerStats;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentCaptor.captor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@QuarkusComponentTest
@TestConfigProperty(key = "faf.rating.adjustment-max-rating", value = "1400")
class RatingServiceTest {

    private static final int GAME_ID = 42;
    private static final PlayerRating INITIAL_RATING = new PlayerRating(1500, 500);

    private static final Leaderboard GLOBAL = new Leaderboard(1, "global", null);
    private static final Leaderboard LADDER = new Leaderboard(2, "ladder_1v1", GLOBAL);

    @Inject
    RatingService ratingService;

    @InjectMock
    TwoTeamTrueSkillService trueSkillService;

    @InjectMock
    RatingServiceRepository repository;

    // No @Channel: component tests run without the messaging extension, which registers it as a qualifier
    @InjectMock
    Emitter<RatingUpdate> emitter;

    @InjectMock
    RatingMetrics ratingMetrics;

    @BeforeEach
    void setUp() {
        when(trueSkillService.initialRating()).thenReturn(INITIAL_RATING);
    }

    @Test
    void updatesExistingRatings() {
        LeaderboardRatingEntity winnerRating = new LeaderboardRatingEntity(1, GLOBAL.id(), 1500, 200);
        LeaderboardRatingEntity loserRating = new LeaderboardRatingEntity(2, GLOBAL.id(), 1500, 200);
        givenRatings(winnerRating, loserRating);
        GameRateDetails game = oneVsOne(GLOBAL, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 200), 2, new PlayerRating(1500, 200)),
                        Map.of(1, new PlayerRating(1600, 180), 2, new PlayerRating(1400, 180)));

        ratingService.rate(game);

        Saved saved = saved();
        assertThat(saved.ratings(), containsInAnyOrder(winnerRating, loserRating));
        assertRating(winnerRating, 1600, 180, 1, 1);
        assertRating(loserRating, 1400, 180, 1, 0);
        assertJournal(saved.journal(1, GLOBAL), 1500, 200, 1600, 180);
        assertJournal(saved.journal(2, GLOBAL), 1500, 200, 1400, 180);

        List<RatingUpdate> updates = sentUpdates(2);
        assertThat(update(updates, 1, GLOBAL),
                   equalTo(new RatingUpdate(GAME_ID, 1, GLOBAL.technicalName(), 1600, 180, 1500, 200, VICTORY)));
        assertThat(update(updates, 2, GLOBAL),
                   equalTo(new RatingUpdate(GAME_ID, 2, GLOBAL.technicalName(), 1400, 180, 1500, 200, DEFEAT)));

        verify(ratingMetrics).gameResult(GLOBAL, GameResult.DECIDED);
        verify(ratingMetrics).ratingChanged(GLOBAL, VICTORY, 1500, 1600);
        verify(ratingMetrics).ratingChanged(GLOBAL, DEFEAT, 1500, 1400);
        verify(ratingMetrics, never()).ratingCreated(any());
    }

    @Test
    void playerWithoutRatingStartsFromInitialRating() {
        givenRatings(new LeaderboardRatingEntity(2, GLOBAL.id(), 1500, 200));
        GameRateDetails game = oneVsOne(GLOBAL, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, INITIAL_RATING, 2, new PlayerRating(1500, 200)),
                        Map.of(1, new PlayerRating(1700, 400), 2, new PlayerRating(1450, 190)));

        ratingService.rate(game);

        Saved saved = saved();
        assertRating(saved.rating(1, GLOBAL), 1700, 400, 1, 1);
        assertJournal(saved.journal(1, GLOBAL), 1500, 500, 1700, 400);
        verify(ratingMetrics).ratingCreated(GLOBAL);
    }

    @Test
    void initializerRatingSeedsNewLeaderboardRating() {
        givenRatings(
                new LeaderboardRatingEntity(1, GLOBAL.id(), 1800, 50),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1400, 200)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        // The initializer's deviation grows by 150, up to 250
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1800, 200), 2, new PlayerRating(1400, 250)),
                        Map.of(1, new PlayerRating(1850, 190), 2, new PlayerRating(1350, 240)));

        ratingService.rate(game);

        Saved saved = saved();
        assertRating(saved.rating(1, LADDER), 1850, 190, 1, 1);
        assertJournal(saved.journal(1, LADDER), 1800, 200, 1850, 190);
        assertRating(saved.rating(2, LADDER), 1350, 240, 1, 0);
        assertJournal(saved.journal(2, LADDER), 1400, 250, 1350, 240);
    }

    @Test
    void leaderboardRatingIsPreferredOverInitializer() {
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1600, 120),
                new LeaderboardRatingEntity(1, GLOBAL.id(), 1800, 50),
                new LeaderboardRatingEntity(2, LADDER.id(), 1400, 130),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1900, 50)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1600, 120), 2, new PlayerRating(1400, 130)),
                        Map.of(1, new PlayerRating(1650, 110), 2, new PlayerRating(1350, 120)));

        ratingService.rate(game);

        assertJournal(saved().journal(1, LADDER), 1600, 120, 1650, 110);
    }

    @Test
    void drawCountsAsNoWin() {
        LeaderboardRatingEntity rating1 = new LeaderboardRatingEntity(1, GLOBAL.id(), 1500, 200);
        LeaderboardRatingEntity rating2 = new LeaderboardRatingEntity(2, GLOBAL.id(), 1500, 200);
        givenRatings(rating1, rating2);
        GameRateDetails game = oneVsOne(GLOBAL, DEFEAT, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 200), 2, new PlayerRating(1500, 200)),
                        Map.of(1, new PlayerRating(1500, 190), 2, new PlayerRating(1500, 190)));

        ratingService.rate(game);

        assertRating(rating1, 1500, 190, 1, 0);
        assertRating(rating2, 1500, 190, 1, 0);
        assertThat(sentUpdates(2).stream().map(RatingUpdate::outcome).toList(), everyItem(equalTo(DRAW)));
        verify(ratingMetrics).gameResult(GLOBAL, GameResult.DRAW);
    }

    @Test
    void globalAdjustmentSendsResolvedOutcome() {
        LeaderboardRatingEntity player1Global = new LeaderboardRatingEntity(1, GLOBAL.id(), 1000, 100);
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1500, 100),
                player1Global,
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1550, 100)
        );
        // Every player lost, so it's a draw although each team's own outcome is DEFEAT
        GameRateDetails game = oneVsOne(LADDER, DEFEAT, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1500, 95), 2, new PlayerRating(1500, 95)));
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1000, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1050, 95), 2, new PlayerRating(1450, 95)));

        ratingService.rate(game);

        assertRating(player1Global, 1050, 95, 1, 0);
        List<RatingUpdate> updates = sentUpdates(3);
        assertThat(update(updates, 1, GLOBAL),
                   equalTo(new RatingUpdate(GAME_ID, 1, GLOBAL.technicalName(), 1050, 95, 1000, 100, DRAW)));
        assertThat(updates.stream().map(RatingUpdate::outcome).toList(), everyItem(equalTo(DRAW)));
    }

    @Test
    void globalLeaderboardIsNotAdjusted() {
        givenRatings(
                new LeaderboardRatingEntity(1, GLOBAL.id(), 1500, 200),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1500, 200)
        );
        GameRateDetails game = oneVsOne(GLOBAL, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 200), 2, new PlayerRating(1500, 200)),
                        Map.of(1, new PlayerRating(1600, 180), 2, new PlayerRating(1400, 180)));

        ratingService.rate(game);

        verify(trueSkillService, times(1)).rate(any(), anyMap());
        assertThat(saved().ratings(), hasSize(2));
    }

    @Test
    void globalRatingIsAdjustedUpwards() {
        LeaderboardRatingEntity winnerGlobal = new LeaderboardRatingEntity(1, GLOBAL.id(), 1000, 100);
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1500, 100),
                winnerGlobal,
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100),
                // Displayed 1250, above the ladder's 1200, so player 2 isn't adjusted
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1550, 100)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1550, 95), 2, new PlayerRating(1450, 95)));
        // Player 1's game rated again with their global rating in place of their ladder rating
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1000, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1100, 95), 2, new PlayerRating(1480, 98)));

        ratingService.rate(game);

        verify(trueSkillService, times(2)).rate(any(), anyMap());
        Saved saved = saved();
        assertThat(saved.ratings(), hasSize(3));
        assertRating(winnerGlobal, 1100, 95, 1, 1);
        assertJournal(saved.journal(1, GLOBAL), 1000, 100, 1100, 95);
        assertThat(saved.journal(1, GLOBAL).getGamePlayerStatsId(), equalTo(statsId(1)));

        List<RatingUpdate> updates = sentUpdates(3);
        assertThat(update(updates, 1, GLOBAL),
                   equalTo(new RatingUpdate(GAME_ID, 1, GLOBAL.technicalName(), 1100, 95, 1000, 100, VICTORY)));
        verify(ratingMetrics).globalAdjustment(LADDER, GlobalAdjustment.APPLIED);
        verify(ratingMetrics).globalAdjustment(LADDER, GlobalAdjustment.BELOW_GLOBAL);
        verify(ratingMetrics).ratingChanged(GLOBAL, VICTORY, 1000, 1100);
    }

    @Test
    void globalRatingIsAdjustedUpToMaxRating() {
        LeaderboardRatingEntity winnerGlobal = new LeaderboardRatingEntity(1, GLOBAL.id(), 1500, 100);
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1800, 100),
                winnerGlobal,
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1550, 100)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1800, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1820, 95), 2, new PlayerRating(1480, 95)));
        // Displayed 1400, the maximum
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1670, 90), 2, new PlayerRating(1450, 95)));

        ratingService.rate(game);

        assertRating(winnerGlobal, 1670, 90, 1, 1);
    }

    @Test
    void globalRatingIsNotAdjustedWhenLeaderboardRatingIsBelowIt() {
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(1, GLOBAL.id(), 1600, 100),
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1600, 100)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1550, 95), 2, new PlayerRating(1450, 95)));

        ratingService.rate(game);

        verify(trueSkillService, times(1)).rate(any(), anyMap());
        assertThat(saved().ratings().stream().map(LeaderboardRatingEntity::getLeaderboardId).toList(),
                   contains(LADDER.id(), LADDER.id()));
        assertThat(sentUpdates(2).stream().map(RatingUpdate::leaderboardTechnicalName).toList(),
                   everyItem(equalTo(LADDER.technicalName())));
        verify(ratingMetrics, times(2)).globalAdjustment(LADDER, GlobalAdjustment.BELOW_GLOBAL);
    }

    @Test
    void globalRatingIsNotAdjustedAboveMaxRating() {
        LeaderboardRatingEntity winnerGlobal = new LeaderboardRatingEntity(1, GLOBAL.id(), 1500, 100);
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1800, 100),
                winnerGlobal,
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1550, 100)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1800, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1820, 95), 2, new PlayerRating(1480, 95)));
        // Displayed 1401, above the maximum
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1671, 90), 2, new PlayerRating(1450, 95)));

        ratingService.rate(game);

        assertThat(saved().ratings(), hasSize(2));
        assertRating(winnerGlobal, 1500, 100, 0, 0);
        verify(ratingMetrics).globalAdjustment(LADDER, GlobalAdjustment.ABOVE_MAXIMUM);
    }

    @Test
    void globalRatingIsNotAdjustedDownwards() {
        LeaderboardRatingEntity loserGlobal = new LeaderboardRatingEntity(1, GLOBAL.id(), 1000, 100);
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1500, 100),
                loserGlobal,
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(2, GLOBAL.id(), 1550, 100)
        );
        GameRateDetails game = oneVsOne(LADDER, DEFEAT, VICTORY);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1450, 95), 2, new PlayerRating(1550, 95)));
        // Displayed 690, below the current 700
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1000, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(990, 100), 2, new PlayerRating(1510, 98)));

        ratingService.rate(game);

        assertThat(saved().ratings(), hasSize(2));
        assertRating(loserGlobal, 1000, 100, 0, 0);
        verify(ratingMetrics).globalAdjustment(LADDER, GlobalAdjustment.NOT_HIGHER);
    }

    @Test
    void missingGlobalRatingIsCreatedOnTheGlobalLeaderboard() {
        givenRatings(
                new LeaderboardRatingEntity(1, LADDER.id(), 1500, 100),
                new LeaderboardRatingEntity(1, GLOBAL.id(), 2000, 100),
                new LeaderboardRatingEntity(2, LADDER.id(), 1500, 100)
        );
        GameRateDetails game = oneVsOne(LADDER, VICTORY, DEFEAT);
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, new PlayerRating(1500, 100)),
                        Map.of(1, new PlayerRating(1550, 95), 2, new PlayerRating(1450, 95)));
        // Player 2 has no global rating, so their adjustment starts from the initial rating
        givenNewRatings(game,
                        Map.of(1, new PlayerRating(1500, 100), 2, INITIAL_RATING),
                        Map.of(1, new PlayerRating(1510, 99), 2, new PlayerRating(1450, 300)));

        ratingService.rate(game);

        Saved saved = saved();
        assertRating(saved.rating(2, GLOBAL), 1450, 300, 1, 0);
        assertJournal(saved.journal(2, GLOBAL), 1500, 500, 1450, 300);
        assertThat(saved.ratings().stream().filter(rating -> rating.getLeaderboardId() == LADDER.id()).toList(),
                   hasSize(2));
        verify(ratingMetrics).ratingCreated(GLOBAL);
    }

    @ParameterizedTest
    @CsvSource({
            "VICTORY, VICTORY",
            "UNKNOWN, DEFEAT",
            "UNKNOWN, UNKNOWN",
            "DRAW, DEFEAT",
            "DRAW, VICTORY",
            "DRAW, UNKNOWN",
            "CONFLICTING, DEFEAT",
            "MUTUAL_DRAW, DEFEAT",
    })
    void gameWithoutKnownResultIsMarkedAndNotRated(@SkipInject GameOutcome player1, @SkipInject GameOutcome player2) {
        GameRateDetails game = oneVsOne(GLOBAL, player1, player2);

        ratingService.rate(game);

        verify(repository).updateGameValidity(GAME_ID, GameValidity.UNKNOWN_RESULT);
        verify(ratingMetrics).gameResult(GLOBAL, GameResult.UNKNOWN);
        verify(trueSkillService, never()).rate(any(), anyMap());
        verify(repository, never()).saveNewLeaderboardRatings(any(), any());
        verify(emitter, never()).send(any(RatingUpdate.class));
    }

    @ParameterizedTest
    @CsvSource({
            "VICTORY, DEFEAT",
            "VICTORY, UNKNOWN",
            "VICTORY, CONFLICTING",
            "DEFEAT, DEFEAT",
            "DRAW, DRAW",
            "MUTUAL_DRAW, DRAW",
    })
    void gameWithKnownResultIsRated(@SkipInject GameOutcome player1, @SkipInject GameOutcome player2) {
        givenRatings();
        when(trueSkillService.rate(any(), anyMap())).thenReturn(
                Map.of(1, new PlayerRating(1500, 400), 2, new PlayerRating(1500, 400)));

        ratingService.rate(oneVsOne(GLOBAL, player1, player2));

        verify(repository, never()).updateGameValidity(anyInt(), any());
        assertThat(saved().ratings(), hasSize(2));
        sentUpdates(2);
    }

    @Test
    void trueSkillFailureSavesAndSendsNothing() {
        givenRatings();
        GameRateDetails game = oneVsOne(GLOBAL, VICTORY, DEFEAT);
        when(trueSkillService.rate(any(), anyMap())).thenThrow(new IllegalArgumentException("Cannot rate"));

        assertThrows(IllegalArgumentException.class, () -> ratingService.rate(game));

        verify(repository, never()).saveNewLeaderboardRatings(any(), any());
        verify(emitter, never()).send(any(RatingUpdate.class));
    }

    private void givenRatings(LeaderboardRatingEntity... ratings) {
        when(repository.loadLeaderboardRatings(anyCollection())).thenReturn(Arrays.asList(ratings));
    }

    /// Stubs the TrueSkill result for `game` when it's rated from exactly `currentRatings`.
    private void givenNewRatings(GameRateDetails game, Map<Integer, PlayerRating> currentRatings,
                                 Map<Integer, PlayerRating> newRatings) {
        when(trueSkillService.rate(eq(game.teams()), eq(currentRatings))).thenReturn(newRatings);
    }

    private static void assertRating(LeaderboardRatingEntity rating, double mean, double deviation, int totalGames,
                                     int wonGames) {
        assertThat(rating.getMean(), equalTo(mean));
        assertThat(rating.getDeviation(), equalTo(deviation));
        assertThat(rating.getTotalGames(), equalTo(totalGames));
        assertThat(rating.getWonGames(), equalTo(wonGames));
    }

    private static void assertJournal(LeaderboardRatingJournalEntity journal, double beforeMean,
                                      double beforeDeviation, double afterMean, double afterDeviation) {
        assertThat(journal.getBeforeMean(), equalTo(beforeMean));
        assertThat(journal.getBeforeDeviation(), equalTo(beforeDeviation));
        assertThat(journal.getAfterMean(), equalTo(afterMean));
        assertThat(journal.getAfterDeviation(), equalTo(afterDeviation));
    }

    private Saved saved() {
        ArgumentCaptor<List<LeaderboardRatingEntity>> ratings = captor();
        ArgumentCaptor<List<LeaderboardRatingJournalEntity>> journals = captor();
        verify(repository).saveNewLeaderboardRatings(ratings.capture(), journals.capture());
        assertThat(journals.getValue(), hasSize(ratings.getValue().size()));
        return new Saved(ratings.getValue(), journals.getValue());
    }

    private List<RatingUpdate> sentUpdates(int count) {
        ArgumentCaptor<RatingUpdate> updates = ArgumentCaptor.forClass(RatingUpdate.class);
        verify(emitter, times(count)).send(updates.capture());
        return updates.getAllValues();
    }

    private static RatingUpdate update(List<RatingUpdate> updates, int playerId, Leaderboard leaderboard) {
        return updates.stream()
                .filter(update -> update.playerId() == playerId)
                .filter(update -> update.leaderboardTechnicalName().equals(leaderboard.technicalName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "No %s update for player %d".formatted(leaderboard.technicalName(), playerId)));
    }

    private static GameRateDetails oneVsOne(Leaderboard leaderboard, GameOutcome player1, GameOutcome player2) {
        return new GameRateDetails(GAME_ID, leaderboard, List.of(
                team(stats(1, 2, player1)),
                team(stats(2, 3, player2))
        ));
    }

    private static GameRateDetails.Team team(GamePlayerStats... playerStats) {
        return new GameRateDetails.Team(List.of(playerStats));
    }

    private static GamePlayerStats stats(int playerId, int teamIndex, GameOutcome outcome) {
        return gamePlayerStats(statsId(playerId), playerId, teamIndex, outcome);
    }

    private static long statsId(int playerId) {
        return 1000L + playerId;
    }

    private record Saved(List<LeaderboardRatingEntity> ratings, List<LeaderboardRatingJournalEntity> journals) {

        LeaderboardRatingEntity rating(int playerId, Leaderboard leaderboard) {
            return only(ratings.stream()
                    .filter(rating -> rating.getPlayerId() == playerId)
                    .filter(rating -> rating.getLeaderboardId() == leaderboard.id())
                    .toList(), "%s rating for player %d".formatted(leaderboard.technicalName(), playerId));
        }

        LeaderboardRatingJournalEntity journal(int playerId, Leaderboard leaderboard) {
            return only(journals.stream()
                    .filter(journal -> journal.getGamePlayerStatsId() == statsId(playerId))
                    .filter(journal -> journal.getLeaderboardId() == leaderboard.id())
                    .toList(), "%s journal entry for player %d".formatted(leaderboard.technicalName(), playerId));
        }

        private static <T> T only(List<T> matches, String description) {
            if (matches.size() != 1) {
                return fail("Expected one saved %s, found %d".formatted(description, matches.size()));
            }
            return matches.getFirst();
        }
    }
}
