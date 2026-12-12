import Link from "next/link";
import {
  ArrowUpRight,
  Fingerprint,
  Settings,
  Users,
} from "lucide-react";

const modules = [
  {
    title: "Usuarios",
    description: "Consulta las cuentas registradas y administra su acceso.",
    href: "/admin/user",
    icon: Users,
    tone: "bg-sky-50 text-sky-600 dark:bg-sky-950/50 dark:text-sky-300",
  },
  {
    title: "Configuración SMTP",
    description: "Configura SMTP y la verificación por correo.",
    href: "/admin/settings/smtp",
    icon: Settings,
    tone: "bg-violet-50 text-violet-600 dark:bg-violet-950/50 dark:text-violet-300",
  },
  {
    title: "Acceso con Google",
    description: "Administra la configuración de inicio de sesión con Google.",
    href: "/admin/settings/google",
    icon: Fingerprint,
    tone: "bg-indigo-50 text-indigo-600 dark:bg-indigo-950/50 dark:text-indigo-300",
  },
];

export function DashboardHome() {
  return (
    <div className="space-y-8 p-4 sm:p-7 lg:p-10">
      <section className="relative overflow-hidden rounded-[2rem] bg-[#171b34] px-7 py-9 text-white shadow-xl shadow-indigo-950/10 sm:px-10 sm:py-12">
        <div className="pointer-events-none absolute -right-12 -top-32 size-80 rounded-full border border-white/[0.08]" />
        <div className="pointer-events-none absolute -right-4 -top-24 size-64 rounded-full border border-white/[0.08]" />
        <div className="pointer-events-none absolute -bottom-32 left-1/3 size-72 rounded-full bg-indigo-500/20 blur-3xl" />

        <div className="relative max-w-2xl">
          <div className="inline-flex items-center gap-2 rounded-full border border-white/10 bg-white/[0.07] px-3 py-1.5 text-xs font-medium text-indigo-100">
            <span className="size-1.5 rounded-full bg-emerald-400" />
            Administración
          </div>
          <h1 className="mt-5 text-3xl font-semibold tracking-tight sm:text-4xl">
            Panel de administración
          </h1>
          <p className="mt-3 max-w-xl text-sm leading-6 text-slate-300 sm:text-base sm:leading-7">
            Administra las cuentas registradas y la configuración de autenticación
            de JChat.
          </p>
          <Link
            className="mt-7 inline-flex h-11 items-center gap-2 rounded-xl bg-white px-4 text-sm font-semibold text-indigo-700 transition hover:bg-indigo-50"
            href="/admin/user"
          >
            Ver usuarios
            <ArrowUpRight aria-hidden="true" className="size-4" />
          </Link>
        </div>
      </section>

      <section aria-labelledby="dashboard-modules-title">
        <div className="mb-4">
          <p className="text-xs font-bold uppercase tracking-[0.16em] text-indigo-600">
            Administración
          </p>
          <h2
            className="mt-1 text-xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]"
            id="dashboard-modules-title"
          >
            Herramientas de administración
          </h2>
        </div>

        <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
          {modules.map(({ title, description, href, icon: Icon, tone }) => (
            <Link
              className="group rounded-2xl border border-slate-200/80 bg-white p-5 shadow-sm transition hover:-translate-y-0.5 hover:border-indigo-200 hover:shadow-lg hover:shadow-indigo-950/5 dark:border-[#26343b] dark:bg-[#111b21] dark:hover:border-[#374248] dark:hover:shadow-black/20"
              href={href}
              key={href}
            >
              <div className="flex items-start justify-between gap-3">
                <span
                  className={`flex size-11 items-center justify-center rounded-xl ${tone}`}
                >
                  <Icon aria-hidden="true" className="size-5" strokeWidth={1.8} />
                </span>
                <ArrowUpRight
                  aria-hidden="true"
                  className="size-4 text-slate-300 transition group-hover:-translate-y-0.5 group-hover:translate-x-0.5 group-hover:text-indigo-600 dark:text-[#667781] dark:group-hover:text-[#00a884]"
                />
              </div>
              <h3 className="mt-5 text-base font-semibold text-slate-900 dark:text-[#e9edef]">
                {title}
              </h3>
              <p className="mt-1.5 text-sm leading-6 text-slate-500 dark:text-[#8696a0]">
                {description}
              </p>
            </Link>
          ))}
        </div>
      </section>
    </div>
  );
}
