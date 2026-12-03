-- V75: identity scans no longer carry a broker-chosen type.
--
-- The deal form uploads every ID as UNKNOWN_ID and extraction works out what it is (NZ or AU
-- driver licence, NZ / AU / overseas passport), rewriting document_type once it can tell. A scan
-- that cannot be classified keeps UNKNOWN_ID rather than a guessed type.
--
-- ownership_node.id_document_type has carried no CHECK since V33, and deal_version_document was
-- created LIKE document EXCLUDING ALL, so this constraint is the only one to rebuild.

ALTER TABLE document DROP CONSTRAINT chk_document_type;

ALTER TABLE document
    ADD CONSTRAINT chk_document_type CHECK (document_type IN (
        -- ICAO 9303 travel documents (MRZ-readable)
        'NZ_PASSPORT',
        'AU_PASSPORT',
        'OVERSEAS_PASSPORT',
        'REFUGEE_TRAVEL_DOCUMENT',

        -- An ID scanned before its kind is known; extraction classifies it (V75)
        'UNKNOWN_ID',

        -- Card-shaped IDs (read by Textract queries)
        'NZ_DRIVER_LICENCE',
        'AU_DRIVER_LICENCE',
        'INTERNATIONAL_DRIVING_PERMIT',
        'NATIONAL_IDENTITY_CARD',
        'FOREIGN_IDENTITY_CARD',
        'KIWI_ACCESS_CARD',

        -- Supporting evidence, never extracted
        'PROOF_OF_ADDRESS',
        'BANK_CARD',
        'BANK_STATEMENT',
        'CERTIFICATE_OF_CITIZENSHIP',
        'FOREIGN_CITIZENSHIP_CERTIFICATE',
        'BIRTH_CERTIFICATE',
        'MARRIAGE_CERTIFICATE',
        'DEATH_CERTIFICATE',
        'GOVERNMENT_CARD',
        'GOVERNMENT_STATEMENT',
        'SOURCE_OF_FUNDS_WEALTH',
        'TAX_RETURN',
        'WAGE_SLIP',
        'ELECTRONIC_ID_VERIFICATION_RESULT',
        'BIOMETRIC_VERIFICATION_RESULT',
        'ENDURING_POWER_OF_ATTORNEY',
        'CERTIFICATE_OF_NON_REVOCATION',
        'WEB_SEARCH_RESULT',
        'LETTER_FROM_TRUSTED_REFEREE',

        -- Entity evidence (V35)
        'COMPANY_EXTRACT',
        'OWNERSHIP_STRUCTURE',
        'COMPANY_CONSTITUTION',
        'FINANCIAL_STATEMENTS',
        'REGISTRY_SEARCH_RESULT',

        -- Trust evidence (V36)
        'AMENDMENTS_OR_VARIATIONS',
        'TRUSTEES_RESOLUTION',

        -- Partnership, listed company, society, charity and estate evidence (V37)
        'LIMITED_PARTNERSHIP_EXTRACT',
        'PARTNERSHIP_STRUCTURE',
        'PARTNERSHIP_AGREEMENT',
        'EXCHANGE_REGISTRATION_SEARCH_RESULT',
        'SOCIETY_RULES',
        'CHARITIES_REGISTER_INFORMATION',
        'PROBATE_OR_WILL',

        -- Pre-existing
        'TRUST_DEED',
        'COMPANY_CERT',
        'TITLE_DOC',
        'SALE_AGREEMENT',
        'VOICE_NOTE',
        'VOICE_NOTE_PURPOSE',
        'VALUATION_MIN_EVIDENCE',
        'VALUATION_MAX_EVIDENCE',
        'OTHER',

        -- Legacy. Superseded by the country-specific values above and gone from the upload
        -- picker, but still accepted so rows written before V33 keep reading.
        'DRIVER_LICENCE',
        'PASSPORT'
    ));
