"use client";

import { sileo } from "sileo";
import { useState } from "react";
import { useTransitionRouter } from "next-view-transitions";
import { getWebRealtimeClient } from "../../lib/realtime/WebRealtimeClient";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

export function LogoutButton({ className }: Readonly<{ className: string }>) {
  const router = useTransitionRouter();
  const [isLoggingOut, setIsLoggingOut] = useState(false);

  async function handleLogout() {
    setIsLoggingOut(true);
    getWebRealtimeClient().close();
    try {
      const response = await fetch("/api/auth/logout", {
        method: "POST",
        cache: "no-store",
      });
      const responseText = await response.text();
      let result: unknown;
      try {
        result = JSON.parse(responseText);
      } catch (error) {
        if (error instanceof SyntaxError) {
          result = responseText;
        } else {
          throw error;
        }
      }

      if (
        !response.ok ||
        !isRecord(result) ||
        result.success !== true ||
        typeof result.message !== "string"
      ) {
        const message =
          isRecord(result) && typeof result.message === "string"
            ? result.message
            : typeof result === "string"
              ? result
              : JSON.stringify(result) ||
                response.statusText ||
                String(response.status);
        sileo.error({ title: message });
        return;
      }

      router.replace("/login");
    } catch (error) {
      sileo.error({
        title: error instanceof Error ? error.message : String(error),
      });
    } finally {
      setIsLoggingOut(false);
    }
  }

  return (
    <button
      aria-label="Cerrar sesión"
      className={className}
      disabled={isLoggingOut}
      onClick={() => void handleLogout()}
      title={isLoggingOut ? "Cerrando sesión" : "Cerrar sesión"}
      type="button"
    >
      <svg
        aria-hidden="true"
        className="size-5"
        fill="none"
        stroke="currentColor"
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth="2"
        viewBox="0 0 24 24"
      >
        <path d="M10 17l5-5-5-5" />
        <path d="M15 12H3" />
        <path d="M15 3h4a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2h-4" />
      </svg>
    </button>
  );
}
