"use client";

import Link from "next/link";
import Image from "next/image";
import { useEffect } from "react";
import { useTransitionRouter } from "next-view-transitions";
import {
  Archive,
  FileText,
  LockKeyhole,
  MessageCircle,
  MoreHorizontal,
  Phone,
  Plus,
  Search,
  Send,
  ShieldCheck,
  Sparkles,
  Users,
} from "lucide-react";
import type { AuthenticatedUser } from "../../types/auth";
import { LogoutButton } from "../layout/LogoutButton";
import { ThemeToggle } from "../theme/ThemeToggle";
import { getWebRealtimeClient } from "../../lib/realtime/WebRealtimeClient";

function getDisplayName(user: AuthenticatedUser) {
  return (
    [user.nombre, user.apellido].filter((part) => part?.trim()).join(" ") ||
    user.nombreUsuario
  );
}

function getInitials(name: string) {
  return name
    .split(/\s+/)
    .slice(0, 2)
    .map((part) => part.charAt(0))
    .join("")
    .toUpperCase();
}

export function ChatHome({ user }: Readonly<{ user: AuthenticatedUser }>) {
  const router = useTransitionRouter();

  useEffect(() => {
    const realtime = getWebRealtimeClient();
    void realtime.start().catch(() => {
      realtime.close();
    });
    const handleDeviceRevoked = () => {
      console.warn("[JChat session] Sesión revocada; iniciando cierre automático");
      realtime.close();
      void fetch("/api/auth/revocation/ack", {
        method: "POST",
        cache: "no-store",
      }).then((response) => {
        console.info("[JChat session] Confirmación de revocación enviada", {
          httpStatus: response.status,
        });
      }).catch((error) => {
        console.error("[JChat session] Confirmación de revocación falló", error);
      }).finally(() => {
        void fetch("/api/auth/logout", {
          method: "POST",
          cache: "no-store",
        }).finally(() => {
          console.info("[JChat session] Redirigiendo al login por sesión revocada");
          router.replace("/login?reason=session_revoked");
        });
      });
    };
    window.addEventListener("jchat:device-revoked", handleDeviceRevoked);
    return () => {
      window.removeEventListener("jchat:device-revoked", handleDeviceRevoked);
      realtime.close();
    };
  }, [router]);

  const displayName = getDisplayName(user);
  const initials = getInitials(displayName);
  const isAdmin = user.roles.includes("ROLE_ADMIN");

  return (
    <div className="flex h-[100dvh] min-h-[480px] overflow-hidden bg-[#f0f2f5] text-slate-900 dark:bg-[#0b141a] dark:text-[#e9edef]">
      <aside className="hidden w-[62px] shrink-0 flex-col items-center border-r border-slate-200 bg-white py-3 dark:border-[#26343b] dark:bg-[#202c33] sm:flex">
        <Link
          aria-label="Ir a chats"
          className="mb-5 flex size-10 items-center justify-center rounded-full shadow-lg shadow-black/20"
          href="/"
        >
          <Image
            alt="JChat"
            className="size-10 rounded-full"
            height={40}
            src="/img/logo.png"
            width={40}
          />
        </Link>

        <nav aria-label="Navegación principal" className="flex flex-col gap-2">
          <Link
            aria-current="page"
            aria-label="Chats"
            className="flex size-10 items-center justify-center rounded-full bg-emerald-50 text-emerald-700 dark:bg-[#374248] dark:text-[#e9edef]"
            href="/"
            title="Chats"
          >
            <MessageCircle aria-hidden="true" className="size-5" />
          </Link>
          <Link
            aria-label="Contactos"
            className="flex size-10 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white"
            href="/dashboard/contacts"
            title="Contactos"
          >
            <Users aria-hidden="true" className="size-5" />
          </Link>
          <Link
            aria-label="Archivos"
            className="flex size-10 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white"
            href="/dashboard/files"
            title="Archivos"
          >
            <Archive aria-hidden="true" className="size-5" />
          </Link>
        </nav>

        <div className="mt-auto flex flex-col items-center gap-3">
          {isAdmin && (
            <Link
              aria-label="Administración"
              className="flex size-10 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-emerald-700 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-[#00a884]"
              href="/admin"
              title="Administración"
            >
              <ShieldCheck aria-hidden="true" className="size-5" />
            </Link>
          )}
          <div
            aria-label={displayName}
            className="flex size-9 items-center justify-center rounded-full bg-emerald-100 text-xs font-semibold text-emerald-800 ring-1 ring-emerald-200 dark:bg-[#005c4b] dark:text-[#d9fdd3] dark:ring-white/10"
            title={`${displayName} · ${user.correo}`}
          >
            {initials}
          </div>
          <LogoutButton className="flex size-9 items-center justify-center rounded-full text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 disabled:opacity-60 dark:text-[#aebac1] dark:hover:bg-[#374248] dark:hover:text-white" />
        </div>
      </aside>

      <div className="flex min-w-0 flex-1">
        <section
          aria-label="Conversaciones"
          className="flex w-full min-w-0 flex-col border-r border-slate-200 bg-white sm:w-[360px] sm:shrink-0 lg:w-[420px] dark:border-[#26343b] dark:bg-[#111b21]"
        >
          <header className="flex h-16 shrink-0 items-center justify-between px-5">
            <Link
              aria-label="JChat, chats"
              className="flex items-center"
              href="/"
            >
              <Image
                alt="JChat"
                className="size-9 rounded-lg"
                height={36}
                src="/img/logo.png"
                width={36}
              />
            </Link>
            <div className="flex items-center gap-2">
              {isAdmin && (
                <Link
                  className="inline-flex h-9 items-center gap-1.5 rounded-full bg-slate-100 px-3 text-xs font-medium text-slate-700 transition hover:bg-slate-200 hover:text-slate-950 dark:bg-[#202c33] dark:text-[#d1d7db] dark:hover:bg-[#2a3942] dark:hover:text-white"
                  href="/admin"
                >
                  <ShieldCheck aria-hidden="true" className="size-4 text-emerald-600 dark:text-[#00a884]" />
                  <span className="hidden md:inline">Admin</span>
                </Link>
              )}
              <ThemeToggle />
              <Link
                aria-label="Iniciar un chat"
                className="flex size-9 items-center justify-center rounded-full bg-[#00a884] text-[#062e25] transition hover:bg-[#06cf9c]"
                href="/dashboard/contacts"
                title="Iniciar un chat"
              >
                <Plus aria-hidden="true" className="size-5" />
              </Link>
              <span
                aria-hidden="true"
                className="flex size-9 items-center justify-center rounded-full text-slate-500 dark:text-[#aebac1]"
              >
                <MoreHorizontal aria-hidden="true" className="size-5" />
              </span>
            </div>
          </header>

          <div className="px-3 pb-3">
            <label className="flex h-[38px] items-center gap-3 rounded-lg bg-slate-100 px-3.5 text-slate-500 dark:bg-[#202c33] dark:text-[#8696a0]">
              <Search aria-hidden="true" className="size-4 shrink-0" />
              <input
                aria-label="Buscar conversación"
                className="w-full bg-transparent text-[13px] text-slate-800 outline-none placeholder:text-slate-500 disabled:cursor-not-allowed dark:text-[#e9edef] dark:placeholder:text-[#8696a0]"
                disabled
                placeholder="Buscar un chat o iniciar uno nuevo"
                type="search"
              />
            </label>
          </div>

          <div className="flex items-center gap-2 overflow-x-auto px-3 pb-3">
            <span className="shrink-0 rounded-full bg-emerald-100 px-3.5 py-1.5 text-xs font-medium text-emerald-800 dark:bg-[#005c4b] dark:text-[#d9fdd3]">
              Todos
            </span>
            <span className="shrink-0 rounded-full border border-slate-200 px-3.5 py-1.5 text-xs text-slate-500 dark:border-[#374248] dark:text-[#aebac1]">
              No leídos
            </span>
            <span className="shrink-0 rounded-full border border-slate-200 px-3.5 py-1.5 text-xs text-slate-500 dark:border-[#374248] dark:text-[#aebac1]">
              Favoritos
            </span>
          </div>

          <div className="flex min-h-0 flex-1 flex-col items-center justify-center border-t border-slate-200 px-7 text-center dark:border-[#26343b]">
            <div className="mb-4 flex size-14 items-center justify-center rounded-full bg-emerald-50 text-emerald-700 dark:bg-[#202c33] dark:text-[#00a884]">
              <MessageCircle aria-hidden="true" className="size-6" strokeWidth={1.7} />
            </div>
            <h1 className="text-sm font-medium text-slate-900 dark:text-[#e9edef]">
              Tus chats aparecerán aquí
            </h1>
            <p className="mt-2 max-w-[250px] text-xs leading-5 text-slate-500 dark:text-[#8696a0]">
              Todavía no tienes conversaciones. Busca un contacto para empezar.
            </p>
            <Link
              className="mt-4 inline-flex h-9 items-center gap-2 rounded-full bg-emerald-600 px-4 text-xs font-semibold text-white transition hover:bg-emerald-700 dark:bg-[#00a884] dark:text-[#062e25] dark:hover:bg-[#06cf9c]"
              href="/dashboard/contacts"
            >
              <Users aria-hidden="true" className="size-4" />
              Ver contactos
            </Link>
          </div>

          <div className="hidden items-center justify-center gap-2 border-t border-slate-200 px-3 py-3 text-[11px] text-slate-500 dark:border-[#26343b] dark:text-[#8696a0] lg:flex">
            <LockKeyhole aria-hidden="true" className="size-3.5" />
            Tus mensajes personales son privados
          </div>

          <nav
            aria-label="Accesos rápidos"
            className="flex shrink-0 items-center justify-around border-t border-slate-200 bg-slate-50 px-2 py-2 dark:border-[#26343b] dark:bg-[#202c33] sm:hidden"
          >
            <Link className="flex flex-col items-center gap-1 px-4 py-1 text-emerald-700 dark:text-[#00a884]" href="/">
              <MessageCircle aria-hidden="true" className="size-5" />
              <span className="text-[10px] font-medium">Chats</span>
            </Link>
            <Link className="flex flex-col items-center gap-1 px-4 py-1 text-slate-500 dark:text-[#aebac1]" href="/dashboard/contacts">
              <Users aria-hidden="true" className="size-5" />
              <span className="text-[10px] font-medium">Contactos</span>
            </Link>
            <Link className="flex flex-col items-center gap-1 px-4 py-1 text-slate-500 dark:text-[#aebac1]" href="/dashboard/files">
              <Archive aria-hidden="true" className="size-5" />
              <span className="text-[10px] font-medium">Archivos</span>
            </Link>
            {isAdmin && (
              <Link className="flex flex-col items-center gap-1 px-4 py-1 text-slate-500 dark:text-[#aebac1]" href="/admin">
                <ShieldCheck aria-hidden="true" className="size-5" />
                <span className="text-[10px] font-medium">Admin</span>
              </Link>
            )}
          </nav>
        </section>

        <section
          aria-label="Área de conversación"
          className="relative hidden min-w-0 flex-1 flex-col overflow-hidden bg-[#f0f2f5] sm:flex dark:bg-[#0b141a]"
        >
          <div className="pointer-events-none absolute inset-0 opacity-[0.08] [background-image:radial-gradient(#64748b_0.7px,transparent_0.7px)] [background-size:22px_22px] dark:opacity-[0.12] dark:[background-image:radial-gradient(#91a4ad_0.7px,transparent_0.7px)]" />
          <div className="relative flex h-full flex-col items-center justify-center px-6 text-center">
            <div className="w-full max-w-[370px] rounded-3xl border border-slate-200 bg-white px-7 py-8 shadow-2xl shadow-slate-900/10 dark:border-[#26343b] dark:bg-[#111b21] dark:shadow-black/20">
              <div className="mx-auto mb-6 flex size-[76px] items-center justify-center rounded-[26px] bg-emerald-50 text-emerald-700 dark:bg-[#202c33] dark:text-[#00a884]">
                <MessageCircle aria-hidden="true" className="size-9" strokeWidth={1.5} />
              </div>
              <h2 className="text-xl font-medium tracking-tight text-slate-900 dark:text-[#e9edef]">
                Tus conversaciones, más cerca
              </h2>
              <p className="mx-auto mt-3 max-w-[290px] text-sm leading-6 text-slate-500 dark:text-[#8696a0]">
                Selecciona un chat para continuar o inicia una conversación con
                alguien de tus contactos.
              </p>
              <Link
                className="mt-6 inline-flex h-10 items-center gap-2 rounded-full bg-emerald-600 px-5 text-sm font-semibold text-white transition hover:bg-emerald-700 dark:bg-[#00a884] dark:text-[#062e25] dark:hover:bg-[#06cf9c]"
                href="/dashboard/contacts"
              >
                <Send aria-hidden="true" className="size-4" />
                Iniciar conversación
              </Link>
            </div>

            <div className="mt-7 flex flex-wrap items-start justify-center gap-3">
              <Link
                className="group flex w-[112px] flex-col items-center gap-2 text-center"
                href="/dashboard/files"
              >
                <span className="flex size-12 items-center justify-center rounded-full bg-slate-100 text-slate-600 transition group-hover:bg-slate-200 group-hover:text-slate-900 dark:bg-[#202c33] dark:text-[#d1d7db] dark:group-hover:bg-[#2a3942] dark:group-hover:text-white">
                  <FileText aria-hidden="true" className="size-5" />
                </span>
                <span className="text-[11px] text-slate-500 dark:text-[#aebac1]">Compartir archivos</span>
              </Link>
              <Link
                className="group flex w-[112px] flex-col items-center gap-2 text-center"
                href="/dashboard/contacts"
              >
                <span className="flex size-12 items-center justify-center rounded-full bg-slate-100 text-slate-600 transition group-hover:bg-slate-200 group-hover:text-slate-900 dark:bg-[#202c33] dark:text-[#d1d7db] dark:group-hover:bg-[#2a3942] dark:group-hover:text-white">
                  <Users aria-hidden="true" className="size-5" />
                </span>
                <span className="text-[11px] text-slate-500 dark:text-[#aebac1]">Añadir contacto</span>
              </Link>
              <div className="flex w-[112px] flex-col items-center gap-2 text-center">
                <span className="flex size-12 items-center justify-center rounded-full bg-slate-100 text-slate-400 dark:bg-[#202c33] dark:text-[#8696a0]">
                  <Phone aria-hidden="true" className="size-5" />
                </span>
                <span className="text-[11px] text-slate-400 dark:text-[#8696a0]">Llamadas próximamente</span>
              </div>
              <div className="flex w-[112px] flex-col items-center gap-2 text-center">
                <span className="flex size-12 items-center justify-center rounded-full bg-slate-100 text-slate-400 dark:bg-[#202c33] dark:text-[#8696a0]">
                  <Sparkles aria-hidden="true" className="size-5" />
                </span>
                <span className="text-[11px] text-slate-400 dark:text-[#8696a0]">Más funciones pronto</span>
              </div>
            </div>

            <footer className="absolute bottom-5 flex items-center gap-2 text-[11px] text-slate-400 dark:text-[#667781]">
              <LockKeyhole aria-hidden="true" className="size-3.5" />
              JChat · Conversaciones que se sienten cerca
            </footer>
          </div>
        </section>
      </div>
    </div>
  );
}
