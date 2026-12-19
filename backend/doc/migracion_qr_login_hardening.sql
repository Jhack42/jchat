-- Migration: hardening of QR login challenges.
-- Additive and compatible with existing qr_login_challenges and auth_sessions.
-- Apply after backing up PostgreSQL.

BEGIN;

ALTER TABLE qr_login_challenges
    ADD COLUMN IF NOT EXISTS rejected_user_id BIGINT,
    ADD COLUMN IF NOT EXISTS rejected_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS approved_mobile_session_id VARCHAR(36),
    ADD COLUMN IF NOT EXISTS rejected_mobile_session_id VARCHAR(36),
    ADD COLUMN IF NOT EXISTS exchange_session_id VARCHAR(36),
    ADD COLUMN IF NOT EXISTS browser_generation_id VARCHAR(36);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'qr_login_challenges_rejected_user_id_fkey'
          AND conrelid = 'qr_login_challenges'::regclass
    ) THEN
        ALTER TABLE qr_login_challenges
            ADD CONSTRAINT qr_login_challenges_rejected_user_id_fkey
            FOREIGN KEY (rejected_user_id) REFERENCES public."user"(id) ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'qr_login_challenges_approved_mobile_session_id_fkey'
          AND conrelid = 'qr_login_challenges'::regclass
    ) THEN
        ALTER TABLE qr_login_challenges
            ADD CONSTRAINT qr_login_challenges_approved_mobile_session_id_fkey
            FOREIGN KEY (approved_mobile_session_id) REFERENCES auth_sessions(jti) ON DELETE SET NULL;
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'qr_login_challenges_rejected_mobile_session_id_fkey'
          AND conrelid = 'qr_login_challenges'::regclass
    ) THEN
        ALTER TABLE qr_login_challenges
            ADD CONSTRAINT qr_login_challenges_rejected_mobile_session_id_fkey
            FOREIGN KEY (rejected_mobile_session_id) REFERENCES auth_sessions(jti) ON DELETE SET NULL;
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'qr_login_challenges_exchange_session_id_fkey'
          AND conrelid = 'qr_login_challenges'::regclass
    ) THEN
        ALTER TABLE qr_login_challenges
            ADD CONSTRAINT qr_login_challenges_exchange_session_id_fkey
            FOREIGN KEY (exchange_session_id) REFERENCES auth_sessions(jti) ON DELETE SET NULL;
    END IF;
END $$;

ALTER TABLE qr_login_challenges
    DROP CONSTRAINT IF EXISTS qr_login_challenges_status_check;

ALTER TABLE qr_login_challenges
    ADD CONSTRAINT qr_login_challenges_status_check
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CONSUMED', 'EXPIRED'));

ALTER TABLE qr_login_challenges
    ALTER COLUMN expires_at TYPE TIMESTAMPTZ
        USING expires_at AT TIME ZONE 'UTC',
    ALTER COLUMN created_at TYPE TIMESTAMPTZ
        USING created_at AT TIME ZONE 'UTC';

ALTER TABLE qr_login_challenges
    ALTER COLUMN approved_at TYPE TIMESTAMPTZ
        USING approved_at AT TIME ZONE 'UTC',
    ALTER COLUMN consumed_at TYPE TIMESTAMPTZ
        USING consumed_at AT TIME ZONE 'UTC';

CREATE INDEX IF NOT EXISTS idx_qr_login_challenges_active_generation
    ON qr_login_challenges(browser_generation_id, status, expires_at)
    WHERE status IN ('PENDING', 'APPROVED');

COMMIT;
