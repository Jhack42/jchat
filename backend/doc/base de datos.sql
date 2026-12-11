-- ============================================================================
-- JCHAT / MENSAJERIA FEDERADA E2EE
-- Esquema PostgreSQL - Quarkus (Java Native) + puerta de enlace Rust
--
-- Principios de diseno:
--   * La identidad criptografica del usuario es independiente de cualquier servidor.
--   * El correo es un contacto local verificado para acceso/recuperacion, no el ID global.
--   * Las claves privadas y el historial de chat nunca se guardan aqui.
--   * Se pueden guardar claves publicas de dispositivos y preclaves publicas para E2EE.
--   * No se crean tablas de conversaciones ni de historial de mensajes.
--   * entrega_sobres es un buzon cifrado temporal OPCIONAL. Desactiva esta funcion
--     si el despliegue requiere que el servidor no retenga mensajes.
--   * Las copias de seguridad se cifran en el cliente y se guardan en un proveedor
--     externo elegido por el usuario. Esta base de datos no almacena su contenido.
--
-- Regla importante de federacion:
--   La unicidad del correo solo aplica en este servidor. El mismo correo se puede
--   verificar de forma independiente en otro servidor. La identidad global se
--   identifica por su clave/huella criptografica, no por el correo.
--
-- PostgreSQL 15+
-- ============================================================================

BEGIN;

