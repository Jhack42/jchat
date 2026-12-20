
-- ============================================================
-- JCHAT - IDENTITY RECOVERY
-- MIGRACION INCREMENTAL PARA BASE EXISTENTE
--
-- PostgreSQL
-- Ejecucion exclusivamente manual por el operador.
--
-- No ejecutar desde Quarkus.
-- Flyway deshabilitado.
-- Hibernate schema-management: none.
--
-- IMPORTANTE:
-- Esta migracion corresponde al diagnostico recibido:
-- - identidades_estado_check no permite PENDING.
-- - Las tres tablas de recuperacion no existen.
-- - desafios_alta_identidad no tiene servidor_id,
--   dispositivo_id ni clave_publica_firma_dispositivo.
-- - auth_sessions.dispositivo_id YA EXISTE.
-- - auth_sessions_dispositivo_id_fkey YA EXISTE
--   con ON DELETE SET NULL.
-- - Existe exactamente una instancia_unica = TRUE.
-- ============================================================

BEGIN;

-- ============================================================
-- 1. VALIDACIONES PREVIAS
-- ============================================================

DO $$
DECLARE
    total_principal INTEGER;
BEGIN
    IF to_regclass('public.identidades') IS NULL
       OR to_regclass('public.desafios_alta_identidad') IS NULL
       OR to_regclass('public.auth_sessions') IS NULL
       OR to_regclass('public.identidad_dispositivos') IS NULL
       OR to_regclass('public.servidor_instancia') IS NULL
       OR to_regclass('public."user"') IS NULL
    THEN
        RAISE EXCEPTION
            'JChat: faltan tablas requeridas para esta migracion.';
    END IF;

    SELECT COUNT(*)
    INTO total_principal
    FROM public.servidor_instancia
    WHERE instancia_unica = TRUE;

    IF total_principal <> 1 THEN
        RAISE EXCEPTION
            'JChat: se esperaba exactamente una instancia principal; encontradas: %',
            total_principal;
    END IF;
END;
$$;

-- ============================================================
-- 2. ESTADOS DE IDENTIDAD
-- ============================================================

-- Se modifica exclusivamente la restriccion identificada
-- en el diagnostico real. No se eliminan otros CHECK.

ALTER TABLE public.identidades
    DROP CONSTRAINT identidades_estado_check;

ALTER TABLE public.identidades
    ADD CONSTRAINT identidades_estado_check
    CHECK (
        estado IN (
            'PENDING',
            'ACTIVE',
            'SUSPENDED',
            'DEACTIVATED'
        )
    );

-- ============================================================
-- 3. DESAFIOS DE ALTA DE IDENTIDAD
-- ============================================================

ALTER TABLE public.desafios_alta_identidad
    ADD COLUMN IF NOT EXISTS servidor_id UUID;

ALTER TABLE public.desafios_alta_identidad
    ADD COLUMN IF NOT EXISTS dispositivo_id UUID;

ALTER TABLE public.desafios_alta_identidad
    ADD COLUMN IF NOT EXISTS clave_publica_firma_dispositivo BYTEA;

-- Completar servidor_id utilizando la unica instancia principal.

UPDATE public.desafios_alta_identidad
SET servidor_id = (
    SELECT servidor_id
    FROM public.servidor_instancia
    WHERE instancia_unica = TRUE
)
WHERE servidor_id IS NULL;

-- Verificar que no queden registros sin servidor.

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM public.desafios_alta_identidad
        WHERE servidor_id IS NULL
    ) THEN
        RAISE EXCEPTION
            'JChat: existen desafios de alta sin servidor_id.';
    END IF;
END;
$$;

ALTER TABLE public.desafios_alta_identidad
    ALTER COLUMN servidor_id SET NOT NULL;

-- Validar formato de clave publica cuando exista.

ALTER TABLE public.desafios_alta_identidad
    ADD CONSTRAINT desafios_alta_identidad_device_public_key_check
    CHECK (
        clave_publica_firma_dispositivo IS NULL
        OR octet_length(clave_publica_firma_dispositivo) = 32
    );

-- FK del servidor.

ALTER TABLE public.desafios_alta_identidad
    ADD CONSTRAINT desafios_alta_identidad_servidor_id_fkey
    FOREIGN KEY (servidor_id)
    REFERENCES public.servidor_instancia(servidor_id)
    ON DELETE RESTRICT;

-- FK del dispositivo.
-- SET NULL permite conservar el desafio como evidencia
-- si el dispositivo asociado se elimina.
-- bootstrap-challenges crea primero el dispositivo reservado en estado PENDING;
-- bootstrap lo activa solo despues de validar ambas pruebas criptograficas.

