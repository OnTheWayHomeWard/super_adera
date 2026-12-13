-- Partner companies (the businesses behind mini apps), the people who sign in to the partner portal, what each may do per app,
-- KYC documents and the change requests partners file. Identities live in Kratos (schema "partner"); this database keeps the link
-- (identity_id) and everything Adera decides about the person.

CREATE TABLE partner (
    id                   UUID          PRIMARY KEY,
    status               VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    status_reason        VARCHAR(500),
    kyc_status           VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CHECK (kyc_status IN ('PENDING', 'VERIFIED', 'REJECTED')),
    kyc_note             VARCHAR(1000),
    kyc_decided_by       UUID,
    kyc_decided_at       TIMESTAMPTZ,
    legal_name           VARCHAR(200)  NOT NULL,
    trade_name           VARCHAR(200),
    country              CHAR(2)       NOT NULL,
    registration_number  VARCHAR(100),
    tax_id               VARCHAR(100),
    address              VARCHAR(500),
    website              VARCHAR(300),
    email                VARCHAR(320),
    phone                VARCHAR(30),
    created_by           UUID,                       -- staff member
    created_at           TIMESTAMPTZ   NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_partner_created ON partner (created_at DESC, id DESC);
CREATE INDEX idx_partner_status ON partner (status, created_at DESC);

-- A person who signs in to the portal for one partner. Exactly one active OWNER per partner; the others are members whose rights
-- are per app (member_app_access). A removed member keeps the row (history, audit names) but loses the Kratos identity.
CREATE TABLE partner_member (
    id                 UUID          PRIMARY KEY,
    partner_id         UUID          NOT NULL REFERENCES partner (id) ON DELETE CASCADE,
    identity_id        UUID          NOT NULL UNIQUE,
    email              VARCHAR(320)  NOT NULL,
    name               VARCHAR(150)  NOT NULL,
    phone              VARCHAR(30),
    title              VARCHAR(100),
    is_owner           BOOLEAN       NOT NULL DEFAULT FALSE,
    status             VARCHAR(10)   NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REMOVED')),
    invited_at         TIMESTAMPTZ,
    last_sign_in_at    TIMESTAMPTZ,
    created_by_staff   UUID,
    created_by_member  UUID,
    created_at         TIMESTAMPTZ   NOT NULL,
    updated_at         TIMESTAMPTZ   NOT NULL,
    removed_at         TIMESTAMPTZ
);
CREATE UNIQUE INDEX uq_partner_owner ON partner_member (partner_id) WHERE is_owner AND status = 'ACTIVE';
CREATE UNIQUE INDEX uq_partner_member_email ON partner_member (lower(email)) WHERE status = 'ACTIVE';
CREATE INDEX idx_partner_member_partner ON partner_member (partner_id, status);

-- The mini apps a partner runs. An app belongs to at most one partner.
CREATE TABLE partner_app (
    app_id      UUID         PRIMARY KEY,
    partner_id  UUID         NOT NULL REFERENCES partner (id) ON DELETE CASCADE,
    linked_by   UUID,
    linked_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_partner_app_partner ON partner_app (partner_id);

-- A member's role in one app (the owner has every app as OWNER and has no rows here). Unlinking the app removes the access.
CREATE TABLE member_app_access (
    member_id   UUID         NOT NULL REFERENCES partner_member (id) ON DELETE CASCADE,
    app_id      UUID         NOT NULL REFERENCES partner_app (app_id) ON DELETE CASCADE,
    role        VARCHAR(10)  NOT NULL CHECK (role IN ('MANAGER', 'DEVELOPER', 'FINANCE', 'VIEWER')),
    created_at  TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (member_id, app_id)
);
CREATE INDEX idx_member_app_access_app ON member_app_access (app_id);

-- Kinds of KYC documents staff can ask for ("Business licence", "TIN certificate" ...).
CREATE TABLE document_type (
    id           UUID          PRIMARY KEY,
    name         JSONB         NOT NULL,             -- {"en": "...", "am": "..."}
    description  VARCHAR(500),
    active       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ   NOT NULL,
    updated_at   TIMESTAMPTZ   NOT NULL
);

-- A KYC document: REQUESTED (a slot staff asked for, no file yet), UPLOADED (waiting for review), APPROVED or REJECTED.
-- Files live in the private documents bucket (RustFS) under file_key; they are only ever handed out as short presigned links.
CREATE TABLE partner_document (
    id                   UUID          PRIMARY KEY,
    partner_id           UUID          NOT NULL REFERENCES partner (id) ON DELETE CASCADE,
    document_type_id     UUID          REFERENCES document_type (id),
    title                VARCHAR(200)  NOT NULL,
    status               VARCHAR(10)   NOT NULL CHECK (status IN ('REQUESTED', 'UPLOADED', 'APPROVED', 'REJECTED')),
    request_note         VARCHAR(500),
    review_note          VARCHAR(500),
    file_key             VARCHAR(300),
    file_name            VARCHAR(200),
    content_type         VARCHAR(50),
    size_bytes           BIGINT,
    requested_by         UUID,                       -- staff
    requested_at         TIMESTAMPTZ,
    uploaded_by_staff    UUID,
    uploaded_by_member   UUID,
    uploaded_at          TIMESTAMPTZ,
    reviewed_by          UUID,
    reviewed_at          TIMESTAMPTZ,
    created_at           TIMESTAMPTZ   NOT NULL,
    updated_at           TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_partner_document_partner ON partner_document (partner_id, created_at DESC);

-- A change a partner asks for (capability, limits, URLs, listing, status ...). Staff approve (then it is applied through
-- registry-service with the staff rules) or decline with a reason.
CREATE TABLE change_request (
    id                 UUID          PRIMARY KEY,
    partner_id         UUID          NOT NULL REFERENCES partner (id) ON DELETE CASCADE,
    app_id             UUID          NOT NULL,
    type               VARCHAR(30)   NOT NULL,
    payload            JSONB         NOT NULL,
    status             VARCHAR(10)   NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'DECLINED', 'CANCELLED')),
    message            VARCHAR(1000),
    decision_reason    VARCHAR(500),
    decided_by         UUID,
    decided_at         TIMESTAMPTZ,
    apply_error        JSONB,                        -- the last failed attempt to apply it (it stays PENDING)
    created_by_member  UUID          NOT NULL REFERENCES partner_member (id),
    created_at         TIMESTAMPTZ   NOT NULL,
    updated_at         TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_change_request_queue ON change_request (status, created_at DESC, id DESC);
CREATE INDEX idx_change_request_partner ON change_request (partner_id, created_at DESC, id DESC);

CREATE TABLE change_request_message (
    id           UUID           PRIMARY KEY,
    request_id   UUID           NOT NULL REFERENCES change_request (id) ON DELETE CASCADE,
    author_kind  VARCHAR(10)    NOT NULL CHECK (author_kind IN ('PARTNER', 'STAFF')),
    author_id    UUID,
    author_name  VARCHAR(150),
    text         VARCHAR(2000)  NOT NULL,
    at           TIMESTAMPTZ    NOT NULL
);
CREATE INDEX idx_change_request_message ON change_request_message (request_id, at);

-- What the partner's own team did in the portal (shown to the owner). Staff actions go to the central audit log (registry-service).
CREATE TABLE member_audit (
    id           UUID          PRIMARY KEY,
    partner_id   UUID          NOT NULL REFERENCES partner (id) ON DELETE CASCADE,
    member_id    UUID,
    member_name  VARCHAR(150),
    action       VARCHAR(60)   NOT NULL,
    target_type  VARCHAR(30),
    target_id    VARCHAR(64),
    meta         JSONB         NOT NULL DEFAULT '{}'::jsonb,
    ip           VARCHAR(64),
    at           TIMESTAMPTZ   NOT NULL
);
CREATE INDEX idx_member_audit_partner ON member_audit (partner_id, at DESC, id DESC);
