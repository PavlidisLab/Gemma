-- External databases for experiments loaded from SRA: the experiment's accession is a BioProject and each
-- assay's a BioSample. Data only; guarded, so a row added by hand is left alone.

INSERT INTO AUDIT_TRAIL (ID)
SELECT NULL FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM EXTERNAL_DATABASE WHERE name = 'BioProject');
SET @bioproject_trail = LAST_INSERT_ID();

INSERT INTO EXTERNAL_DATABASE (name, DESCRIPTION, WEB_URI, TYPE, AUDIT_TRAIL_FK)
SELECT 'BioProject', 'NCBI BioProject', 'https://www.ncbi.nlm.nih.gov/bioproject/', 'EXPRESSION', @bioproject_trail
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM EXTERNAL_DATABASE WHERE name = 'BioProject');

INSERT INTO AUDIT_TRAIL (ID)
SELECT NULL FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM EXTERNAL_DATABASE WHERE name = 'BioSample');
SET @biosample_trail = LAST_INSERT_ID();

INSERT INTO EXTERNAL_DATABASE (name, DESCRIPTION, WEB_URI, TYPE, AUDIT_TRAIL_FK)
SELECT 'BioSample', 'NCBI BioSample', 'https://www.ncbi.nlm.nih.gov/biosample/', 'EXPRESSION', @biosample_trail
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM EXTERNAL_DATABASE WHERE name = 'BioSample');