-- ---------------------------------------------------------------------------
-- 0. IDENTIDAD DEL SERVIDOR LOCAL
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS servidor_instancia (
    instancia_unica           BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (instancia_unica),
    servidor_id           UUID NOT NULL UNIQUE,
    nombre_servidor         TEXT,
    dominio_canonico    TEXT NOT NULL UNIQUE,
    url_base_publica     TEXT NOT NULL,
    algoritmo_firma   TEXT NOT NULL DEFAULT 'Ed25519',
    clave_publica_firma  BYTEA NOT NULL,
    federacion_habilitada  BOOLEAN NOT NULL DEFAULT TRUE,
    fecha_creacion          TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_actualizacion          TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE servidor_instancia IS
'Configuración e identidad pública de esta instancia. La clave privada del servidor no se guarda en PostgreSQL.';

-- ---------------------------------------------------------------------------
-- 1. IDENTIDADES CRIPTOGRAFICAS DE USUARIO
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS identidades (
    identidad_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    clave_publica_identidad  BYTEA NOT NULL,
    algoritmo_clave        TEXT NOT NULL DEFAULT 'Ed25519',
    huella          BYTEA NOT NULL,
    nombre_visible         VARCHAR(80),
    referencia_avatar           TEXT,
    estado               TEXT NOT NULL DEFAULT 'ACTIVE'
                         CHECK (estado IN ('ACTIVE', 'SUSPENDED', 'DEACTIVATED')),
    fecha_creacion           TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_actualizacion           TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (huella),
    UNIQUE (clave_publica_identidad)
);

COMMENT ON TABLE identidades IS
'Identidad portable del usuario. Solo contiene material público; nunca guardar clave_privada_identidad.';
COMMENT ON COLUMN identidades.huella IS
'Huella criptográfica calculada por el cliente/servicio a partir de la clave pública. No es un secreto.';
COMMENT ON COLUMN identidades.referencia_avatar IS
'Referencia opcional a un avatar; no almacenar aquí archivos privados ni historial de chat.';

-- ---------------------------------------------------------------------------
-- 2. ACCESO Y VERIFICACION POR CORREO
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS identidad_correos (
    correo_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    correo             VARCHAR(320) NOT NULL,
    correo_normalizado  VARCHAR(320) NOT NULL,
    es_principal        BOOLEAN NOT NULL DEFAULT FALSE,
    fecha_verificacion       TIMESTAMPTZ,
    fecha_agregado          TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (correo_normalizado)
);

CREATE INDEX IF NOT EXISTS idx_identidad_correos_identidad
    ON identidad_correos(identidad_id);

COMMENT ON TABLE identidad_correos IS
'Correos conocidos por ESTA instancia. La unicidad es local al servidor, no global en toda la federación.';

CREATE UNIQUE INDEX IF NOT EXISTS uq_identidad_principal_correo
    ON identidad_correos(identidad_id)
    WHERE es_principal = TRUE;

CREATE TABLE IF NOT EXISTS desafios_verificacion_correo (
    desafio_id       UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    correo_id           UUID NOT NULL REFERENCES identidad_correos(correo_id) ON DELETE CASCADE,
    hash_token         BYTEA NOT NULL UNIQUE,
    fecha_expiracion         TIMESTAMPTZ NOT NULL,
    intentos           SMALLINT NOT NULL DEFAULT 0 CHECK (intentos >= 0),
    intentos_maximos   SMALLINT NOT NULL DEFAULT 5 CHECK (intentos_maximos > 0),
    fecha_creacion         TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_consumo        TIMESTAMPTZ,
    ip_solicitante       INET
);

CREATE INDEX IF NOT EXISTS idx_desafios_verificacion_correo_expiracion
    ON desafios_verificacion_correo(fecha_expiracion);

CREATE INDEX IF NOT EXISTS idx_desafios_verificacion_correo_correo_id
    ON desafios_verificacion_correo(correo_id);

COMMENT ON COLUMN desafios_verificacion_correo.hash_token IS
'Guardar hash seguro del token/código, nunca el código de verificación en texto plano.';

-- Acceso local opcional con contrasena. Tambien se puede usar passkey o autorizacion
-- de dispositivo; esta tabla conserva la opcion de acceso convencional.
CREATE TABLE IF NOT EXISTS credenciales_contrasena (
    identidad_id       UUID PRIMARY KEY REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    hash_contrasena     TEXT NOT NULL,
    fecha_cambio_contrasena TIMESTAMPTZ NOT NULL DEFAULT now(),
    debe_cambiar       BOOLEAN NOT NULL DEFAULT FALSE
);

COMMENT ON TABLE credenciales_contrasena IS
'Credencial opcional de contraseña. Usar Argon2id con parámetros actuales; nunca almacenar contraseñas en claro.';

CREATE TABLE IF NOT EXISTS desafios_reinicio_contrasena (
    reinicio_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    hash_token        BYTEA NOT NULL UNIQUE,
    fecha_expiracion        TIMESTAMPTZ NOT NULL,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_consumo       TIMESTAMPTZ,
    ip_solicitante      INET
);

CREATE INDEX IF NOT EXISTS idx_desafios_reinicio_contrasena_identidad
    ON desafios_reinicio_contrasena(identidad_id);
CREATE INDEX IF NOT EXISTS idx_desafios_reinicio_contrasena_expiracion
    ON desafios_reinicio_contrasena(fecha_expiracion);

-- ---------------------------------------------------------------------------
-- 3. PROVEEDORES OAUTH OPCIONALES (p. ej., Google). OAuth no es la identidad.
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS autenticacion_proveedores (
    proveedor_id       SMALLINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    codigo_proveedor     VARCHAR(40) NOT NULL UNIQUE,
    nombre_visible      VARCHAR(80) NOT NULL,
    habilitado           BOOLEAN NOT NULL DEFAULT TRUE,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO autenticacion_proveedores(codigo_proveedor, nombre_visible)
VALUES ('GOOGLE', 'Google')
ON CONFLICT (codigo_proveedor) DO NOTHING;

CREATE TABLE IF NOT EXISTS cuentas_oauth_identidad (
    cuenta_oauth_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    proveedor_id       SMALLINT NOT NULL REFERENCES autenticacion_proveedores(proveedor_id) ON DELETE RESTRICT,
    identificador_proveedor  TEXT NOT NULL,
    correo_en_proveedor VARCHAR(320),
    fecha_vinculacion         TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultimo_uso      TIMESTAMPTZ,
    UNIQUE (proveedor_id, identificador_proveedor),
    UNIQUE (identidad_id, proveedor_id)
);

-- ---------------------------------------------------------------------------
-- 4. CREDENCIALES PASSKEY / WEBAUTHN
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS credenciales_passkey (
    credencial_id     BYTEA PRIMARY KEY,
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    clave_publica        BYTEA NOT NULL,
    aaguid            UUID,
    contador_firmas        BIGINT NOT NULL DEFAULT 0 CHECK (contador_firmas >= 0),
    transportes        TEXT[],
    nombre_visible      VARCHAR(120),
    respaldo_realizado         BOOLEAN,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultimo_uso      TIMESTAMPTZ,
    fecha_revocacion        TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_credenciales_passkey_identidad
    ON credenciales_passkey(identidad_id);

-- ---------------------------------------------------------------------------
-- 5. DISPOSITIVOS Y AUTORIZACION DE DISPOSITIVOS
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS identidad_dispositivos (
    dispositivo_id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id                UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    clave_publica_firma_dispositivo  BYTEA NOT NULL,
    clave_publica_cifrado_dispositivo BYTEA,
    algoritmo_firma          TEXT NOT NULL DEFAULT 'Ed25519',
    algoritmo_cifrado       TEXT,
    nombre_dispositivo                VARCHAR(120),
    tipo_dispositivo                VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN'
                               CHECK (tipo_dispositivo IN ('ANDROID', 'IOS', 'WEB', 'DESKTOP', 'UNKNOWN')),
    version_plataforma           VARCHAR(80),
    version_aplicacion                VARCHAR(40),
    estado                     TEXT NOT NULL DEFAULT 'PENDING'
                               CHECK (estado IN ('PENDING', 'ACTIVE', 'REVOKED', 'EXPIRED')),
    autorizado_por_dispositivo_id    UUID REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE SET NULL,
    fecha_autorizacion              TIMESTAMPTZ,
    fecha_ultima_actividad               TIMESTAMPTZ,
    fecha_creacion                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_revocacion                 TIMESTAMPTZ,
    UNIQUE (identidad_id, clave_publica_firma_dispositivo)
);

CREATE INDEX IF NOT EXISTS idx_identidad_dispositivos_identidad
    ON identidad_dispositivos(identidad_id);
CREATE INDEX IF NOT EXISTS idx_identidad_dispositivos_activos
    ON identidad_dispositivos(identidad_id, estado);

COMMENT ON TABLE identidad_dispositivos IS
'Dispositivos autorizados. Guardar claves públicas, nunca claves privadas ni huellas del navegador como prueba de identidad.';

CREATE TABLE IF NOT EXISTS solicitudes_autorizacion_dispositivo (
    solicitud_id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id                 UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    clave_firma_dispositivo_solicitante BYTEA NOT NULL,
    clave_cifrado_dispositivo_solicitante BYTEA,
    nombre_dispositivo                 VARCHAR(120),
    tipo_dispositivo                 VARCHAR(20) NOT NULL DEFAULT 'UNKNOWN',
    desafio_hash              BYTEA NOT NULL UNIQUE,
    fecha_expiracion                  TIMESTAMPTZ NOT NULL,
    aprobado_por_dispositivo_id       UUID REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE SET NULL,
    fecha_aprobacion                 TIMESTAMPTZ,
    fecha_consumo                 TIMESTAMPTZ,
    fecha_creacion                  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_solicitudes_autorizacion_dispositivo_expiracion
    ON solicitudes_autorizacion_dispositivo(fecha_expiracion);

CREATE TABLE IF NOT EXISTS dispositivo_alertas (
    alerta_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    dispositivo_id         UUID REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE SET NULL,
    tipo_alerta        TEXT NOT NULL CHECK (tipo_alerta IN (
                          'NEW_DEVICE', 'DEVICE_REVOKED', 'NEW_LOGIN',
                          'SUSPICIOUS_ACTIVITY', 'CREDENTIAL_CHANGED'
                      )),
    gravedad          TEXT NOT NULL DEFAULT 'MEDIUM'
                      CHECK (gravedad IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    detalles           JSONB NOT NULL DEFAULT '{}'::jsonb,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_lectura           TIMESTAMPTZ,
    fecha_descarte      TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_alertas_dispositivo_identidad_fecha_creacion
    ON dispositivo_alertas(identidad_id, fecha_creacion DESC);

-- ---------------------------------------------------------------------------
-- 6. SESIONES DE AUTENTICACION / AUDITORIA DE ACCESO (compatible con Quarkus)
-- ---------------------------------------------------------------------------
-- Se conserva auth_sessions porque la entidad AuthSession de Quarkus ya usa ese nombre.
-- created_at y expires_at tambien se conservan porque la entidad los mapea explicitamente.

CREATE TABLE IF NOT EXISTS auth_sessions (
    sesion_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    dispositivo_id     UUID REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE SET NULL,
    hash_token_actualizacion BYTEA NOT NULL UNIQUE,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultimo_uso   TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at         TIMESTAMPTZ NOT NULL,
    fecha_revocacion   TIMESTAMPTZ,
    direccion_ip       INET,
    agente_usuario    TEXT
);

CREATE INDEX IF NOT EXISTS idx_auth_sessions_identidad
    ON auth_sessions(identidad_id);
CREATE INDEX IF NOT EXISTS idx_auth_sessions_expiracion
    ON auth_sessions(expires_at);
CREATE INDEX IF NOT EXISTS idx_auth_sessions_activa
    ON auth_sessions(identidad_id, expires_at)
    WHERE fecha_revocacion IS NULL;

COMMENT ON TABLE auth_sessions IS
'Sesiones/refresh tokens para Quarkus. Guardar hashes de tokens, no tokens reutilizables en claro.';

CREATE TABLE IF NOT EXISTS intentos_acceso (
    intento_id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    identidad_id        UUID REFERENCES identidades(identidad_id) ON DELETE SET NULL,
    correo_intentado    VARCHAR(320),
    exito            BOOLEAN NOT NULL,
    motivo_fallo     TEXT,
    direccion_ip         INET,
    agente_usuario         TEXT,
    fecha_creacion         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_intentos_acceso_identidad_fecha
    ON intentos_acceso(identidad_id, fecha_creacion DESC);
CREATE INDEX IF NOT EXISTS idx_intentos_acceso_correo_fecha
    ON intentos_acceso(correo_intentado, fecha_creacion DESC);
CREATE INDEX IF NOT EXISTS idx_intentos_acceso_ip_fecha
    ON intentos_acceso(direccion_ip, fecha_creacion DESC);

-- ---------------------------------------------------------------------------
-- 7. FEDERACION DE SERVIDORES / CONFIANZA / ENRUTAMIENTO
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS federacion_servidores (
    servidor_id          UUID PRIMARY KEY,
    dominio_canonico   TEXT NOT NULL UNIQUE,
    url_base           TEXT NOT NULL,
    clave_publica_servidor  BYTEA NOT NULL,
    algoritmo_clave      TEXT NOT NULL DEFAULT 'Ed25519',
    huella        BYTEA NOT NULL UNIQUE,
    nombre_visible       VARCHAR(120),
    estado             TEXT NOT NULL DEFAULT 'PENDING'
                       CHECK (estado IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'BLOCKED')),
    nivel_confianza        TEXT NOT NULL DEFAULT 'UNTRUSTED'
                       CHECK (nivel_confianza IN ('UNTRUSTED', 'KNOWN', 'TRUSTED')),
    fecha_primer_contacto      TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultima_actividad       TIMESTAMPTZ,
    fecha_creacion         TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_actualizacion         TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE federacion_servidores IS
'Directorio de servidores federados conocidos. La confianza debe basarse en claves públicas verificadas, no solo en DNS o dominio.';

CREATE TABLE IF NOT EXISTS federacion_enlaces (
    servidor_local_id   UUID NOT NULL REFERENCES federacion_servidores(servidor_id) ON DELETE CASCADE,
    servidor_remoto_id  UUID NOT NULL REFERENCES federacion_servidores(servidor_id) ON DELETE CASCADE,
    estado_enlace       TEXT NOT NULL DEFAULT 'PENDING'
                      CHECK (estado_enlace IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'REVOKED')),
    politica_confianza      TEXT NOT NULL DEFAULT 'MANUAL'
                      CHECK (politica_confianza IN ('MANUAL', 'TOFU', 'PINNED_KEY')),
    fecha_establecimiento    TIMESTAMPTZ,
    fecha_ultimo_exito   TIMESTAMPTZ,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (servidor_local_id, servidor_remoto_id),
    CHECK (servidor_local_id <> servidor_remoto_id)
);

CREATE TABLE IF NOT EXISTS identidad_servidor_pertenencias (
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    servidor_id         UUID NOT NULL REFERENCES federacion_servidores(servidor_id) ON DELETE CASCADE,
    alias_local      VARCHAR(120),
    estado_pertenencia TEXT NOT NULL DEFAULT 'ACTIVE'
                      CHECK (estado_pertenencia IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'LEFT')),
    fecha_union         TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultima_actividad    TIMESTAMPTZ,
    PRIMARY KEY (identidad_id, servidor_id)
);

COMMENT ON TABLE identidad_servidor_pertenencias IS
'Relación de una identidad portable con servidores que acepta utilizar. No representa propiedad del servidor sobre la identidad.';

CREATE TABLE IF NOT EXISTS federacion_rutas (
    identidad_id       UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    servidor_id         UUID NOT NULL REFERENCES federacion_servidores(servidor_id) ON DELETE CASCADE,
    prioridad_ruta    SMALLINT NOT NULL DEFAULT 100,
    estado_ruta      TEXT NOT NULL DEFAULT 'ACTIVE'
                      CHECK (estado_ruta IN ('ACTIVE', 'STALE', 'REVOKED')),
    valido_hasta       TIMESTAMPTZ,
    firma_ruta   BYTEA,
    fecha_verificacion       TIMESTAMPTZ,
    fecha_actualizacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (identidad_id, servidor_id)
);

CREATE INDEX IF NOT EXISTS idx_federacion_rutas_identidad
    ON federacion_rutas(identidad_id, estado_ruta, prioridad_ruta);

-- ---------------------------------------------------------------------------
-- 8. MATERIAL PUBLICO DE CLAVES E2EE (SIN CLAVES PRIVADAS)
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS dispositivo_preclaves_firmadas (
    preclave_firmada_id  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    dispositivo_id         UUID NOT NULL REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE CASCADE,
    clave_id            BIGINT NOT NULL,
    clave_publica        BYTEA NOT NULL,
    firma         BYTEA NOT NULL,
    algoritmo         TEXT NOT NULL,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_expiracion        TIMESTAMPTZ,
    fecha_revocacion        TIMESTAMPTZ,
    UNIQUE (dispositivo_id, clave_id)
);

CREATE INDEX IF NOT EXISTS idx_preclaves_firmadas_dispositivo
    ON dispositivo_preclaves_firmadas(dispositivo_id);

CREATE TABLE IF NOT EXISTS dispositivo_preclaves_un_solo_uso (
    preclave_id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    dispositivo_id         UUID NOT NULL REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE CASCADE,
    clave_id            BIGINT NOT NULL,
    clave_publica        BYTEA NOT NULL,
    fecha_creacion        TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_reclamacion        TIMESTAMPTZ,
    UNIQUE (dispositivo_id, clave_id)
);

CREATE INDEX IF NOT EXISTS idx_preclaves_un_solo_uso_disponibles
    ON dispositivo_preclaves_un_solo_uso(dispositivo_id, fecha_creacion)
    WHERE fecha_reclamacion IS NULL;

COMMENT ON TABLE dispositivo_preclaves_firmadas IS
'Claves públicas firmadas para iniciar sesiones E2EE. La clave privada correspondiente permanece en el dispositivo.';
COMMENT ON TABLE dispositivo_preclaves_un_solo_uso IS
'Prekeys públicas de un solo uso. Se marcan como reclamadas atómicamente al entregarlas.';

-- ---------------------------------------------------------------------------
-- 9. PRESENCIA TEMPORAL (METADATOS DE CORTA DURACION)
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS presencia_concesiones (
    dispositivo_id          UUID PRIMARY KEY REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE CASCADE,
    identidad_id        UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    servidor_id          UUID NOT NULL REFERENCES federacion_servidores(servidor_id) ON DELETE CASCADE,
    referencia_conexion     UUID NOT NULL,
    fecha_ultimo_latido  TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_expiracion         TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_presencia_expiracion
    ON presencia_concesiones(fecha_expiracion);
CREATE INDEX IF NOT EXISTS idx_presencia_identidad
    ON presencia_concesiones(identidad_id, fecha_expiracion);

CREATE TABLE IF NOT EXISTS presencia_suscripciones (
    identidad_suscriptora_id UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    identidad_objetivo_id     UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    fecha_creacion             TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (identidad_suscriptora_id, identidad_objetivo_id),
    CHECK (identidad_suscriptora_id <> identidad_objetivo_id)
);

COMMENT ON TABLE presencia_concesiones IS
'Presencia efímera. El proceso de limpieza debe borrar concesiones expiradas; no conservar historial de conexión innecesario.';
COMMENT ON TABLE presencia_suscripciones IS
'Autorizaciones de suscripción a presencia. La libreta de contactos y el historial permanecen en los dispositivos.';

-- ---------------------------------------------------------------------------
-- 10. BUZON OPCIONAL DE ENTREGA CIFRADA
-- ---------------------------------------------------------------------------
-- Esta NO es una tabla de historial de chat. Almacena temporalmente texto cifrado
-- opaco para que el destinatario reciba mensajes cuando este desconectado.
-- El servidor no puede descifrarlos. Desactiva esta funcion para no retener mensajes.

CREATE TABLE IF NOT EXISTS entrega_sobres (
    sobre_id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    mensaje_id           UUID NOT NULL,
    identidad_remitente_id   UUID NOT NULL,
    dispositivo_remitente_id     UUID,
    identidad_destinataria_id UUID NOT NULL,
    dispositivo_destinatario_id  UUID NOT NULL REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE CASCADE,
    sobre_cifrado   BYTEA NOT NULL,
    fecha_creacion           TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_expiracion           TIMESTAMPTZ NOT NULL,
    fecha_entrega         TIMESTAMPTZ,
    UNIQUE (mensaje_id, dispositivo_destinatario_id)
);

CREATE INDEX IF NOT EXISTS idx_entrega_pendientes
    ON entrega_sobres(dispositivo_destinatario_id, fecha_creacion)
    WHERE fecha_entrega IS NULL;

CREATE INDEX IF NOT EXISTS idx_entrega_expiracion
    ON entrega_sobres(fecha_expiracion);

COMMENT ON TABLE entrega_sobres IS
'OPCIONAL: solo cifrado opaco y temporal; no contiene texto, historial ni claves privadas. Para cero almacenamiento en servidor, no habilitar esta función.';

-- ---------------------------------------------------------------------------
-- 11. ROLES Y PERMISOS DE ADMINISTRACION DEL SERVIDOR (no incluye contenido del chat)
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS servidor_roles (
    rol_id        SMALLINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    codigo_rol      VARCHAR(40) NOT NULL UNIQUE,
    nombre_visible   VARCHAR(80) NOT NULL,
    descripcion    TEXT,
    fecha_creacion     TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS servidor_permisos (
    permiso_id  SMALLINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    codigo_permiso VARCHAR(80) NOT NULL UNIQUE,
    descripcion    TEXT
);

CREATE TABLE IF NOT EXISTS servidor_rol_permisos (
    rol_id        SMALLINT NOT NULL REFERENCES servidor_roles(rol_id) ON DELETE CASCADE,
    permiso_id  SMALLINT NOT NULL REFERENCES servidor_permisos(permiso_id) ON DELETE CASCADE,
    PRIMARY KEY (rol_id, permiso_id)
);

CREATE TABLE IF NOT EXISTS servidor_administradores (
    identidad_id    UUID NOT NULL REFERENCES identidades(identidad_id) ON DELETE CASCADE,
    rol_id        SMALLINT NOT NULL REFERENCES servidor_roles(rol_id) ON DELETE RESTRICT,
    fecha_concesion     TIMESTAMPTZ NOT NULL DEFAULT now(),
    concedido_por     UUID REFERENCES identidades(identidad_id) ON DELETE SET NULL,
    PRIMARY KEY (identidad_id, rol_id)
);

INSERT INTO servidor_roles(codigo_rol, nombre_visible, descripcion)
VALUES
    ('SERVER_OWNER', 'Propietario del servidor', 'Administración completa de esta instancia'),
    ('SERVER_ADMIN', 'Administrador', 'Administración operativa'),
    ('SERVER_MODERATOR', 'Moderador', 'Moderación limitada')
ON CONFLICT (codigo_rol) DO NOTHING;

-- ---------------------------------------------------------------------------
-- 12. ENDPOINTS PUSH OPCIONALES
-- ---------------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS dispositivo_push_endpoints (
    endpoint_push_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    dispositivo_id        UUID NOT NULL REFERENCES identidad_dispositivos(dispositivo_id) ON DELETE CASCADE,
    proveedor         TEXT NOT NULL CHECK (proveedor IN ('FCM', 'APNS', 'WEB_PUSH')),
    token_cifrado BYTEA NOT NULL,
    fecha_creacion       TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_actualizacion       TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_revocacion       TIMESTAMPTZ,
    UNIQUE (dispositivo_id, proveedor)
);

COMMENT ON TABLE dispositivo_push_endpoints IS
'Tokens push cifrados en reposo. Las notificaciones deben revelar el mínimo posible y nunca incluir texto del mensaje.';

-- ---------------------------------------------------------------------------
-- 13. FUNCIONES DE MANTENIMIENTO
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION limpiar_datos_autenticacion_expirados()
RETURNS TABLE (
    desafios_correo_eliminados BIGINT,
    restablecimientos_contrasena_eliminados BIGINT,
    concesiones_presencia_eliminadas BIGINT,
    sobres_entrega_eliminados BIGINT,
    sesiones_autenticacion_eliminadas BIGINT
)
LANGUAGE plpgsql
AS $$
BEGIN
    DELETE FROM desafios_verificacion_correo
    WHERE fecha_expiracion < now() OR fecha_consumo IS NOT NULL;
    GET DIAGNOSTICS desafios_correo_eliminados = ROW_COUNT;

    DELETE FROM desafios_reinicio_contrasena
    WHERE fecha_expiracion < now() OR fecha_consumo IS NOT NULL;
    GET DIAGNOSTICS restablecimientos_contrasena_eliminados = ROW_COUNT;

    DELETE FROM presencia_concesiones
    WHERE fecha_expiracion < now();
    GET DIAGNOSTICS concesiones_presencia_eliminadas = ROW_COUNT;

    DELETE FROM entrega_sobres
    WHERE fecha_expiracion < now() OR fecha_entrega IS NOT NULL;
    GET DIAGNOSTICS sobres_entrega_eliminados = ROW_COUNT;

    DELETE FROM auth_sessions
    WHERE expires_at < now() OR fecha_revocacion IS NOT NULL;
    GET DIAGNOSTICS sesiones_autenticacion_eliminadas = ROW_COUNT;

    RETURN NEXT;
END;
$$;

COMMIT;

-- ============================================================================
-- NOTAS DE IMPLEMENTACION
-- ============================================================================
-- 1. No crees tablas de mensajes, conversaciones, historial ni contenido de adjuntos
--    en el servidor. Mantén esos datos en el almacenamiento cifrado del cliente.
-- 2. identidad_correos.correo_normalizado solo es unico en esta base de datos.
--    Otro servidor federado puede verificar el mismo correo de forma independiente.
-- 3. Un correo verificado sirve como contacto/medio de autenticacion; no demuestra
--    la propiedad de clave_publica_identidad ni identifica globalmente al usuario.
-- 4. Nunca guardes claves privadas, claves de sesion E2EE, secretos de recuperacion,
--    contrasenas en texto claro ni tokens de actualizacion reutilizables.
-- 5. La aplicacion debe generar las claves en el cliente y enviar solo claves publicas.
-- 6. Usa Argon2id para hash_contrasena. Genera tokens de alta entropia, guarda solo
--    sus hashes y limita intentos por identidad, correo y direccion IP.
-- 7. La implementacion WebAuthn/passkey debe validar origen, RP ID, desafio, firma
--    y semantica de contador/copia de seguridad en la capa de aplicacion.
-- 8. La federacion debe verificar huellas de claves de servidor y rutas firmadas.
--    No confies en un servidor remoto solo porque su dominio resuelve.
-- 9. entrega_sobres es opcional. Si se habilita, configura un TTL corto y limites
--    por usuario. Si se deshabilita, los dispositivos remitentes reintentan la
--    entrega cuando los dispositivos destinatarios vuelven a conectarse.
-- 10. Las copias de seguridad deben cifrarse en el cliente y guardarse en un
--     almacenamiento externo elegido por el usuario. Este esquema no las almacena.