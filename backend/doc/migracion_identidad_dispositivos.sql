-- Migracion aditiva para vincular cuentas existentes con identidades JChat.
-- No crea identidades automaticamente: el cliente debe aportar prueba de
-- posesion de sus claves privadas, que nunca se envian al servidor.
BEGIN;

CREATE TABLE IF NOT EXISTS identidades (
    identidad_id UUID PRIMARY KEY,
    clave_publica_identidad BYTEA NOT NULL UNIQUE,
    algoritmo_clave TEXT NOT NULL DEFAULT 'Ed25519',
    huella BYTEA NOT NULL UNIQUE,
    nombre_visible VARCHAR(80),
    estado TEXT NOT NULL DEFAULT 'ACTIVE'
        CHECK (estado IN ('ACTIVE', 'SUSPENDED', 'DEACTIVATED')),
    fecha_creacion TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_actualizacion TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS vinculos_cuenta_identidad (
    user_id BIGINT PRIMARY KEY REFERENCES public."user"(id) ON DELETE CASCADE,
    identidad_id UUID NOT NULL UNIQUE REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    fecha_vinculacion TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS identidad_correos (
    correo_id UUID PRIMARY KEY,
    identidad_id UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    correo VARCHAR(320) NOT NULL,
    correo_normalizado VARCHAR(320) NOT NULL UNIQUE,
    es_principal BOOLEAN NOT NULL DEFAULT FALSE,
    fecha_verificacion TIMESTAMPTZ,
    fecha_agregado TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS desafios_alta_identidad (
    desafio_id UUID PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES public."user"(id) ON DELETE CASCADE,
    identidad_id UUID NOT NULL UNIQUE,
    nonce_hash BYTEA NOT NULL,
    fecha_expiracion TIMESTAMPTZ NOT NULL,
    fecha_consumo TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS identidad_dispositivos (
    dispositivo_id UUID PRIMARY KEY,
    identidad_id UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    clave_publica_firma_dispositivo BYTEA NOT NULL,
    clave_publica_cifrado_dispositivo BYTEA,
    algoritmo_firma TEXT NOT NULL DEFAULT 'Ed25519',
    algoritmo_cifrado TEXT,
    nombre_dispositivo VARCHAR(120),
    tipo_dispositivo VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN'
        CHECK (tipo_dispositivo IN ('ANDROID', 'IOS', 'WEB', 'DESKTOP', 'UNKNOWN')),
    version_plataforma VARCHAR(80),
    version_aplicacion VARCHAR(40),
    estado TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (estado IN ('PENDING', 'ACTIVE', 'REVOKED', 'EXPIRED')),
    autorizado_por_dispositivo_id UUID REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE SET NULL,
    fecha_autorizacion TIMESTAMPTZ,
    fecha_ultima_actividad TIMESTAMPTZ,
    fecha_creacion TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_revocacion TIMESTAMPTZ,
    UNIQUE (identidad_id, clave_publica_firma_dispositivo)
);

CREATE TABLE IF NOT EXISTS solicitudes_autorizacion_dispositivo (
    solicitud_id UUID PRIMARY KEY,
    identidad_id UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    clave_firma_dispositivo_solicitante BYTEA NOT NULL,
    clave_cifrado_dispositivo_solicitante BYTEA,
    nombre_dispositivo VARCHAR(120),
    tipo_dispositivo VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN',
    desafio_hash BYTEA NOT NULL UNIQUE,
    desafio_nonce BYTEA,
    prueba_solicitante BYTEA,
    fecha_expiracion TIMESTAMPTZ NOT NULL,
    aprobado_por_dispositivo_id UUID REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE SET NULL,
    fecha_aprobacion TIMESTAMPTZ,
    fecha_consumo TIMESTAMPTZ,
    fecha_creacion TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE solicitudes_autorizacion_dispositivo
    ADD COLUMN IF NOT EXISTS desafio_nonce BYTEA;
ALTER TABLE solicitudes_autorizacion_dispositivo
    ADD COLUMN IF NOT EXISTS prueba_solicitante BYTEA;
ALTER TABLE auth_sessions
    ADD COLUMN IF NOT EXISTS identidad_id UUID REFERENCES identidades(identidad_id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_vinculos_identidad ON vinculos_cuenta_identidad(identidad_id);
CREATE INDEX IF NOT EXISTS idx_dispositivos_identidad_estado
    ON identidad_dispositivos(identidad_id, estado);
CREATE INDEX IF NOT EXISTS idx_solicitudes_dispositivo_expiracion
    ON solicitudes_autorizacion_dispositivo(fecha_expiracion);

COMMIT;