ALTER TABLE public.desafios_alta_identidad
    ADD CONSTRAINT desafios_alta_identidad_dispositivo_id_fkey
    FOREIGN KEY (dispositivo_id)
    REFERENCES public.identidad_dispositivos(dispositivo_id)
    ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_desafios_alta_servidor
    ON public.desafios_alta_identidad(servidor_id);

CREATE INDEX IF NOT EXISTS idx_desafios_alta_dispositivo
    ON public.desafios_alta_identidad(dispositivo_id);

-- No se modifican ni expiran automaticamente desafios antiguos.

-- ============================================================
-- 4. SESIONES REST
-- ============================================================

-- dispositivo_id y su FK ya existen segun el diagnostico.
-- No se vuelven a crear ni se modifican.

-- Indexar la columna para consultas por dispositivo.

CREATE INDEX IF NOT EXISTS idx_auth_sessions_dispositivo
    ON public.auth_sessions(dispositivo_id);

-- IMPORTANTE:
-- El backend debe rechazar operaciones protegidas cuando
-- una sesion requiera dispositivo y dispositivo_id sea NULL.
--
-- No se cambia ON DELETE SET NULL en esta migracion.
-- La politica de eliminacion requiere revisar primero
-- la logica de revocacion de sesiones en Java.

-- ============================================================
-- 5. CLAVES DE RECUPERACION
-- ============================================================

CREATE TABLE public.identidad_claves_recuperacion (
    recovery_key_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

    identidad_id UUID NOT NULL
        REFERENCES public.identidades(identidad_id)
        ON DELETE RESTRICT,

    key_id VARCHAR(48) NOT NULL,

    clave_publica BYTEA NOT NULL
        CHECK (octet_length(clave_publica) = 32),

    version_protocolo SMALLINT NOT NULL
        CHECK (version_protocolo = 1),

    estado VARCHAR(16) NOT NULL,

    fecha_registro TIMESTAMPTZ NOT NULL DEFAULT now(),

    fecha_revocacion TIMESTAMPTZ,

    CONSTRAINT identidad_claves_recuperacion_identidad_key_unique
        UNIQUE (identidad_id, key_id),

    CONSTRAINT identidad_claves_recuperacion_pair_unique
        UNIQUE (identidad_id, recovery_key_id),

    CONSTRAINT identidad_claves_recuperacion_estado_valor_check
        CHECK (estado IN ('ACTIVE', 'REVOKED')),

    CONSTRAINT identidad_claves_recuperacion_estado_check
        CHECK (
            (
                estado = 'ACTIVE'
                AND fecha_revocacion IS NULL
            )
            OR
            (
                estado = 'REVOKED'
                AND fecha_revocacion IS NOT NULL
            )
        )
);

CREATE UNIQUE INDEX idx_identidad_clave_recuperacion_activa
    ON public.identidad_claves_recuperacion(identidad_id)
    WHERE estado = 'ACTIVE';

-- ============================================================
-- 6. DESAFIOS DE OPERACIONES DE IDENTIDAD
-- ============================================================

CREATE TABLE public.desafios_operacion_identidad (
    desafio_id UUID PRIMARY KEY,

    user_id BIGINT NOT NULL
        REFERENCES public."user"(id)
        ON DELETE CASCADE,

    identidad_id UUID NOT NULL
        REFERENCES public.identidades(identidad_id)
        ON DELETE CASCADE,

    session_jti VARCHAR(36) NOT NULL
        REFERENCES public.auth_sessions(jti)
        ON DELETE CASCADE,

    operacion VARCHAR(40) NOT NULL,

    CONSTRAINT desafios_operacion_identidad_operacion_check
        CHECK (
            operacion IN (
                'REGISTER_RECOVERY_KEY',
                'REVOKE_RECOVERY_KEY',
                'BIND_REST_SESSION',
                'REGISTER_WEB_DEVICE'
            )
        ),

    dispositivo_id UUID NOT NULL
        REFERENCES public.identidad_dispositivos(dispositivo_id)
        ON DELETE RESTRICT,

    servidor_id UUID NOT NULL
        REFERENCES public.servidor_instancia(servidor_id)
        ON DELETE RESTRICT,

    nonce_hash BYTEA NOT NULL UNIQUE
        CHECK (octet_length(nonce_hash) = 32),

    nonce BYTEA NOT NULL
        CHECK (octet_length(nonce) = 32),

    recovery_key_id VARCHAR(48),

    recovery_public_key BYTEA,

    fecha_creacion TIMESTAMPTZ NOT NULL DEFAULT now(),

    fecha_expiracion TIMESTAMPTZ NOT NULL,

    fecha_consumo TIMESTAMPTZ,

    CONSTRAINT desafios_operacion_identidad_context_check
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
        ),

    CONSTRAINT desafios_operacion_identidad_fechas_check
        CHECK (fecha_expiracion > fecha_creacion)
);

