BEGIN;

CREATE TABLE IF NOT EXISTS public.perfil_servidor (
    servidor_id UUID PRIMARY KEY
        REFERENCES public.servidor_instancia(servidor_id) ON DELETE CASCADE,
    titulo VARCHAR(120),
    descripcion VARCHAR(1000),
    imagen_url VARCHAR(1000),
    publicar_titulo BOOLEAN NOT NULL DEFAULT FALSE,
    publicar_descripcion BOOLEAN NOT NULL DEFAULT FALSE,
    publicar_imagen BOOLEAN NOT NULL DEFAULT FALSE,
    publicar_cantidad_usuarios BOOLEAN NOT NULL DEFAULT FALSE,
    fecha_actualizacion TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- despues de aqui

ALTER TABLE public.servidor_instancia
    ALTER COLUMN servidor_id SET DEFAULT gen_random_uuid(),
    ALTER COLUMN clave_publica_firma DROP NOT NULL,
    ALTER COLUMN federacion_habilitada SET DEFAULT FALSE;

ALTER TABLE public.servidor_instancia
    DROP CONSTRAINT IF EXISTS servidor_instancia_dominio_canonico_key;

COMMENT ON COLUMN public.servidor_instancia.servidor_id IS
    'Identidad estable de esta instancia; no depende de IP, puerto ni dominio.';

CREATE TABLE IF NOT EXISTS public.servidor_instancia_endpoints (
    endpoint_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    servidor_id UUID NOT NULL
        REFERENCES public.servidor_instancia(servidor_id) ON DELETE CASCADE,
    url_base TEXT NOT NULL,
    origen_descubrimiento TEXT NOT NULL DEFAULT 'OBSERVED'
        CHECK (origen_descubrimiento IN ('OBSERVED', 'ADMIN', 'INTERFACE')),
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    fecha_primer_contacto TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultimo_contacto TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (servidor_id, url_base)
);

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public'
          AND table_name = 'servidor_instancia'
          AND column_name = 'url_base_publica'
    ) THEN
        INSERT INTO public.servidor_instancia_endpoints (servidor_id, url_base, origen_descubrimiento)
        SELECT servidor_id, url_base_publica, 'OBSERVED'
        FROM public.servidor_instancia
        WHERE instancia_unica = TRUE
          AND url_base_publica IS NOT NULL
        ON CONFLICT (servidor_id, url_base) DO NOTHING;
    END IF;
END $$;

ALTER TABLE public.servidor_instancia
    DROP COLUMN IF EXISTS dominio_canonico,
    DROP COLUMN IF EXISTS url_base_publica;

ALTER TABLE public.federacion_servidores
    ALTER COLUMN dominio_canonico DROP NOT NULL,
    ALTER COLUMN url_base DROP NOT NULL;

ALTER TABLE public.federacion_servidores
    DROP CONSTRAINT IF EXISTS federacion_servidores_dominio_canonico_key;

CREATE TABLE IF NOT EXISTS public.federacion_servidor_endpoints (
    endpoint_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    servidor_id UUID NOT NULL
        REFERENCES public.federacion_servidores(servidor_id) ON DELETE CASCADE,
    url_base TEXT NOT NULL,
    origen_descubrimiento TEXT NOT NULL DEFAULT 'DISCOVERY'
        CHECK (origen_descubrimiento IN ('DISCOVERY', 'SIGNED_DESCRIPTOR', 'ADMIN')),
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    fecha_primer_contacto TIMESTAMPTZ NOT NULL DEFAULT now(),
    fecha_ultimo_contacto TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (servidor_id, url_base)
);

INSERT INTO public.federacion_servidor_endpoints (servidor_id, url_base, origen_descubrimiento)
SELECT servidor_id, url_base, 'DISCOVERY'
FROM public.federacion_servidores
WHERE url_base IS NOT NULL
ON CONFLICT (servidor_id, url_base) DO NOTHING;

INSERT INTO public.servidor_instancia (instancia_unica, servidor_id, federacion_habilitada)
VALUES (TRUE, gen_random_uuid(), FALSE)
ON CONFLICT (instancia_unica) DO NOTHING;

COMMIT;