ALTER TABLE places
  ADD COLUMN origin ENUM('MANUAL','IMPORTADO') NOT NULL DEFAULT 'MANUAL',
  ADD COLUMN source VARCHAR(30) NULL,
  ADD COLUMN external_id VARCHAR(100) NULL,
  ADD COLUMN wikidata_id VARCHAR(20) NULL,
  ADD COLUMN postal_code VARCHAR(9) NULL,
  ADD COLUMN source_url VARCHAR(300) NULL,
  ADD COLUMN data_license VARCHAR(200) NULL,
  ADD COLUMN attribution VARCHAR(300) NULL,
  ADD COLUMN last_synced_at DATETIME(6) NULL,
  ADD COLUMN sync_locked BIT(1) NOT NULL DEFAULT b'0',
  ADD CONSTRAINT uk_places_source_external UNIQUE (source, external_id),
  ADD INDEX idx_places_wikidata (wikidata_id),
  ADD INDEX idx_places_city_state (city, state);

ALTER TABLE place_images
  ADD COLUMN source_url VARCHAR(500) NULL,
  ADD COLUMN author VARCHAR(300) NULL,
  ADD COLUMN license VARCHAR(120) NULL,
  ADD COLUMN license_url VARCHAR(300) NULL;

CREATE TABLE catalog_sync_runs (
  id_run BIGINT NOT NULL AUTO_INCREMENT,
  status ENUM('RUNNING','COMPLETED','COMPLETED_WITH_ERRORS','FAILED') NOT NULL,
  dry_run BIT(1) NOT NULL DEFAULT b'0',
  trigger_source VARCHAR(20) NOT NULL,
  started_at DATETIME(6) NOT NULL,
  finished_at DATETIME(6) NULL,
  lease_until DATETIME(6) NULL,
  next_city_index INT NOT NULL DEFAULT 0,
  total_cities INT NOT NULL,
  created_count INT NOT NULL DEFAULT 0,
  updated_count INT NOT NULL DEFAULT 0,
  unchanged_count INT NOT NULL DEFAULT 0,
  locked_count INT NOT NULL DEFAULT 0,
  duplicate_count INT NOT NULL DEFAULT 0,
  without_photo_count INT NOT NULL DEFAULT 0,
  rejected_count INT NOT NULL DEFAULT 0,
  error_count INT NOT NULL DEFAULT 0,
  api_calls INT NOT NULL DEFAULT 0,
  last_error VARCHAR(500) NULL,
  report TEXT NULL,
  PRIMARY KEY (id_run)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
