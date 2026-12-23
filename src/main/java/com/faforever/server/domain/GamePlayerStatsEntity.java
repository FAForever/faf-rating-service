package com.faforever.server.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "game_player_stats")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SuppressWarnings("NullAway.Init")
public class GamePlayerStatsEntity extends LongAbstractEntity {

    @Column(name = "gameId")
    private int gameId;

    @Column(name = "playerId")
    private int playerId;

    @Column(name = "team")
    private int teamIndex;

    @SuppressWarnings("unused")
    @Column(name = "result")
    @Enumerated(EnumType.STRING)
    private GameOutcome outcome;
}
