# FAF Rating Service

The **FAF Rating Service** is a backend microservice within
the [Forged Alliance Forever (FAF)](https://www.faforever.com/)
ecosystem. It is responsible for **rating games**: when a game finishes, it calculates the players' new **TrueSkill**
ratings on the game's leaderboard, **adjusts their global rating** after games on other leaderboards, **records the
changes** in the database and **announces them** to other services. It communicates exclusively over **RabbitMQ**.

---

## Table of Contents

- [Core Responsibilities](#core-responsibilities)
- [Architecture](#architecture)
    - [Rating a Game](#rating-a-game)
    - [Game Outcomes & Validity](#game-outcomes--validity)
    - [Current Ratings & Initialization](#current-ratings--initialization)
    - [Global Rating Adjustment](#global-rating-adjustment)
    - [Ordering & Concurrency](#ordering--concurrency)
- [RabbitMQ Messaging](#rabbitmq-messaging)
    - [Inbound Channels](#inbound-channels)
    - [Outbound Channels](#outbound-channels)
- [Technology Stack](#technology-stack)
- [Configuration](#configuration)
    - [Profiles](#profiles)
    - [Environment Variables](#environment-variables)
    - [Database Version Check](#database-version-check)
- [Building & Running](#building--running)
    - [Prerequisites](#prerequisites)
    - [Local Environment](#local-environment)
    - [Development Mode](#development-mode)
    - [Running Tests](#running-tests)
    - [Packaging & Docker](#packaging--docker)

---

## Core Responsibilities

1. **Rating Games**: Rates every valid finished two-team game with TrueSkill on the leaderboard it was played on
   (`global`, `ladder_1v1`, `tmm_2v2`, ...).
2. **Rating Initialization**: Gives players without a rating on a leaderboard a starting rating, taken from the
   leaderboard's initializer (for example `global` for `tmm_2v2`) or the initial TrueSkill rating.
3. **Global Rating Adjustment**: After a game on any other leaderboard, raises a player's global rating when the game
   shows it is too low.
4. **Result Checking**: Marks games whose reported results don't decide them as `UNKNOWN_RESULT` instead of rating
   them.
5. **Recording & Announcing**: Writes the new ratings and a journal entry per change to the FAF database, and publishes
   a rating update for each change to other services.

---

## Architecture

The rating service is a stateless, message-driven service powered by **Quarkus** and **SmallRye Reactive Messaging**.
Everything it needs is read from and written to the FAF MariaDB database.

```
                     +----------------------+
                     |   FAF Game Service   |
                     +----------+-----------+
                                |
          writes game_stats.validity and game_player_stats.result,
          then publishes success.gameResults.create
                                |
                                v
+----------------------------------------------------------------+
|                       FAF Rating Service                       |
|                                                                |
|  +----------------------------------------------------------+  |
|  | RatingHandler (one game at a time)                       |  |
|  |  - skips games that aren't VALID                         |  |
|  |  - loads the leaderboard and the game's teams            |  |
|  +-----------------------------+----------------------------+  |
|                                |                               |
|                                v                               |
|  +----------------------------------------------------------+  |
|  | RatingService                                            |  |
|  |  - checks the results (else marks UNKNOWN_RESULT)        |  |
|  |  - rates the leaderboard, adjusts the global rating      |  |
|  |                          |                               |  |
|  |                          v                               |  |
|  |  TwoTeamTrueSkillService (jskills)                       |  |
|  +-----------------------------+----------------------------+  |
+--------------------------------|-------------------------------+
                                 |
             +-------------------+--------------------+
             |                                        |
             v                                        v
   MariaDB (faf_lobby):                     faf-lobby exchange:
   leaderboard_rating,                      success.rating.update
   leaderboard_rating_journal,
   game_stats.validity
```

### Rating a Game

1. faf-game-service writes a finished game's validity and each player's result, then publishes
   `success.gameResults.create` with the game id and the leaderboard (`rating_type`).
2. `RatingHandler` ignores the game unless its validity in the database is `VALID`, looks up the leaderboard (cached)
   and loads the players from `game_player_stats`, grouped into teams by team index. Players in team 1 (no team, FFA)
   each form a team of their own.
3. `RatingService` checks the results, loads every player's ratings, rates the game with `TwoTeamTrueSkillService`,
   adjusts global ratings, then saves every changed rating with its journal entry and publishes the rating updates.

### Game Outcomes & Validity

A team wins if one of its players has a `VICTORY` result, even if the others were defeated. The game is then rated as
one team winning and the other losing; if no team won, it is rated as a draw. `MUTUAL_DRAW` counts as a draw and
`CONFLICTING` as an unknown result.

Before rating, `RatingService` repeats faf-game-service's result check. A game is marked `UNKNOWN_RESULT` in
`game_stats` and not rated if:

- more than one team won,
- a team's result is unknown and there isn't exactly one victorious team, or
- one team drew and the other didn't.

faf-game-service's launch checks already guarantee that a valid game has exactly two teams of the same size.

### Current Ratings & Initialization

A player's current rating on a leaderboard is, in order:

1. their rating on that leaderboard,
2. otherwise their rating on the first leaderboard along its initializer chain (`leaderboard.initializer_id`), with
   the deviation raised by 150 up to 250 (left unchanged if it is already above 250),
3. otherwise the initial TrueSkill rating (1500 ± 500).

A player without a rating row gets one, starting from that rating. Each change records the old and new rating in
`leaderboard_rating_journal`, against the player's `game_player_stats` row, and counts the game (and the win) in
`leaderboard_rating`.

### Global Rating Adjustment

After a game on any leaderboard other than `global`, each player's global rating may be raised. The game is rated
again with that player's global rating in place of their leaderboard rating, and the result is kept only if:

- their leaderboard rating's displayed value (`mean - 3 × deviation`) isn't below their global rating's, and
- the new global rating's displayed value is higher than the old one and at most `RATING_ADJUSTMENT_MAX_RATING`
  (1400).

Adjustments only go up, so a loss on another leaderboard never lowers the global rating.

### Ordering & Concurrency

The inbound queue is shared by every instance with a single active consumer, and `RatingHandler` handles one message
at a time. Games are therefore rated strictly in the order they finished, and two games of the same player are never
rated at once.

---

## RabbitMQ Messaging

All channels use the **`faf-lobby`** topic exchange (`reference.faf.lobby-exchange`, `LOBBY_EXCHANGE_NAME`). The
exchange names and routing keys are defined once under `reference.faf` in `application.yml`, and both the application's
channels and the integration test channels refer to them.

### Inbound Channels

| Channel               | Exchange    | Queue                          | Routing Key                  | Description                                                                         |
|:----------------------|:------------|:-------------------------------|:-----------------------------|:------------------------------------------------------------------------------------|
| `game-results-create` | `faf-lobby` | `rating.results.create.shared` | `success.gameResults.create` | A finished game to rate (`GameResultsCreate`: `game_id`, `rating_type`). Durable, shared queue with a single active consumer. |

### Outbound Channels

| Channel         | Exchange    | Routing Key             | Description                                                                                                                                  |
|:----------------|:------------|:------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------|
| `rating-update` | `faf-lobby` | `success.rating.update` | One persistent message per changed rating (`RatingUpdate`: game, player, leaderboard, old and new mean and deviation, and the outcome), sent after the ratings are saved. |

---

## Technology Stack

- **Runtime / Framework**: [Quarkus](https://quarkus.io/) 4 (currently `4.0.1`) with Java 25
- **Rating**: TrueSkill via [jskills](https://github.com/gesundkrank/jskills) (`TwoTeamTrueSkillCalculator`)
- **Messaging**: RabbitMQ via SmallRye Reactive Messaging (`quarkus-messaging-rabbitmq`)
- **Persistence**: MariaDB (FAF database) via Hibernate ORM with Jakarta Data repositories (`quarkus-hibernate-orm`,
  `quarkus-data-processor`), and `quarkus-cache` for the leaderboards
- **Serialization**: Jackson 3 (`quarkus-jackson`)
- **Observability**: Micrometer with Prometheus registry (`quarkus-micrometer-registry-prometheus`), SmallRye Health
  checks, and JSON logging (`quarkus-logging-json`)
- **Code Quality**: Lombok, Error Prone with NullAway (JSpecify mode)
- **Testing**: JUnit 5, Mockito, Hamcrest, JSONAssert, Quarkus component tests, and `@QuarkusTest` integration tests
  against MariaDB and RabbitMQ from Quarkus Dev Services (Testcontainers)

---

## Configuration

Configuration is managed via `application.yml` and can be overridden using environment variables.

### Profiles

| Profile        | Used by                                                                        | Effect                                                                                                                 |
|:---------------|:-------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------|
| `prod`         | the packaged application                                                       | Connects to MariaDB and RabbitMQ using the environment variables below.                                                |
| `tiltservices` | `./gradlew quarkusDev` (default: `dev,tiltservices`)                           | Same connection settings as `prod`, for the services of the FAForever gitops-stack Tilt setup.                         |
| `devservices`  | tests (`test,devservices`), or `quarkusDev -Dquarkus.profile=dev,devservices` | Starts MariaDB and RabbitMQ containers with Quarkus Dev Services (Docker required). Hibernate does not manage the schema. |
| `dev`          | `./gradlew quarkusDev`                                                         | Plain-text DEBUG logging for `com.faforever` and SmallRye messaging, SQL logging.                                      |
| `test`         | `./gradlew test`                                                               | Defines the channels of the integration test client and lets the test data scripts run as one statement.               |

The connection settings are only set for `prod` and `tiltservices`, because Dev Services only start when they are unset.

### Environment Variables

| Variable                       | Default Value        | Description                                                                                          |
|:-------------------------------|:---------------------|:-----------------------------------------------------------------------------------------------------|
| `DATABASE_HOST`                | `localhost`          | MariaDB (FAF database) host address                                                                  |
| `DATABASE_PORT`                | `3306`               | MariaDB port                                                                                         |
| `DATABASE_NAME`                | `faf_lobby`          | MariaDB database name                                                                                |
| `DATABASE_USERNAME`            | `faf-rating-service` | MariaDB username                                                                                     |
| `DATABASE_PASSWORD`            | `banana`             | MariaDB password                                                                                     |
| `RABBITMQ_HOST`                | `localhost`          | RabbitMQ broker host                                                                                 |
| `RABBITMQ_PORT`                | `5672`               | RabbitMQ broker port                                                                                 |
| `RABBITMQ_USER`                | `faf-rating-service` | RabbitMQ username                                                                                    |
| `RABBITMQ_PASSWORD`            | `banana`             | RabbitMQ password                                                                                    |
| `RABBITMQ_VHOST`               | `/faf-core`          | RabbitMQ virtual host                                                                                |
| `HOSTNAME`                     | `local`              | Unique instance identifier (`reference.faf.instance-id`)                                             |
| `LOBBY_EXCHANGE_NAME`          | `faf-lobby`          | Exchange for messages between backend services                                                       |
| `RATING_ADJUSTMENT_MAX_RATING` | `1400`               | Highest displayed global rating a game on another leaderboard may raise a player's global rating to |
| `TRUESKILL_INITIAL_MEAN`       | `1500`               | Mean of the initial rating                                                                           |
| `TRUESKILL_INITIAL_DEVIATION`  | `500`                | Deviation of the initial rating                                                                      |
| `TRUESKILL_BETA`               | `240`                | TrueSkill beta: the skill difference that gives a 76% chance of winning                             |
| `TRUESKILL_DYNAMICS_FACTOR`    | `10`                 | TrueSkill tau: the deviation added before each game, so ratings keep moving                         |
| `TRUESKILL_DRAW_PROBABILITY`   | `0.10`               | TrueSkill's draw probability                                                                         |

Changing the TrueSkill settings changes every future rating; leave them at their defaults unless all ratings are meant
to change.

### Database Version Check

On startup the service reads the version of the latest successful migration from the FAF database's Flyway schema
history (`flyway_schema_history`) and refuses to start if it is below `faf.minimum-database-version` (currently `146`).
The FAF database schema belongs to [faf-db](https://github.com/FAForever/db); this service never migrates it.

---

## Building & Running

### Prerequisites

- **Java 25+** (e.g., Eclipse Temurin JDK 25)
- **MariaDB** with the FAF database schema and **RabbitMQ**, either from the gitops-stack (see
  [Local Environment](#local-environment)) or as containers started by Quarkus Dev Services, which need **Docker**.
- **Docker** to run the full test suite and `./gradlew build`.

### Local Environment

Use [FAForever/gitops-stack](https://github.com/FAForever/gitops-stack) to run the rest of the FAF stack (MariaDB,
RabbitMQ, faf-game-service, etc.) for local development. Configure the stack to run `faf-rating-service` as
**local**, so the stack does not deploy its own instance and the service started from this repository (e.g. via
`./gradlew quarkusDev`) is used instead. Refer to the gitops-stack README for how to set up the stack and mark a
service as local.

### Development Mode

Run Quarkus live-coding development mode against the gitops-stack Tilt services (profiles `dev,tiltservices`):

```bash
./gradlew quarkusDev
```

To run without the gitops-stack, start MariaDB and RabbitMQ containers with Dev Services instead (Docker required):

```bash
./gradlew quarkusDev -Dquarkus.profile=dev,devservices
```

The Dev Services MariaDB database is empty, so the service refuses to start until the FAF schema has been migrated into
it (see [Database Version Check](#database-version-check)).

### Running Tests

The tests consist of:

- **Component tests** (`@QuarkusComponentTest`): test single beans with mocked collaborators and need no external
  services. `RatingServiceTest` mocks the TrueSkill calculation to pin exactly which ratings are passed in and what
  is saved and sent; `TwoTeamTrueSkillServiceTest` covers the TrueSkill results themselves.
- **Integration tests** (`@QuarkusTest`, package `integration`, tagged `integration`): run the whole application with
  the `test,devservices` profiles against MariaDB and RabbitMQ containers started by Quarkus Dev Services.
  `FafDbMigrationResource` migrates the database with the `faforever/faf-db-migrations` image first, `TestDatabase`
  loads the shared test data from `src/test/resources/db/integration-test-data.sql` and inserts each test's games,
  and `RabbitMQTestClient` plays faf-game-service and the services reading the rating updates.
  `RatingHandlerIntegrationTest` covers rating end to end, `MessageRoutingIntegrationTest` the routing and message
  properties, and `ServiceContractIntegrationTest` pins the `RatingUpdate` JSON other services receive.

Run all tests (Docker required):

```bash
./gradlew test
```

Run only the tests that need no Docker:

```bash
./gradlew test -PskipIntegrationTests
```

### Packaging & Docker

Build a runnable jar:

```bash
./gradlew build
```

The project includes `quarkus-container-image-docker`, so a Docker image can be built as part of the Gradle build:

```bash
./gradlew build -Dquarkus.container-image.build=true
```

Dockerfiles are also provided under `src/main/docker`:

- `Dockerfile.jvm` - Standard JVM deployment image
- `Dockerfile.legacy-jar` - JVM image using the legacy jar packaging
- `Dockerfile.native` - GraalVM native binary image
- `Dockerfile.native-micro` - Native binary on a minimal base image
