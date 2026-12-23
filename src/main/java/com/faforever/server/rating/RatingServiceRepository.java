package com.faforever.server.rating;

import com.faforever.server.domain.GameValidity;
import com.faforever.server.domain.LeaderboardRatingEntity;
import com.faforever.server.domain.LeaderboardRatingJournalEntity;
import com.faforever.server.domain._LeaderboardRatingEntity;
import jakarta.data.repository.By;
import jakarta.data.repository.Find;
import jakarta.data.repository.Insert;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;
import jakarta.data.repository.Save;
import jakarta.transaction.Transactional;

import java.util.Collection;
import java.util.List;

@Repository
@Transactional
interface RatingServiceRepository {

    @Query("update GameEntity g set g.validity = :validity where g.id = :gameId")
    void updateGameValidity(int gameId, GameValidity validity);

    @Find
    List<LeaderboardRatingEntity> loadLeaderboardRatings(
            @By(_LeaderboardRatingEntity.PLAYER_ID) Collection<Integer> playerIds);

    default void saveNewLeaderboardRatings(List<LeaderboardRatingEntity> leaderboardRatingEntities, List<LeaderboardRatingJournalEntity> leaderboardRatingJournalEntities) {
        saveLeaderboardRatings(leaderboardRatingEntities);
        saveLeaderboardRatingJournalEntries(leaderboardRatingJournalEntities);
    }

    @Transactional(Transactional.TxType.MANDATORY)
    @Save
    void saveLeaderboardRatings(List<LeaderboardRatingEntity> leaderboardRatingEntities);

    @Transactional(Transactional.TxType.MANDATORY)
    @Insert
    void saveLeaderboardRatingJournalEntries(List<LeaderboardRatingJournalEntity> leaderboardRatingJournalEntities);

}
