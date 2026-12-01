-- Persist chat history and image ownership metadata across backend restarts.
-- Foreign keys cascade metadata cleanup when a member is deleted.
CREATE TABLE IF NOT EXISTS chat_messages (
    message_id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    nickname VARCHAR(12) NOT NULL,
    profile_image_available BOOLEAN NOT NULL DEFAULT FALSE,
    content VARCHAR(2000) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    message_type VARCHAR(10) NOT NULL,
    image_id VARCHAR(36) NULL,
    PRIMARY KEY (message_id),
    KEY ix_chat_messages_user_message (user_id, message_id),
    KEY ix_chat_messages_created_message (created_at, message_id),
    CONSTRAINT fk_chat_messages_user
        FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS chat_images (
    image_id VARCHAR(36) NOT NULL,
    owner_id BIGINT NOT NULL,
    file_name VARCHAR(80) NOT NULL,
    content_type VARCHAR(50) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    attached BOOLEAN NOT NULL DEFAULT FALSE,
    deletion_pending BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (image_id),
    UNIQUE KEY uk_chat_images_file_name (file_name),
    KEY ix_chat_images_owner_created (owner_id, created_at),
    KEY ix_chat_images_pending_deletion (deletion_pending),
    CONSTRAINT fk_chat_images_owner
        FOREIGN KEY (owner_id) REFERENCES users(user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
