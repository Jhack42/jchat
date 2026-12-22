"use client";

import { usePathname } from "next/navigation";
import { useEffect, useState, type ReactNode } from "react";
import type { AuthenticatedUser } from "../../types/auth";
import { Header } from "./Header";
import { Sidebar } from "./Sidebar";

const pageTitles: Record<string, string> = {
  "/": "Inicio",
  "/admin": "Administración",
  "/dashboard/messages": "Conversaciones",
  "/dashboard/contacts": "Contactos",
  "/dashboard/files": "Archivos",
  "/dashboard/settings": "Configuración",
  "/dashboard/settings/google": "Acceso con Google",
  "/admin/user": "Usuarios",
  "/admin/realtime": "Conexiones Realtime",
  "/admin/settings/smtp": "Configuración SMTP",
  "/admin/settings/google": "Acceso con Google",
  "/admin/settings/qr": "Acceso con QR",
  "/admin/settings/server-profile": "Perfil del servidor",
  "/admin/confederados": "Servidores confederados",
};

export function AppShell({
  user,
  children,
}: Readonly<{ user: AuthenticatedUser; children: ReactNode }>) {
  const pathname = usePathname();
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [isDesktop, setIsDesktop] = useState(false);
  const [profileOverride, setProfileOverride] = useState<{
    sourceUser: AuthenticatedUser;
    username?: string;
    picture?: string | null;
  } | null>(null);
  const isDrawerMode = !isDesktop;
  const currentUser = profileOverride?.sourceUser === user
    ? {
      ...user,
      ...(profileOverride.username !== undefined
        ? { nombreUsuario: profileOverride.username }
        : {}),
      ...(profileOverride.picture !== undefined ? { picture: profileOverride.picture } : {}),
    }
    : user;

  useEffect(() => {
    const handleProfileUpdate = (event: Event) => {
      const update = (event as CustomEvent<{
        username?: string;
        picture?: string | null;
      }>).detail;
      if (!update || (update.username === undefined && update.picture === undefined)) return;
      setProfileOverride((current) => {
        const base = current?.sourceUser === user
          ? current
          : { sourceUser: user };
        return {
          ...base,
          ...(typeof update.username === "string" ? { username: update.username } : {}),
          ...(update.picture !== undefined ? { picture: update.picture } : {}),
        };
      });
    };
    window.addEventListener("jchat:own-profile-updated", handleProfileUpdate);
    return () => window.removeEventListener("jchat:own-profile-updated", handleProfileUpdate);
  }, [user]);

  useEffect(() => {
    const media = window.matchMedia("(min-width: 1024px)");
    const applyViewport = () => {
      setIsDesktop(media.matches);
      setSidebarOpen(media.matches);
    };

    applyViewport();
    media.addEventListener("change", applyViewport);
    return () => media.removeEventListener("change", applyViewport);
  }, []);

  useEffect(() => {
    if (!sidebarOpen || !isDrawerMode) return;

    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    return () => {
      document.body.style.overflow = previousOverflow;
    };
  }, [sidebarOpen, isDrawerMode]);

  const currentPage = pageTitles[pathname] ?? "JChat";

  return (
    <>
      <Header
        currentPage={currentPage}
        onNavigate={() => {
          if (isDrawerMode) setSidebarOpen(false);
        }}
        onToggleSidebar={() => setSidebarOpen((open) => !open)}
        user={currentUser}
      />
      <Sidebar
        drawerMode={isDrawerMode}
        isAdmin={user.roles.includes("ROLE_ADMIN")}
        isOpen={sidebarOpen}
        onNavigate={() => {
          if (isDrawerMode) setSidebarOpen(false);
        }}
        pathname={pathname}
      />
      {isDrawerMode && (
        <button
          aria-label="Cerrar barra lateral"
          className={`fixed inset-0 top-14 z-30 bg-black/55 transition-opacity duration-300 ${
            sidebarOpen
              ? "pointer-events-auto opacity-100"
              : "pointer-events-none opacity-0"
          }`}
          onClick={() => setSidebarOpen(false)}
          type="button"
        />
      )}
      <main
        className={`mt-14 min-h-[calc(100vh-56px)] transition-[margin] duration-200 ${
          isDesktop ? (sidebarOpen ? "ml-64" : "ml-16") : ""
        }`}
      >
        {children}
      </main>
    </>
  );
}