CREATE INDEX idx_desafios_operacion_identidad_expiracion
    ON public.desafios_operacion_identidad(
        identidad_id,
        fecha_expiracion
    )
    WHERE fecha_consumo IS NULL;

CREATE INDEX idx_desafios_operacion_identidad_dispositivo
    ON public.desafios_operacion_identidad(dispositivo_id);

CREATE INDEX idx_desafios_operacion_identidad_sesion
    ON public.desafios_operacion_identidad(session_jti);

CREATE INDEX idx_desafios_operacion_identidad_servidor
    ON public.desafios_operacion_identidad(servidor_id);

-- ============================================================
-- 7. EVENTOS DE RECUPERACION
-- ============================================================

CREATE TABLE public.identidad_eventos_recuperacion (
    evento_id UUID PRIMARY KEY,

    identidad_id UUID NOT NULL
        REFERENCES public.identidades(identidad_id)
        ON DELETE RESTRICT,

    key_id VARCHAR(48) NOT NULL,

    tipo_evento VARCHAR(24) NOT NULL
        CHECK (tipo_evento IN ('REGISTERED', 'REVOKED')),

    desafio_id UUID NOT NULL UNIQUE
        REFERENCES public.desafios_operacion_identidad(desafio_id)
        ON DELETE RESTRICT,

    identity_key_id VARCHAR(48) NOT NULL,

    identity_public_key BYTEA NOT NULL
        CHECK (octet_length(identity_public_key) = 32),

    device_public_key BYTEA NOT NULL
        CHECK (octet_length(device_public_key) = 32),

    signed_context BYTEA NOT NULL,

    firma_identidad BYTEA NOT NULL
        CHECK (octet_length(firma_identidad) = 64),

    firma_dispositivo BYTEA NOT NULL
        CHECK (octet_length(firma_dispositivo) = 64),

    firma_recuperacion BYTEA
        CHECK (
            firma_recuperacion IS NULL
            OR octet_length(firma_recuperacion) = 64
        ),

    version_protocolo SMALLINT NOT NULL
        CHECK (version_protocolo = 1),

    fecha_evento TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT identidad_eventos_recuperacion_key_fk
        FOREIGN KEY (identidad_id, key_id)
        REFERENCES public.identidad_claves_recuperacion(
            identidad_id,
            key_id
        )
        ON DELETE RESTRICT,

    CONSTRAINT identidad_eventos_recuperacion_firma_check
        CHECK (
            (
                tipo_evento = 'REGISTERED'
                AND firma_recuperacion IS NOT NULL
            )
            OR
            (
                tipo_evento = 'REVOKED'
                AND firma_recuperacion IS NULL
            )
        )
);

CREATE INDEX idx_identidad_eventos_recuperacion_identidad
    ON public.identidad_eventos_recuperacion(
        identidad_id,
        fecha_evento
    );

CREATE INDEX idx_identidad_eventos_recuperacion_key
    ON public.identidad_eventos_recuperacion(key_id);

-- ============================================================
-- 8. VALIDACIONES FINALES
-- ============================================================

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conrelid = 'public.identidades'::regclass
          AND conname = 'identidades_estado_check'
    ) THEN
        RAISE EXCEPTION
            'JChat: no se encontro la restriccion de estados.';
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conrelid = 'public.desafios_alta_identidad'::regclass
          AND conname = 'desafios_alta_identidad_servidor_id_fkey'
    ) THEN
        RAISE EXCEPTION
            'JChat: falta la FK del servidor en desafios de alta.';
    END IF;

    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conrelid = 'public.desafios_alta_identidad'::regclass
          AND conname = 'desafios_alta_identidad_dispositivo_id_fkey'
    ) THEN
        RAISE EXCEPTION
            'JChat: falta la FK del dispositivo en desafios de alta.';
    END IF;

    IF to_regclass('public.identidad_claves_recuperacion') IS NULL
       OR to_regclass('public.desafios_operacion_identidad') IS NULL
       OR to_regclass('public.identidad_eventos_recuperacion') IS NULL
    THEN
        RAISE EXCEPTION
            'JChat: faltan tablas de recuperacion.';
    END IF;
END;
$$;

COMMIT;

-- ============================================================
-- FIN DE MIGRACION
-- ============================================================
