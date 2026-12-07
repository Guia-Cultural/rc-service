-- Categoria usada pelos hotéis, pousadas e hostels importados do OpenStreetMap.
-- Restaurantes e cafés do OSM entram na categoria existente "Gastronomia & Sabores".
-- Os locais OSM usam source = 'openstreetmap' e external_id = 'node/123', 'way/456' ou 'relation/789',
-- cobertos pela UNIQUE (source, external_id) da V4; nenhuma coluna nova é necessária.
-- Rollback manual (Flyway Community não tem undo), apenas se nenhum local usar a categoria:
--   DELETE FROM categories WHERE name = 'Hospedagem'
--     AND NOT EXISTS (SELECT 1 FROM places p WHERE p.id_cat = categories.id_cat);
INSERT INTO categories (name)
SELECT 'Hospedagem'
WHERE NOT EXISTS (SELECT 1 FROM categories WHERE name = 'Hospedagem');
