CREATE TABLE users (
  user_id BIGINT NOT NULL PRIMARY KEY,
  provider VARCHAR(20) NOT NULL DEFAULT 'LOCAL',
  provider_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
  email VARCHAR(254) NULL,
  CONSTRAINT uk_users_provider_identity UNIQUE (provider, provider_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reviews (
  id BIGINT NOT NULL PRIMARY KEY,
  index_status VARCHAR(20) NOT NULL DEFAULT 'INDEXING',
  index_error VARCHAR(500) NULL,
  indexed_at DATETIME(6) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE movies (
  id BIGINT NOT NULL PRIMARY KEY,
  row_version BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE chat_messages (
  message_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  nickname VARCHAR(12) NOT NULL,
  profile_image_available BOOLEAN NOT NULL DEFAULT FALSE,
  content VARCHAR(2000) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  message_type VARCHAR(10) NOT NULL,
  image_id VARCHAR(36) NULL,
  KEY ix_chat_messages_user_message (user_id, message_id),
  KEY ix_chat_messages_created_message (created_at, message_id),
  CONSTRAINT fk_chat_messages_user FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE chat_images (
  image_id VARCHAR(36) NOT NULL PRIMARY KEY,
  owner_id BIGINT NOT NULL,
  file_name VARCHAR(80) NOT NULL,
  UNIQUE KEY uk_chat_images_file_name (file_name),
  content_type VARCHAR(50) NOT NULL,
  created_at DATETIME(6) NOT NULL,
  attached BOOLEAN NOT NULL DEFAULT FALSE,
  deletion_pending BOOLEAN NOT NULL DEFAULT FALSE,
  KEY ix_chat_images_owner_created (owner_id, created_at),
  KEY ix_chat_images_pending_deletion (deletion_pending),
  CONSTRAINT fk_chat_images_owner FOREIGN KEY (owner_id) REFERENCES users(user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
