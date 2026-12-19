"use client";

import { useEffect, useRef, useState } from "react";
import { LoaderCircle, RefreshCw } from "lucide-react";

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

function qrLogPrefix(challengeId: string): string {
  return `[QR:${challengeId.slice(0, 8)}]`;
}

export function QrLoginPanel() {
  const qrContainerRef = useRef<HTMLDivElement>(null);
  const startRequestRef = useRef(0);
  const [challenge, setChallenge] = useState<QrChallenge | null>(null);
  const [status, setStatus] = useState<"loading" | "pending" | "approved" | "rejected" | "expired">("loading");
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const [generation, setGeneration] = useState(0);
  const [secondsRemaining, setSecondsRemaining] = useState(0);

  useEffect(() => {
    let active = true;
    const requestId = ++startRequestRef.current;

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
          if (response.status === 409 && active && requestId === startRequestRef.current) {
            setStatus("loading");
            setGeneration((value) => value + 1);
            return;
          }
          if ([401, 404, 410].includes(response.status)) {
            if (active && requestId === startRequestRef.current) {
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

        if (!active || requestId !== startRequestRef.current) return;
        setChallenge({
          challengeId: result.challengeId,
          secret: result.secret,
          expiresAt: result.expiresAt,
        });
        setStatus("pending");
        setSecondsRemaining(Math.max(0, result.expiresAt - Math.floor(Date.now() / 1000)));
      } catch (error) {
        if (!active || requestId !== startRequestRef.current) return;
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
    if (!challenge || status !== "pending") return;

    const updateCountdown = () => {
      const remaining = Math.max(
        0,
        challenge.expiresAt - Math.floor(Date.now() / 1000),
      );
      setSecondsRemaining(remaining);
      if (remaining === 0) {
        setStatus("expired");
        setErrorMessage(null);
        setGeneration((value) => value + 1);
      }
    };

    updateCountdown();
    const timer = setInterval(updateCountdown, 1000);
    return () => clearInterval(timer);
  }, [challenge, status]);

  useEffect(() => {
    const currentChallenge = challenge;
    if (!currentChallenge || status !== "pending") return;
    const challengeId = currentChallenge.challengeId;
    let active = true;
    let timer: ReturnType<typeof setTimeout>;

    async function waitForSession(): Promise<boolean> {
      for (let attempt = 0; attempt < 20; attempt += 1) {
        try {
          console.info(
            `${qrLogPrefix(challengeId)} comprobando cookie de sesión`,
            { attempt: attempt + 1 },
          );
          const response = await fetch("/api/auth/check", {
            cache: "no-store",
            credentials: "same-origin",
            signal: AbortSignal.timeout(2_000),
          });
          const result: unknown = await response.json();
          console.info(
            `${qrLogPrefix(challengeId)} respuesta /api/auth/check`,
            {
              httpStatus: response.status,
              authenticated: isRecord(result) ? result.authenticated : undefined,
            },
          );
          if (
            response.ok
            && isRecord(result)
            && result.authenticated === true
          ) {
            return true;
          }
        } catch (error) {
          console.warn(
            `${qrLogPrefix(challengeId)} fallo al comprobar sesión`,
            error instanceof Error ? error.message : error,
          );
        }
        await new Promise((resolve) => setTimeout(resolve, 250));
      }
      console.warn(`${qrLogPrefix(challengeId)} sesión no confirmada tras los reintentos`);
      return false;
    }

    async function poll() {
      try {
        const response = await fetch("/api/auth/qr/status", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ challengeId }),
          credentials: "same-origin",
          cache: "no-store",
        });
        const result = await readResult(response);
        console.info(
          `${qrLogPrefix(challengeId)} respuesta /api/auth/qr/status`,
          {
            httpStatus: response.status,
            status: result.status,
            message: result.message,
          },
        );
        if (!response.ok) {
          if ([401, 404, 410].includes(response.status) && active) {
            setStatus("expired");
            setErrorMessage(
              typeof result.message === "string"
                ? result.message
                : "El código QR expiró. Genera uno nuevo para continuar.",
            );
            return;
          }
          if (response.status >= 500 && active) {
            console.warn(
              `${qrLogPrefix(challengeId)} estado QR temporalmente no disponible`,
              { httpStatus: response.status, message: result.message },
            );
            setErrorMessage(
              typeof result.message === "string"
                ? result.message
                : "El servidor está tardando en responder. Reintentando…",
            );
            timer = setTimeout(() => void poll(), 3000);
            return;
          }
          throw new Error(
            typeof result.message === "string"
              ? result.message
              : response.statusText || String(response.status),
          );
        }

        if (result.status === "APPROVED") {
          console.info(`${qrLogPrefix(challengeId)} estado APPROVED recibido`);
          let exchangeResponse: Response | null = null;
          let exchangeResult: ApiResult | null = null;
          let exchangeErrorMessage = "No se pudo completar el inicio de sesión.";

          for (let attempt = 0; attempt < 2; attempt += 1) {
            console.info(
              `${qrLogPrefix(challengeId)} iniciando intercambio`,
              { attempt: attempt + 1 },
            );
            const exchangeController = new AbortController();
            const exchangeTimeout = setTimeout(
              () => exchangeController.abort(),
              12_000,
            );
            try {
              exchangeResponse = await fetch("/api/auth/qr/exchange", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ challengeId }),
                credentials: "same-origin",
                cache: "no-store",
                signal: exchangeController.signal,
              });
              exchangeResult = await readResult(exchangeResponse);
              console.info(
                `${qrLogPrefix(challengeId)} respuesta de intercambio`,
                {
                  attempt: attempt + 1,
                  httpStatus: exchangeResponse.status,
                  success: exchangeResult.success,
                  message: exchangeResult.message,
                },
              );
            } catch (exchangeError) {
              console.warn(
                `${qrLogPrefix(challengeId)} error en intercambio`,
                exchangeError instanceof Error ? exchangeError.message : exchangeError,
              );
              exchangeErrorMessage =
                exchangeError instanceof Error && exchangeError.name === "AbortError"
                  ? "El intercambio tardó demasiado. Reintentando…"
                  : "No se pudo completar el inicio de sesión. Reintentando…";
              clearTimeout(exchangeTimeout);
              await new Promise((resolve) => setTimeout(resolve, 500));
              continue;
            }
            clearTimeout(exchangeTimeout);

            if (exchangeResponse.ok && exchangeResult.success === true) {
              break;
            }

            exchangeErrorMessage =
              typeof exchangeResult.message === "string"
                ? exchangeResult.message
                : exchangeResponse.statusText || String(exchangeResponse.status);
            if (exchangeResponse.status < 500) {
              break;
            }
            await new Promise((resolve) => setTimeout(resolve, 500));
          }

          if (
            !exchangeResponse
            || !exchangeResponse.ok
            || exchangeResult?.success !== true
          ) {
            if (active) {
              setStatus("expired");
              setErrorMessage(exchangeErrorMessage);
            }
            return;
          }

          if (active) {
            setStatus("approved");
            setErrorMessage(null);
            console.info(`${qrLogPrefix(challengeId)} esperando activación de sesión`);
            if (await waitForSession()) {
              console.info(`${qrLogPrefix(challengeId)} sesión confirmada; navegando a /`);
              window.location.replace("/");
            } else {
              console.warn(
                `${qrLogPrefix(challengeId)} sesión creada pero /api/auth/check no confirmó; navegando como fallback`,
              );
              window.location.replace("/");
            }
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

        if (result.status === "REJECTED") {
          if (active) {
            setStatus("rejected");
            setErrorMessage("El inicio de sesión fue rechazado desde el dispositivo móvil.");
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

        if (active) setErrorMessage(null);
        timer = setTimeout(() => void poll(), 1800);
      } catch (error) {
        if (!active) return;
        console.error(
          `${qrLogPrefix(challengeId)} error en sondeo QR`,
          error instanceof Error ? error.message : error,
        );
        setErrorMessage(error instanceof Error ? error.message : String(error));
        timer = setTimeout(() => void poll(), 3000);
      }
    }

    timer = setTimeout(() => void poll(), 1500);
    return () => {
      active = false;
      clearTimeout(timer);
    };
  }, [challenge, status]);

  return (
    <div className="flex flex-col items-center text-center">
      <p className="max-w-sm text-sm leading-6 text-slate-500 dark:text-[#aebac1]">
        Abre JChat en tu teléfono, entra en <strong>Dispositivos vinculados</strong>{" "}
        y escanea este código para aprobar el acceso.
      </p>

      <div className="relative mt-5 flex size-[264px] items-center justify-center rounded-3xl border border-slate-200 bg-white p-3 shadow-sm dark:border-[#374248]">
        <div aria-label="Código QR de inicio de sesión" ref={qrContainerRef} />
        {status === "loading" && (
          <div className="absolute inset-0 flex items-center justify-center rounded-3xl bg-white/90">
            <LoaderCircle aria-label="Generando código QR" className="size-8 animate-spin text-indigo-600" />
          </div>
        )}
      </div>

      {status === "pending" && (
        <p aria-live="polite" className="mt-3 text-xs font-medium text-slate-500 dark:text-[#8696a0]">
          Esperando aprobación · código renovado en {secondsRemaining}s
        </p>
      )}
      {status === "approved" && (
        <p aria-live="polite" className="mt-3 inline-flex items-center gap-2 text-sm font-medium text-emerald-600">
          <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
          Inicio aprobado, entrando…
        </p>
      )}
      {status === "rejected" && (
        <p aria-live="polite" className="mt-3 text-sm font-medium text-amber-600">
          Inicio rechazado desde tu dispositivo móvil
        </p>
      )}

      {errorMessage && (
        <p aria-live="polite" className="mt-4 max-w-sm text-sm text-rose-600">
          {errorMessage}
        </p>
      )}
      {(status === "expired" || status === "rejected") && (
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
