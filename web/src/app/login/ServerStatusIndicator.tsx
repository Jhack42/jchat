"use client";

import { LoaderCircle, Wifi, WifiOff } from "lucide-react";
import { useEffect, useState } from "react";

type ConnectionStatus = "checking" | "connected" | "disconnected";

function isConnectionResponse(value: unknown): value is { connected: boolean } {
  return (
    typeof value === "object" &&
    value !== null &&
    "connected" in value &&
    typeof value.connected === "boolean"
  );
}

export function ServerStatusIndicator() {
  const [status, setStatus] = useState<ConnectionStatus>("checking");

  useEffect(() => {
    let isMounted = true;

    async function checkConnection() {
      try {
        const response = await fetch("/api/status", {
          cache: "no-store",
          signal: AbortSignal.timeout(5000),
        });
        const result: unknown = await response.json();

        if (isMounted) {
          setStatus(
            response.ok &&
              isConnectionResponse(result) &&
              result.connected
              ? "connected"
              : "disconnected",
          );
        }
      } catch {
        if (isMounted) {
          setStatus("disconnected");
        }
      }
    }

    void checkConnection();
    const intervalId = window.setInterval(() => {
      void checkConnection();
    }, 30_000);

    return () => {
      isMounted = false;
      window.clearInterval(intervalId);
    };
  }, []);

  const isConnected = status === "connected";
  const isChecking = status === "checking";
  const label = isChecking
    ? "Comprobando servidor"
    : isConnected
      ? "Servidor conectado"
      : "Sin conexión al servidor";

  return (
    <div
      role="status"
      aria-live="polite"
      aria-label={label}
      title={label}
      className={`fixed right-5 top-5 z-20 flex items-center gap-2 rounded-full border px-3 py-2 text-xs font-medium shadow-sm backdrop-blur ${
        isConnected
          ? "border-emerald-200 bg-emerald-50/95 text-emerald-700"
          : "border-orange-200 bg-orange-50/95 text-orange-700"
      }`}
    >
      {isChecking ? (
        <LoaderCircle aria-hidden="true" className="size-4 animate-spin" />
      ) : isConnected ? (
        <Wifi aria-hidden="true" className="size-4" />
      ) : (
        <WifiOff aria-hidden="true" className="size-4" />
      )}
      <span className="hidden sm:inline">{label}</span>
    </div>
  );
}
