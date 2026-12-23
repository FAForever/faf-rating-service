package com.faforever.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "leaderboard")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SuppressWarnings("NullAway.Init")
public class LeaderboardEntity extends AbstractEntity {

    @Column(name = "technical_name")
    private String technicalName;

    @ManyToOne
    @JoinColumn(name = "initializer_id")
    private LeaderboardEntity initializerLeaderboard;

}
