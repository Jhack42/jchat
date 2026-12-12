"use client";

import Link from "next/link";
import {
  LayoutDashboard,
  Menu,
  MessageCircle,
} from "lucide-react";
import type { AuthenticatedUser } from "../../types/auth";
import { LogoutButton } from "./LogoutButton";
import { ThemeToggle } from "../theme/ThemeToggle";

type HeaderProps = {
  currentPage: string;
  onNavigate: () => void;
  onToggleSidebar: () => void;
  user: AuthenticatedUser;
};

export function Header({
  currentPage,
  onNavigate,
  onToggleSidebar,
  user,
}: HeaderProps) {
  const fullName =
    [user.nombre, user.apellido].filter((part) => part?.trim()).join(" ") ||
    user.nombreUsuario;
  const initials = fullName
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part.charAt(0))
    .join("")
    .toUpperCase();

  return (
    <header className="fixed left-0 right-0 top-0 z-50 flex h-14 items-center gap-2 border-b border-slate-200/80 bg-white/95 px-2 backdrop-blur-xl dark:border-[#26343b] dark:bg-[#111b21]/95 sm:gap-3 sm:px-4 lg:px-6">
      <div className="flex shrink-0 items-center gap-2 sm:gap-3">
        <button
          aria-label="Abrir o contraer menú"
          className="rounded-full p-2 text-slate-600 transition hover:bg-slate-100 active:scale-95 dark:text-[#aebac1] dark:hover:bg-[#202c33]"
          onClick={onToggleSidebar}
          type="button"
        >
          <Menu aria-hidden="true" className="size-5" />
        </button>
        <Link
          className="flex items-center gap-2"
          href="/"
          onClick={onNavigate}
        >
          <span className="flex size-8 items-center justify-center rounded-lg bg-indigo-600 text-white">
            <MessageCircle aria-hidden="true" className="size-5" />
          </span>
          <span className="hidden text-lg font-bold tracking-tight text-slate-950 dark:text-[#e9edef] sm:block">
            JChat<span className="text-indigo-600">.</span>
          </span>
        </Link>
      </div>

      <div className="ml-1 min-w-0 flex-1 sm:ml-4">
        <p className="truncate text-sm font-semibold text-slate-800 dark:text-[#e9edef]">
          {currentPage}
        </p>
        <p className="hidden text-[11px] text-slate-400 dark:text-[#8696a0] sm:block">
          Espacio de trabajo
        </p>
      </div>

      <div className="flex shrink-0 items-center gap-2 sm:gap-3">
        <ThemeToggle />
        {user.roles.includes("ROLE_ADMIN") && (
          <Link
            className="inline-flex h-9 items-center gap-2 rounded-xl border border-indigo-100 bg-indigo-50 px-3 text-xs font-semibold text-indigo-700 transition hover:border-indigo-200 hover:bg-indigo-100 dark:border-[#374248] dark:bg-[#202c33] dark:text-[#d1d7db] dark:hover:bg-[#2a3942] sm:text-sm"
            href="/admin"
            onClick={onNavigate}
          >
            <LayoutDashboard aria-hidden="true" className="size-4" />
            <span className="hidden sm:inline">Administración</span>
            <span className="sm:hidden">Admin</span>
          </Link>
        )}
        <div className="flex size-9 items-center justify-center rounded-full bg-gradient-to-br from-indigo-500 to-violet-600 text-xs font-bold text-white ring-2 ring-indigo-50 dark:ring-[#26343b]">
          {initials}
        </div>
        <div className="hidden min-w-0 sm:block">
          <p className="max-w-40 truncate text-xs font-semibold text-slate-800 dark:text-[#e9edef]">
            {fullName}
          </p>
          <p className="max-w-40 truncate text-[11px] text-slate-500 dark:text-[#8696a0]">
            {user.correo}
          </p>
        </div>
        <LogoutButton className="ml-1 rounded-full p-2 text-slate-500 transition hover:bg-rose-50 hover:text-rose-700 disabled:opacity-60 dark:text-[#aebac1] dark:hover:bg-rose-950/50 dark:hover:text-rose-300" />
      </div>
    </header>
  );
}
