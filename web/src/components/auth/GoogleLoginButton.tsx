"use client";

import { LoaderCircle } from "lucide-react";
import { sileo } from "sileo";
import { useState } from "react";

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null;
}

export function GoogleLoginButton() {
  const [isLoading, setIsLoading] = useState(false);

  async function startGoogleLogin() {
    setIsLoading(true);
    try {
      const response = await fetch("/api/auth/google/redirect", {
        cache: "no-store",
        signal: AbortSignal.timeout(15_000),
      });
      let result: unknown;
      try {
        result = await response.json();
      } catch (error) {
        if (error instanceof SyntaxError) {
          throw new Error("El servidor devolvió una respuesta inválida.");
        }
        throw error;
      }

      if (
        !response.ok ||
        !isRecord(result) ||
        result.success !== true ||
        typeof result.redirect_url !== "string"
      ) {
        const message =
          isRecord(result) && typeof result.message === "string"
            ? result.message
            : "No se pudo iniciar sesión con Google.";
        throw new Error(message);
      }

      const redirectUrl = new URL(result.redirect_url);
      if (
        redirectUrl.origin !== "https://accounts.google.com" ||
        redirectUrl.pathname !== "/o/oauth2/v2/auth"
      ) {
        throw new Error("La URL de inicio de sesión de Google no es válida.");
      }

      window.location.assign(redirectUrl.toString());
    } catch (error) {
      sileo.error({
        title: "No se pudo iniciar sesión con Google",
        description:
          error instanceof Error ? error.message : "Inténtalo de nuevo más tarde.",
      });
    } finally {
      setIsLoading(false);
    }
  }

  return (
    <button
      aria-busy={isLoading}
      className="flex h-13 w-full items-center justify-center gap-3 rounded-xl border border-slate-200 bg-white px-5 text-[15px] font-semibold text-slate-700 transition hover:border-slate-300 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-600 disabled:cursor-not-allowed disabled:opacity-70 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#d1d7db] dark:hover:border-[#46545d] dark:hover:bg-[#2a3942] dark:focus-visible:outline-[#00a884]"
      disabled={isLoading}
      onClick={() => void startGoogleLogin()}
      type="button"
    >
      {isLoading ? (
        <LoaderCircle aria-hidden="true" className="size-5 animate-spin" />
      ) : (
        <span
          aria-hidden="true"
          className="text-lg font-bold text-[#4285f4]"
        >
          G
        </span>
      )}
      {isLoading ? "Conectando con Google…" : "Continuar con Google"}
    </button>
  );
}
