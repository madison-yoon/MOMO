-- New, EMPTY MySQL databases only. Flyway ignores B migrations once history exists.
-- Reconstruct the base schema from the JPA entities and the pre-Flyway fixture.
-- Version 20261130 precedes BOTH immutable V migrations: OAuth/RAG/row_version
-- hardening (20261201), then chat persistence (20261202). Do not run this SQL
-- manually against existing databases or replace the explicit baseline procedure.
-- No IF NOT EXISTS: a partially populated/unmanaged schema must fail closed.

CREATE TABLE users (
    user_id BIGINT NOT NULL AUTO_INCREMENT,
    login_id VARCHAR(20) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    nickname VARCHAR(12) NOT NULL,
    email VARCHAR(255) NOT NULL,
    profile_image VARCHAR(500) NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (user_id),
    UNIQUE KEY uk_users_login_id (login_id),
    UNIQUE KEY uk_users_nickname (nickname)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movies (
    movie_code VARCHAR(20) NOT NULL,
    title VARCHAR(255) NULL,
    title_en VARCHAR(255) NULL,
    release_date VARCHAR(255) NULL,
    show_time VARCHAR(255) NULL,
    genre VARCHAR(255) NULL,
    director VARCHAR(255) NULL,
    actors TEXT NULL,
    watch_grade VARCHAR(255) NULL,
    overview TEXT NULL,
    overview_attempted_at DATETIME(6) NULL,
    box_office_entered BOOLEAN NOT NULL,
    best_box_office_rank INT NULL,
    last_box_office_date VARCHAR(8) NULL,
    last_box_office_rank INT NULL,
    supplement_verified BOOLEAN NOT NULL,
    supplement_sources VARCHAR(50) NULL,
    supplement_attempted_at DATETIME(6) NULL,
    kobis_detail_attempted_at DATETIME(6) NULL,
    poster_url VARCHAR(1000) NULL,
    poster_migration_attempted_at DATETIME(6) NULL,
    PRIMARY KEY (movie_code),
    KEY ix_movie_boxoffice_rank_date (box_office_entered, best_box_office_rank, last_box_office_date),
    KEY ix_movie_boxoffice_genre (box_office_entered, genre)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reviews (
    review_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    movie_code VARCHAR(20) NOT NULL,
    title VARCHAR(100) NOT NULL,
    content TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (review_id),
    UNIQUE KEY uk_review_user_movie (user_id, movie_code),
    KEY ix_review_created_at_id (created_at, review_id),
    KEY ix_review_movie_created_at (movie_code, created_at, review_id),
    KEY ix_review_user_created_at (user_id, created_at, review_id),
    CONSTRAINT fk_reviews_user FOREIGN KEY (user_id) REFERENCES users(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE comments (
    comment_id BIGINT NOT NULL AUTO_INCREMENT,
    review_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    content VARCHAR(500) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (comment_id),
    KEY ix_comment_review_created_at (review_id, created_at),
    KEY ix_comment_user (user_id),
    CONSTRAINT fk_comments_review FOREIGN KEY (review_id) REFERENCES reviews(review_id),
    CONSTRAINT fk_comments_user FOREIGN KEY (user_id) REFERENCES users(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE comment_reactions (
    reaction_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    comment_id BIGINT NOT NULL,
    liked BOOLEAN NOT NULL,
    PRIMARY KEY (reaction_id),
    UNIQUE KEY uk_comment_reaction_user_comment (user_id, comment_id),
    KEY ix_comment_reaction_comment_liked (comment_id, liked),
    KEY ix_comment_reaction_user_liked (user_id, liked, comment_id),
    CONSTRAINT fk_comment_reactions_user FOREIGN KEY (user_id) REFERENCES users(user_id),
    CONSTRAINT fk_comment_reactions_comment FOREIGN KEY (comment_id) REFERENCES comments(comment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE review_reactions (
    reaction_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    review_id BIGINT NOT NULL,
    liked BOOLEAN NOT NULL,
    PRIMARY KEY (reaction_id),
    UNIQUE KEY uk_review_reaction_user_review (user_id, review_id),
    KEY ix_review_reaction_review_liked (review_id, liked),
    KEY ix_review_reaction_user_liked (user_id, liked, review_id),
    CONSTRAINT fk_review_reactions_user FOREIGN KEY (user_id) REFERENCES users(user_id),
    CONSTRAINT fk_review_reactions_review FOREIGN KEY (review_id) REFERENCES reviews(review_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movie_ratings (
    rating_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    movie_code VARCHAR(20) NOT NULL,
    liked BOOLEAN NOT NULL,
    PRIMARY KEY (rating_id),
    UNIQUE KEY uk_movie_rating_user_movie (user_id, movie_code),
    KEY ix_movie_rating_movie_liked (movie_code, liked),
    KEY ix_movie_rating_user_liked (user_id, liked, movie_code),
    CONSTRAINT fk_movie_ratings_user FOREIGN KEY (user_id) REFERENCES users(user_id),
    CONSTRAINT fk_movie_ratings_movie FOREIGN KEY (movie_code) REFERENCES movies(movie_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE user_favorite_movies (
    favorite_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    movie_code VARCHAR(8) NOT NULL,
    title VARCHAR(255) NOT NULL,
    release_date VARCHAR(20) NULL,
    poster_url VARCHAR(1000) NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (favorite_id),
    UNIQUE KEY uk_user_favorite_movie (user_id, movie_code),
    KEY ix_user_favorite_created (user_id, created_at, favorite_id),
    CONSTRAINT fk_favorites_user FOREIGN KEY (user_id) REFERENCES users(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE refresh_token (
    refresh_token_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    token VARCHAR(1000) NOT NULL,
    PRIMARY KEY (refresh_token_id),
    UNIQUE KEY uk_refresh_token_user (user_id),
    CONSTRAINT fk_refresh_token_user FOREIGN KEY (user_id) REFERENCES users(user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movie_cache (
    id BIGINT NOT NULL AUTO_INCREMENT,
    cache_type VARCHAR(30) NOT NULL,
    cache_key VARCHAR(500) NOT NULL,
    content_json MEDIUMTEXT NOT NULL,
    cached_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_movie_cache_type_key (cache_type, cache_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movie_poster_cache (
    movie_code VARCHAR(20) NOT NULL,
    title VARCHAR(255) NOT NULL,
    release_date VARCHAR(255) NULL,
    poster_url VARCHAR(1000) NULL,
    status VARCHAR(20) NOT NULL,
    priority INT NOT NULL DEFAULT 500,
    retry_count INT NOT NULL DEFAULT 0,
    claim_token VARCHAR(36) NULL,
    updated_at DATETIME(6) NULL,
    PRIMARY KEY (movie_code),
    KEY ix_poster_status_priority_updated (status, priority, updated_at),
    KEY ix_poster_status_updated (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movie_external_id_mappings (
    mapping_id BIGINT NOT NULL AUTO_INCREMENT,
    provider VARCHAR(20) NOT NULL,
    external_id VARCHAR(64) NOT NULL,
    movie_code VARCHAR(20) NOT NULL,
    PRIMARY KEY (mapping_id),
    UNIQUE KEY uk_movie_external_provider_id (provider, external_id),
    KEY ix_movie_external_provider_code (provider, movie_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movie_catalog_sync_state (
    id INT NOT NULL,
    phase VARCHAR(20) NOT NULL,
    next_page INT NOT NULL,
    total_pages INT NOT NULL,
    total_count BIGINT NOT NULL,
    start_year INT NULL,
    end_year INT NULL,
    last_completed_at DATETIME(6) NULL,
    retry_after DATETIME(6) NULL,
    last_error VARCHAR(1000) NULL,
    updated_at DATETIME(6) NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE api_call_budget (
    id VARCHAR(100) NOT NULL,
    provider VARCHAR(20) NOT NULL,
    usage_date DATE NOT NULL,
    prefetch_calls BIGINT NOT NULL,
    demand_calls BIGINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
