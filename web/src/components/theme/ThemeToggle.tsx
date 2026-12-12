"use client";

import { Moon, Sun } from "lucide-react";
import { useTheme } from "next-themes";
import { useSyncExternalStore } from "react";

const subscribe = () => () => {};
const getClientSnapshot = () => true;
const getServerSnapshot = () => false;

export function ThemeToggle() {
  const { resolvedTheme, setTheme } = useTheme();
  const mounted = useSyncExternalStore(
    subscribe,
    getClientSnapshot,
    getServerSnapshot,
  );
  const isDark = resolvedTheme === "dark";

  return (
    <button
      aria-label={
        mounted
          ? isDark
            ? "Cambiar a tema claro"
            : "Cambiar a tema oscuro"
          : "Cambiar tema"
      }
      className="flex size-9 items-center justify-center rounded-full border border-slate-200 bg-white text-slate-600 transition hover:bg-slate-100 disabled:cursor-wait dark:border-[#374248] dark:bg-[#202c33] dark:text-[#aebac1] dark:hover:bg-[#2a3942]"
      disabled={!mounted}
      onClick={() => setTheme(isDark ? "light" : "dark")}
      title={
        mounted
          ? isDark
            ? "Cambiar a tema claro"
            : "Cambiar a tema oscuro"
          : "Cambiar tema"
      }
      type="button"
    >
      {mounted ? (
        isDark ? (
          <Sun aria-hidden="true" className="size-[18px]" />
        ) : (
          <Moon aria-hidden="true" className="size-[18px]" />
        )
      ) : (
        <span aria-hidden="true" className="size-[18px]" />
      )}
    </button>
  );
}
