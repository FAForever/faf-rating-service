package com.faforever.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "leaderboard_rating_journal")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SuppressWarnings("NullAway.Init")
public class LeaderboardRatingJournalEntity extends LongAbstractEntity {

    @Column(name = "game_player_stats_id")
    private long gamePlayerStatsId;

    @Column(name = "leaderboard_id")
    private int leaderboardId;

    @Column(name = "rating_mean_before")
    private double beforeMean;

    @Column(name = "rating_deviation_before")
    private double beforeDeviation;

    @Column(name = "rating_mean_after")
    private double afterMean;

    @Column(name = "rating_deviation_after")
    private double afterDeviation;

    public LeaderboardRatingJournalEntity(long gamePlayerStatsId, int leaderboardId, double beforeMean, double beforeDeviation, double afterMean, double afterDeviation) {
        this.gamePlayerStatsId = gamePlayerStatsId;
        this.leaderboardId = leaderboardId;
        this.beforeMean = beforeMean;
        this.beforeDeviation = beforeDeviation;
        this.afterMean = afterMean;
        this.afterDeviation = afterDeviation;
    }
}
