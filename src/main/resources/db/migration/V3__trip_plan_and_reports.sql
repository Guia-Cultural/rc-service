-- Planejamento opcional da viagem e denúncias de locais

ALTER TABLE trips
    ADD COLUMN state CHAR(2) NULL,
    ADD COLUMN group_type VARCHAR(20) NULL,
    ADD COLUMN pace VARCHAR(20) NULL,
    ADD COLUMN budget_profile VARCHAR(30) NULL,
    ADD COLUMN stay_type VARCHAR(20) NULL,
    ADD COLUMN stay_option VARCHAR(80) NULL,
    ADD COLUMN meals VARCHAR(120) NULL,
    ADD COLUMN food_preferences VARCHAR(300) NULL,
    ADD COLUMN transports VARCHAR(200) NULL,
    ADD COLUMN cost_lodging DECIMAL(10, 2) NULL,
    ADD COLUMN cost_food DECIMAL(10, 2) NULL,
    ADD COLUMN cost_tickets DECIMAL(10, 2) NULL,
    ADD COLUMN cost_transport DECIMAL(10, 2) NULL;

CREATE TABLE IF NOT EXISTS place_reports (
    id_report BIGINT NOT NULL AUTO_INCREMENT,
    id_loc BIGINT NOT NULL,
    id_user BIGINT NOT NULL,
    reason VARCHAR(40) NOT NULL,
    details VARCHAR(500),
    status VARCHAR(20) NOT NULL DEFAULT 'ABERTA',
    admin_note VARCHAR(500),
    date_create DATETIME(6) NOT NULL,
    date_resolved DATETIME(6),
    PRIMARY KEY (id_report),
    KEY idx_place_reports_user_place_status (id_user, id_loc, status),
    CONSTRAINT fk_place_reports_place FOREIGN KEY (id_loc) REFERENCES places (id_loc) ON DELETE CASCADE,
    CONSTRAINT fk_place_reports_user FOREIGN KEY (id_user) REFERENCES users (id_user) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
