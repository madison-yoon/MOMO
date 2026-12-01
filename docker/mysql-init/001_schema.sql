-- MOMO Docker 테스트 DB 전용 초기 스키마 (2026-12-01)
-- 로컬 MySQL 8.4.11에서 데이터 없이 추출했습니다. 기존 DB에는 실행하지 않습니다.
-- 테이블/컬럼/PK/FK/UNIQUE/인덱스를 보존하며 현재 AUTO_INCREMENT 시퀀스 값은 제외했습니다.
-- DB 선택은 MySQL 이미지의 MYSQL_DATABASE를 사용합니다.
SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS=0;

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `api_call_budget` (
  `id` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `demand_calls` bigint NOT NULL,
  `prefetch_calls` bigint NOT NULL,
  `provider` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `usage_date` date NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `box_offices` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `audience_count` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `movie_code` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `poster_url` text COLLATE utf8mb4_unicode_ci,
  `ranking` int DEFAULT NULL,
  `release_date` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `target_date` varchar(8) COLLATE utf8mb4_unicode_ci NOT NULL,
  `title` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `total_audience` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK1lc0lbhfx6j3jrltwmxuk31dn` (`target_date`,`movie_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `comment_reactions` (
  `reaction_id` bigint NOT NULL AUTO_INCREMENT,
  `liked` bit(1) NOT NULL,
  `comment_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`reaction_id`),
  UNIQUE KEY `uk_comment_reaction_user_comment` (`user_id`,`comment_id`),
  KEY `ix_comment_reaction_comment_liked` (`comment_id`,`liked`),
  KEY `ix_comment_reaction_user_liked` (`user_id`,`liked`,`comment_id`),
  CONSTRAINT `FK2t2mv78fm49m4lni9gih7kkaa` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`),
  CONSTRAINT `FKfb7jmhiih0qcj4sykg2pcip35` FOREIGN KEY (`comment_id`) REFERENCES `comments` (`comment_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `comments` (
  `comment_id` bigint NOT NULL AUTO_INCREMENT,
  `content` varchar(500) COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `review_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`comment_id`),
  KEY `ix_comment_review_created_at` (`review_id`,`created_at`),
  KEY `ix_comment_user` (`user_id`),
  CONSTRAINT `FK8omq0tc18jd43bu5tjh6jvraq` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`),
  CONSTRAINT `FKdpo60i7auk5cudv7kkny8jrqb` FOREIGN KEY (`review_id`) REFERENCES `reviews` (`review_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `movie_cache` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `cache_key` varchar(500) COLLATE utf8mb4_unicode_ci NOT NULL,
  `cache_type` varchar(30) COLLATE utf8mb4_unicode_ci NOT NULL,
  `cached_at` datetime(6) NOT NULL,
  `content_json` mediumtext COLLATE utf8mb4_unicode_ci NOT NULL,
  `expires_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_movie_cache_type_key` (`cache_type`,`cache_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `movie_catalog_sync_state` (
  `id` int NOT NULL,
  `end_year` int DEFAULT NULL,
  `last_completed_at` datetime(6) DEFAULT NULL,
  `last_error` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `next_page` int NOT NULL,
  `phase` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `retry_after` datetime(6) DEFAULT NULL,
  `start_year` int DEFAULT NULL,
  `total_count` bigint NOT NULL,
  `total_pages` int NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `movie_external_id_mappings` (
  `mapping_id` bigint NOT NULL AUTO_INCREMENT,
  `external_id` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `movie_code` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `provider` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  PRIMARY KEY (`mapping_id`),
  UNIQUE KEY `uk_movie_external_provider_id` (`provider`,`external_id`),
  KEY `ix_movie_external_provider_code` (`provider`,`movie_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `movie_poster_cache` (
  `movie_code` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `poster_url` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `release_date` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `status` enum('FAILED','PENDING','PROCESSING','SUCCESS') COLLATE utf8mb4_unicode_ci NOT NULL,
  `title` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `claim_token` varchar(36) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `priority` int NOT NULL DEFAULT '500',
  `retry_count` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`movie_code`),
  KEY `ix_poster_status_priority_updated` (`status`,`priority`,`updated_at`),
  KEY `ix_poster_status_updated` (`status`,`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `movie_ratings` (
  `rating_id` bigint NOT NULL AUTO_INCREMENT,
  `liked` bit(1) NOT NULL,
  `movie_code` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`rating_id`),
  UNIQUE KEY `uk_movie_rating_user_movie` (`user_id`,`movie_code`),
  KEY `ix_movie_rating_movie_liked` (`movie_code`,`liked`),
  KEY `ix_movie_rating_user_liked` (`user_id`,`liked`,`movie_code`),
  CONSTRAINT `FK4tsupa0t1eumwhd0xghmfw29j` FOREIGN KEY (`movie_code`) REFERENCES `movies` (`movie_code`),
  CONSTRAINT `FKdf76ltfulfuoiqhdqkh036j0a` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `movies` (
  `movie_code` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `actors` text COLLATE utf8mb4_unicode_ci,
  `director` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `genre` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `release_date` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `show_time` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `title` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `title_en` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `watch_grade` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `poster_url` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `supplement_sources` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `supplement_verified` bit(1) NOT NULL,
  `supplement_attempted_at` datetime(6) DEFAULT NULL,
  `kobis_detail_attempted_at` datetime(6) DEFAULT NULL,
  `best_box_office_rank` int DEFAULT NULL,
  `box_office_entered` bit(1) NOT NULL,
  `last_box_office_date` varchar(8) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `last_box_office_rank` int DEFAULT NULL,
  `overview` text COLLATE utf8mb4_unicode_ci,
  `overview_attempted_at` datetime(6) DEFAULT NULL,
  `poster_migration_attempted_at` datetime(6) DEFAULT NULL,
  `row_version` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`movie_code`),
  KEY `ix_movie_boxoffice_rank_date` (`box_office_entered`,`best_box_office_rank`,`last_box_office_date`),
  KEY `ix_movie_boxoffice_genre` (`box_office_entered`,`genre`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `refresh_token` (
  `refresh_token_id` bigint NOT NULL AUTO_INCREMENT,
  `token` varchar(1000) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`refresh_token_id`),
  UNIQUE KEY `UKf95ixxe7pa48ryn1awmh2evt7` (`user_id`),
  CONSTRAINT `FKjtx87i0jvq2svedphegvdwcuy` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `review_reactions` (
  `reaction_id` bigint NOT NULL AUTO_INCREMENT,
  `liked` bit(1) NOT NULL,
  `review_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`reaction_id`),
  UNIQUE KEY `uk_review_reaction_user_review` (`user_id`,`review_id`),
  KEY `ix_review_reaction_review_liked` (`review_id`,`liked`),
  KEY `ix_review_reaction_user_liked` (`user_id`,`liked`,`review_id`),
  CONSTRAINT `FKji3edp610yvsra9yyt29rgm9u` FOREIGN KEY (`review_id`) REFERENCES `reviews` (`review_id`),
  CONSTRAINT `FKkugktwbds3lgpricyffejge9` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `reviews` (
  `review_id` bigint NOT NULL AUTO_INCREMENT,
  `content` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `movie_code` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `title` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  `user_id` bigint NOT NULL,
  `index_status` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'INDEXING',
  `index_error` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `indexed_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`review_id`),
  UNIQUE KEY `uk_review_user_movie` (`user_id`,`movie_code`),
  KEY `ix_review_created_at_id` (`created_at`,`review_id`),
  KEY `ix_review_movie_created_at` (`movie_code`,`created_at`,`review_id`),
  KEY `ix_review_user_created_at` (`user_id`,`created_at`,`review_id`),
  CONSTRAINT `FKcgy7qjc1r99dp117y9en6lxye` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_favorite_movies` (
  `favorite_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `movie_code` varchar(8) COLLATE utf8mb4_unicode_ci NOT NULL,
  `poster_url` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `release_date` varchar(20) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `title` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`favorite_id`),
  UNIQUE KEY `uk_user_favorite_movie` (`user_id`,`movie_code`),
  KEY `ix_user_favorite_created` (`user_id`,`created_at`,`favorite_id`),
  CONSTRAINT `FKlidik6k9ur7wicred3formuwi` FOREIGN KEY (`user_id`) REFERENCES `users` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `users` (
  `user_id` bigint NOT NULL AUTO_INCREMENT,
  `created_at` datetime(6) NOT NULL,
  `email` varchar(254) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `login_id` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `nickname` varchar(12) COLLATE utf8mb4_unicode_ci NOT NULL,
  `password_hash` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `profile_image` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `provider` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'LOCAL',
  `provider_id` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL,
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `UKi3xs7wmfu2i3jt079uuetycit` (`login_id`),
  UNIQUE KEY `UK2ty1xmrrgtn89xt7kyxx6ta7h` (`nickname`),
  UNIQUE KEY `uk_users_provider_identity` (`provider`,`provider_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

SET FOREIGN_KEY_CHECKS=1;
