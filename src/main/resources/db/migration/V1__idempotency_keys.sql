-- ZDROID schema: tables owned by zdroid-api. Nothing here touches ERP (BMS) tables.
--
-- Applied by Flyway when ZDROID_FLYWAY_ENABLED=true (Flyway creates the ZDROID schema itself).
-- To apply by hand instead, run first:   CREATE SCHEMA ZDROID;
-- then this file. Names are schema-qualified so both ways give the same result.

-- One row per successfully processed write request, so a client retry with the same
-- Idempotency-Key gets the original answer instead of creating a second ERP document.
CREATE TABLE ZDROID.IDEMPOTENCY_KEY (
    USER_ID          NVARCHAR(50)  NOT NULL,
    IDEMPOTENCY_KEY  NVARCHAR(100) NOT NULL,
    OPERATION        NVARCHAR(50)  NOT NULL,
    REQUEST_HASH     CHAR(64)      NOT NULL,   -- SHA-256 of the request body, hex
    RESPONSE_STATUS  INT           NOT NULL,
    RESPONSE_BODY    NVARCHAR(MAX) NOT NULL,
    CREATED_AT       DATETIME2     NOT NULL CONSTRAINT DF_IDEMPOTENCY_KEY_CREATED_AT DEFAULT SYSDATETIME(),
    CONSTRAINT PK_IDEMPOTENCY_KEY PRIMARY KEY (USER_ID, IDEMPOTENCY_KEY)
);

CREATE INDEX IX_IDEMPOTENCY_KEY_CREATED_AT ON ZDROID.IDEMPOTENCY_KEY (CREATED_AT);
