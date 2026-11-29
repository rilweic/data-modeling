-- ============================================================================
-- V11: Tenant-Wide Chinese & English Uniqueness for Word Roots & Data Elements
-- ============================================================================

-- Word Roots: unique cn_name, en_abbr (already exists), and en_full within tenant
ALTER TABLE std_word_root
    ADD UNIQUE KEY uk_word_root_cn (tenant_id, cn_name),
    ADD UNIQUE KEY uk_word_root_en_full (tenant_id, en_full);

-- Data Elements (header): unique code (already exists), cn_name, and en_name within tenant
ALTER TABLE std_data_element
    ADD UNIQUE KEY uk_data_element_cn (tenant_id, cn_name),
    ADD UNIQUE KEY uk_data_element_en (tenant_id, en_name);

-- Data Elements (draft): unique cn_name and en_name within tenant
ALTER TABLE std_data_element_draft
    ADD UNIQUE KEY uk_de_draft_cn (tenant_id, cn_name),
    ADD UNIQUE KEY uk_de_draft_en (tenant_id, en_name);
