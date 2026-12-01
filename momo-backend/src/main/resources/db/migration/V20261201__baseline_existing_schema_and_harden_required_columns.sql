-- First Flyway-managed migration after baselining existing MOMO schemas at 20261130.
-- This migration only adds/alters backward-compatible schema contracts. It never drops user data.

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN
      'ALTER TABLE users ADD COLUMN provider VARCHAR(20) NOT NULL DEFAULT ''LOCAL'''
    WHEN MAX(column_type) = 'varchar(20)' AND MAX(is_nullable) = 'NO' THEN 'SELECT 1'
    ELSE
      'ALTER TABLE users MODIFY COLUMN provider VARCHAR(20) NOT NULL DEFAULT ''LOCAL'''
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'provider'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN
      'ALTER TABLE users ADD COLUMN provider_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL'
    WHEN MAX(column_type) = 'varchar(255)'
        AND MAX(is_nullable) = 'YES'
        AND MAX(collation_name) = 'utf8mb4_bin' THEN 'SELECT 1'
    ELSE
      'ALTER TABLE users MODIFY COLUMN provider_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL'
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'provider_id'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN 'ALTER TABLE users ADD COLUMN email VARCHAR(254) NULL'
    WHEN MAX(column_type) = 'varchar(254)' AND MAX(is_nullable) = 'YES' THEN 'SELECT 1'
    ELSE 'ALTER TABLE users MODIFY COLUMN email VARCHAR(254) NULL'
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'users' AND column_name = 'email'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT IF(COUNT(*) = 2
        AND GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') = 'provider,provider_id'
        AND MAX(non_unique) = 0,
    'SELECT 1',
    'ALTER TABLE users ADD UNIQUE INDEX uk_users_provider_identity (provider, provider_id)')
  FROM information_schema.statistics
  WHERE table_schema = DATABASE() AND table_name = 'users'
    AND index_name = 'uk_users_provider_identity'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN
      'ALTER TABLE reviews ADD COLUMN index_status VARCHAR(20) NOT NULL DEFAULT ''INDEXING'''
    WHEN MAX(column_type) = 'varchar(20)'
        AND MAX(is_nullable) = 'NO'
        AND MAX(column_default) = 'INDEXING' THEN 'SELECT 1'
    ELSE
      'ALTER TABLE reviews MODIFY COLUMN index_status VARCHAR(20) NOT NULL DEFAULT ''INDEXING'''
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'reviews' AND column_name = 'index_status'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN 'ALTER TABLE reviews ADD COLUMN index_error VARCHAR(500) NULL'
    WHEN MAX(column_type) = 'varchar(500)' AND MAX(is_nullable) = 'YES' THEN 'SELECT 1'
    ELSE 'ALTER TABLE reviews MODIFY COLUMN index_error VARCHAR(500) NULL'
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'reviews' AND column_name = 'index_error'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN 'ALTER TABLE reviews ADD COLUMN indexed_at DATETIME(6) NULL'
    WHEN MAX(column_type) = 'datetime(6)' AND MAX(is_nullable) = 'YES' THEN 'SELECT 1'
    ELSE 'ALTER TABLE reviews MODIFY COLUMN indexed_at DATETIME(6) NULL'
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'reviews' AND column_name = 'indexed_at'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;

SET @momo_ddl = (
  SELECT CASE
    WHEN COUNT(*) = 0 THEN 'ALTER TABLE movies ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0'
    WHEN MAX(column_type) = 'bigint'
        AND MAX(is_nullable) = 'NO'
        AND MAX(column_default) = '0' THEN 'SELECT 1'
    ELSE 'ALTER TABLE movies MODIFY COLUMN row_version BIGINT NOT NULL DEFAULT 0'
  END
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'movies' AND column_name = 'row_version'
);
PREPARE momo_stmt FROM @momo_ddl;
EXECUTE momo_stmt;
DEALLOCATE PREPARE momo_stmt;
