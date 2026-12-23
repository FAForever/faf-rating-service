package com.faforever.server.domain;

import com.faforever.server.rating.dto.PlayerRating;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "leaderboard_rating")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SuppressWarnings("NullAway.Init")
public class LeaderboardRatingEntity extends AbstractEntity {

    @Column(name = "login_id")
    private int playerId;

    @Column(name = "leaderboard_id")
    private int leaderboardId;

    @Column(name = "mean")
    private double mean;

    @Column(name = "deviation")
    private double deviation;

    @Column(name = "total_games")
    private int totalGames;

    @Column(name = "won_games")
    private int wonGames;

    public LeaderboardRatingEntity(int playerId, int leaderboardId, double mean, double deviation) {
        this.playerId = playerId;
        this.leaderboardId = leaderboardId;
        this.mean = mean;
        this.deviation = deviation;
    }

    public LeaderboardRatingJournalEntity updateRating(long gamePlayerStatsId, PlayerRating playerRating, boolean win) {
        double beforeMean = mean;
        double beforeDeviation = deviation;
        mean = playerRating.mean();
        deviation = playerRating.deviation();
        totalGames++;
        if (win) {
            wonGames++;
        }
        return new LeaderboardRatingJournalEntity(gamePlayerStatsId, leaderboardId, beforeMean, beforeDeviation, mean, deviation);
    }
}
