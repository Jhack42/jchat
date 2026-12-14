"use client";

import Link from "next/link";
import {
  Fingerprint,
  HardDriveDownload,
  LayoutDashboard,
  Network,
  QrCode,
  Radio,
  Server,
  Settings,
  Users,
  type LucideIcon,
} from "lucide-react";

type NavigationLink = {
  label: string;
  href: string;
  icon: LucideIcon;
};

const sections: Array<{ title: string; links: NavigationLink[] }> = [
  {
    title: "Principal",
    links: [{ label: "Inicio", href: "/", icon: LayoutDashboard }],
  },
];

type SidebarProps = {
  isOpen: boolean;
  drawerMode: boolean;
  isAdmin: boolean;
  onNavigate: () => void;
  pathname: string;
};

export function Sidebar({
  isOpen,
  drawerMode,
  isAdmin,
  onNavigate,
  pathname,
}: SidebarProps) {
  const width = drawerMode
    ? "w-64"
    : isOpen
      ? "w-64"
      : "w-16";
  const visibility = drawerMode
    ? isOpen
      ? "translate-x-0"
      : "-translate-x-full pointer-events-none"
    : "translate-x-0";
  const collapsed = !drawerMode && !isOpen;
  const visibleSections = isAdmin
    ? [
        ...sections,
        {
          title: "Administración",
          links: [
            { label: "Usuarios", href: "/admin/user", icon: Users },
            { label: "Conexiones Realtime", href: "/admin/realtime", icon: Radio },
            { label: "Configuración SMTP", href: "/admin/settings/smtp", icon: Settings },
            { label: "Acceso con Google", href: "/admin/settings/google", icon: Fingerprint },
            { label: "Acceso con QR", href: "/admin/settings/qr", icon: QrCode },
            { label: "Perfil del servidor", href: "/admin/settings/server-profile", icon: Server },
            { label: "Servidores confederados", href: "/admin/confederados", icon: Network },
            { label: "Respaldo de configuración", href: "/admin/settings/backup", icon: HardDriveDownload },
          ],
        },
      ]
    : sections;

  return (
    <aside
      className={`fixed left-0 top-14 z-40 h-[calc(100vh-56px)] overflow-y-auto border-r border-slate-200/80 bg-white transition-all duration-200 dark:border-[#26343b] dark:bg-[#111b21] ${width} ${visibility}`}
    >
      {visibleSections.map((section) => (
        <div className="border-b border-slate-100 py-2.5 dark:border-[#26343b]" key={section.title}>
          {!collapsed && (
            <h2 className="mb-1 px-5 pt-1 text-[11px] font-bold uppercase tracking-[0.16em] text-slate-400 dark:text-[#8696a0]">
              {section.title}
            </h2>
          )}
          <nav aria-label={section.title} className="space-y-0.5 px-2">
            {section.links.map(({ label, href, icon: Icon }) => {
              const active =
                href === "/" || href === "/dashboard/settings"
                  ? pathname === href
                  : pathname === href || pathname.startsWith(`${href}/`);

              return (
                <Link
                  aria-current={active ? "page" : undefined}
                  className={`flex items-center rounded-xl py-2.5 transition-colors ${
                    collapsed
                      ? "justify-center px-0"
                      : "gap-3 px-3"
                  } ${
                    active
                      ? "bg-indigo-50 font-semibold text-indigo-700 dark:bg-[#202c33] dark:text-[#00a884]"
                      : "text-slate-600 hover:bg-slate-100 hover:text-slate-950 dark:text-[#aebac1] dark:hover:bg-[#202c33] dark:hover:text-white"
                  }`}
                  href={href}
                  key={href}
                  onClick={onNavigate}
                  title={collapsed ? label : undefined}
                >
                  <Icon
                    aria-hidden="true"
                    className={`size-5 shrink-0 ${active ? "text-indigo-600 dark:text-[#00a884]" : "text-slate-400 dark:text-[#8696a0]"}`}
                    strokeWidth={1.8}
                  />
                  {!collapsed && (
                    <span className="truncate text-sm">{label}</span>
                  )}
                  {!collapsed && active && (
                    <span className="ml-auto size-1.5 rounded-full bg-indigo-600 dark:bg-[#00a884]" />
                  )}
                </Link>
              );
            })}
          </nav>
        </div>
      ))}

      {!collapsed && (
        <div className="px-5 py-5 text-xs leading-5 text-slate-400 dark:text-[#8696a0]">
          JChat · Conversaciones que se sienten cerca
        </div>
      )}
    </aside>
  );
}
