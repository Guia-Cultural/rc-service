-- Moderação de alterações em locais já aprovados.
-- Enquanto a alteração aguarda o ADMIN, a versão pública continua sendo a última aprovada
-- (colunas atuais de places). A proposta fica em pending_changes (JSON com os campos do formulário).
-- Quem propõe é sempre o dono do local (places.create_by); o ADMIN altera direto.
ALTER TABLE places
    ADD COLUMN pending_changes TEXT NULL,
    ADD COLUMN pending_submitted_at DATETIME(6) NULL,
    ADD COLUMN pending_rejection_reason VARCHAR(500) NULL;

-- Lista do ADMIN: WHERE pending_submitted_at IS NOT NULL ORDER BY pending_submitted_at.
CREATE INDEX idx_places_pending_submitted_at ON places (pending_submitted_at);

-- Fotos enviadas para um local aprovado só ficam públicas depois da revisão.
ALTER TABLE place_images
    ADD COLUMN pending BIT(1) NOT NULL DEFAULT b'0';

-- Cidade/UF de origem do usuário: identifica o "Nativo de {cidade}" nas avaliações.
ALTER TABLE users
    ADD COLUMN city VARCHAR(100) NULL,
    ADD COLUMN state VARCHAR(2) NULL;

-- Rollback manual (Flyway Community não tem undo). Antes, aprove ou descarte as alterações pendentes:
--   ALTER TABLE users DROP COLUMN state, DROP COLUMN city;
--   ALTER TABLE place_images DROP COLUMN pending;
--   DROP INDEX idx_places_pending_submitted_at ON places;
--   ALTER TABLE places DROP COLUMN pending_rejection_reason, DROP COLUMN pending_submitted_at,
--       DROP COLUMN pending_changes;
