"use client";

import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { LoaderCircle, RefreshCw, Smartphone } from "lucide-react";

type QrChallenge = {
  challengeId: string;
  secret: string;
  expiresAt: number;
};

type ApiResult = {
  success?: boolean;
  message?: string;
  status?: string;
  challengeId?: string;
  secret?: string;
  expiresAt?: number;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

async function readResult(response: Response): Promise<ApiResult> {
  const body: unknown = await response.json();
  if (!isRecord(body)) {
    throw new Error("El servidor devolvió una respuesta QR inválida.");
  }
  return body;
}

export function QrLoginPanel() {
  const router = useRouter();
  const qrContainerRef = useRef<HTMLDivElement>(null);
  const [challenge, setChallenge] = useState<QrChallenge | null>(null);
  const [status, setStatus] = useState<"loading" | "pending" | "expired">("loading");
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [generation, setGeneration] = useState(0);
  const [now, setNow] = useState<number | null>(null);

  useEffect(() => {
    let active = true;

    async function createChallenge() {
      setStatus("loading");
      setChallenge(null);
      setErrorMessage(null);

      try {
        const response = await fetch("/api/auth/qr/start", {
          method: "POST",
          cache: "no-store",
        });
        const result = await readResult(response);
        if (!response.ok) {
          const message =
            typeof result.message === "string"
              ? result.message
              : response.statusText || String(response.status);
          if ([401, 404, 410].includes(response.status)) {
            if (active) {
              setStatus("expired");
              setErrorMessage(message);
            }
            return;
          }
          throw new Error(message);
        }
        if (
          typeof result.challengeId !== "string" ||
          typeof result.secret !== "string" ||
          typeof result.expiresAt !== "number"
        ) {
          throw new Error("El servidor no devolvió los datos necesarios para el QR.");
        }

        if (!active) return;
        setChallenge({
          challengeId: result.challengeId,
          secret: result.secret,
          expiresAt: result.expiresAt,
        });
        setNow(Date.now());
        setStatus("pending");
      } catch (error) {
        if (!active) return;
        setErrorMessage(error instanceof Error ? error.message : String(error));
        setStatus("expired");
      }
    }

    void createChallenge();
    return () => {
      active = false;
    };
  }, [generation]);

  useEffect(() => {
    if (!challenge || status !== "pending") return;
    const interval = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(interval);
  }, [challenge, status]);

  useEffect(() => {
    const currentChallenge = challenge;
    if (!currentChallenge || !qrContainerRef.current) return;
    const challengeId = currentChallenge.challengeId;
    const secret = currentChallenge.secret;
    let active = true;
    const container = qrContainerRef.current;

    async function renderQr() {
      try {
        const { default: QRCodeStyling } = await import("qr-code-styling");
        if (!active) return;
        const qr = new QRCodeStyling({
          width: 240,
          height: 240,
          type: "svg",
          data: `jchat://link?challengeId=${encodeURIComponent(challengeId)}&secret=${encodeURIComponent(secret)}`,
          dotsOptions: { color: "#25294b", type: "rounded" },
          cornersSquareOptions: { color: "#4f46e5", type: "extra-rounded" },
          cornersDotOptions: { color: "#4f46e5", type: "dot" },
          backgroundOptions: { color: "#ffffff" },
          qrOptions: { errorCorrectionLevel: "Q" },
        });
        container.replaceChildren();
        qr.append(container);
      } catch (error) {
        if (active) {
          setErrorMessage(error instanceof Error ? error.message : String(error));
        }
      }
    }

    void renderQr();
    return () => {
      active = false;
      container.replaceChildren();
    };
  }, [challenge]);

  useEffect(() => {
    const currentChallenge = challenge;
    if (!currentChallenge || status !== "pending") return;
    const challengeId = currentChallenge.challengeId;
    let active = true;
    let timer: ReturnType<typeof setTimeout>;

    async function poll() {
      try {
        const response = await fetch("/api/auth/qr/status", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ challengeId }),
          cache: "no-store",
        });
        const result = await readResult(response);
        if (!response.ok) {
          throw new Error(
            typeof result.message === "string"
              ? result.message
              : response.statusText || String(response.status),
          );
        }

        if (result.status === "APPROVED") {
          const exchangeResponse = await fetch("/api/auth/qr/exchange", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ challengeId }),
            cache: "no-store",
          });
          const exchangeResult = await readResult(exchangeResponse);
          if (!exchangeResponse.ok || exchangeResult.success !== true) {
            const message =
              typeof exchangeResult.message === "string"
                ? exchangeResult.message
                : exchangeResponse.statusText || String(exchangeResponse.status);
            if (exchangeResponse.status < 500 && active) {
              setStatus("expired");
              setErrorMessage(message);
              return;
            }
            throw new Error(message);
          }
          if (active) {
            router.replace("/");
            router.refresh();
          }
          return;
        }

        if (result.status === "EXPIRED" || result.status === "CONSUMED") {
          if (active) {
            setStatus("expired");
            setErrorMessage("El código QR expiró. Genera uno nuevo para continuar.");
          }
          return;
        }

        if (result.status !== "PENDING") {
          if (active) {
            setStatus("expired");
            setErrorMessage("El servidor devolvió un estado de vinculación desconocido.");
          }
          return;
        }

        timer = setTimeout(() => void poll(), 1800);
      } catch (error) {
        if (!active) return;
        setErrorMessage(error instanceof Error ? error.message : String(error));
        timer = setTimeout(() => void poll(), 3000);
      }
    }

    timer = setTimeout(() => void poll(), 1500);
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [challenge, router, status]);

  const expiresIn = challenge && now !== null
    ? Math.max(0, Math.ceil(challenge.expiresAt - now / 1000))
    : 0;

  return (
    <div className="flex flex-col items-center text-center">
      <div className="mb-5 flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600">
        <Smartphone aria-hidden="true" className="size-6" />
      </div>
      <h3 className="text-xl font-semibold tracking-tight text-slate-950">
        Inicia sesión con un código QR
      </h3>
      <p className="mt-2 max-w-sm text-sm leading-6 text-slate-500">
        Abre JChat en tu teléfono, entra en <strong>Dispositivos vinculados</strong>{" "}
        y escanea este código para aprobar el acceso.
      </p>

      <div className="relative mt-6 flex size-[264px] items-center justify-center rounded-3xl border border-slate-200 bg-white p-3 shadow-sm">
        <div aria-label="Código QR de inicio de sesión" ref={qrContainerRef} />
        {status === "loading" && (
          <div className="absolute inset-0 flex items-center justify-center rounded-3xl bg-white/90">
            <LoaderCircle aria-label="Generando código QR" className="size-8 animate-spin text-indigo-600" />
          </div>
        )}
      </div>

      {status === "pending" && (
        <p aria-live="polite" className="mt-4 text-sm text-slate-500">
          Esperando aprobación desde la app
          {expiresIn > 0 ? ` · ${expiresIn}s` : ""}
        </p>
      )}
      {errorMessage && (
        <p aria-live="polite" className="mt-4 max-w-sm text-sm text-rose-600">
          {errorMessage}
        </p>
      )}
      {status === "expired" && (
        <button
          className="mt-4 inline-flex h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700"
          onClick={() => setGeneration((value) => value + 1)}
          type="button"
        >
          <RefreshCw aria-hidden="true" className="size-4" />
          Generar otro código
        </button>
      )}
      <p className="mt-5 max-w-sm text-xs leading-5 text-slate-400">
        El código es temporal y solo se inicia sesión después de aprobarlo en tu
        app de JChat.
      </p>
    </div>
  );
}
