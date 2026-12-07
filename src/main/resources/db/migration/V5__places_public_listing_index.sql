-- Listagem pública e recomendações: WHERE status = 'APROVADO' ORDER BY date_create DESC.
-- Sem este índice o MySQL lê a tabela inteira e ordena em memória (filesort).
-- O InnoDB acrescenta a PK (id_loc) ao índice, então o desempate por id_loc também é atendido.
-- Rollback manual (Flyway Community não tem undo):
--   DROP INDEX idx_places_status_date_create ON places;
CREATE INDEX idx_places_status_date_create ON places (status, date_create);
