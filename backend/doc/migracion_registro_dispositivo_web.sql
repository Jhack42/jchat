-- Allow Quarkus to persist Web-device registration challenges.
-- Apply to existing databases before using Web Realtime.

BEGIN;

ALTER TABLE public.desafios_operacion_identidad
    DROP CONSTRAINT IF EXISTS desafios_operacion_identidad_operacion_check,
    DROP CONSTRAINT IF EXISTS desafios_operacion_identidad_context_check;

ALTER TABLE public.desafios_operacion_identidad
    ADD CONSTRAINT desafios_operacion_identidad_operacion_check
        CHECK (
            operacion IN (
                'REGISTER_RECOVERY_KEY',
                'REVOKE_RECOVERY_KEY',
                'BIND_REST_SESSION',
                'REGISTER_WEB_DEVICE'
            )
        ),
    ADD CONSTRAINT desafios_operacion_identidad_context_check
        CHECK (
            (
                operacion IN (
                    'REGISTER_RECOVERY_KEY',
                    'REVOKE_RECOVERY_KEY'
                )
                AND recovery_key_id IS NOT NULL
                AND recovery_public_key IS NOT NULL
                AND octet_length(recovery_public_key) = 32
            )
            OR
            (
                operacion IN ('BIND_REST_SESSION', 'REGISTER_WEB_DEVICE')
                AND recovery_key_id IS NULL
                AND recovery_public_key IS NULL
            )
        );

COMMIT;
