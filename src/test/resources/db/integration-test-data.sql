-- Fixed ids, also used by IntegrationTestBase
-- Players: 100, 101 and 103 with a global rating only, 102 without any rating
-- Featured mods, game validities and leaderboards (1 global, 2 ladder_1v1, 3 tmm_2v2 initialized from global) are
-- inserted by the faf-db migrations. Tests insert their games with TestDatabase.insertGame

INSERT INTO login (id, login, password, email)
VALUES (100, 'player1', '', 'player1@example.com'),
       (101, 'player2', '', 'player2@example.com'),
       (102, 'newcomer', '', 'newcomer@example.com'),
       (103, 'player3', '', 'player3@example.com');

INSERT INTO leaderboard_rating (login_id, leaderboard_id, mean, deviation)
VALUES (100, 1, 1500, 100),
       (101, 1, 1400, 100),
       (103, 1, 1450, 100);
