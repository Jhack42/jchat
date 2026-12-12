import type { LucideIcon } from "lucide-react";

type ModulePageProps = {
  title: string;
  description: string;
  icon: LucideIcon;
};

export function ModulePage({
  title,
  description,
  icon: Icon,
}: ModulePageProps) {
  return (
    <div className="p-4 sm:p-7 lg:p-10">
      <section className="rounded-3xl border border-slate-200/80 bg-white p-6 shadow-sm dark:border-[#26343b] dark:bg-[#111b21] sm:p-9">
        <div className="flex size-12 items-center justify-center rounded-2xl bg-indigo-50 text-indigo-600">
          <Icon aria-hidden="true" className="size-6" strokeWidth={1.8} />
        </div>
        <h1 className="mt-6 text-2xl font-semibold tracking-tight text-slate-950 dark:text-[#e9edef]">
          {title}
        </h1>
        <p className="mt-2 max-w-xl text-sm leading-6 text-slate-500 dark:text-[#8696a0] sm:text-base">
          {description}
        </p>
        <div className="mt-8 rounded-2xl border border-dashed border-slate-200 bg-slate-50/70 px-5 py-10 text-center dark:border-[#374248] dark:bg-[#202c33]/60">
          <p className="text-sm font-medium text-slate-700 dark:text-[#d1d7db]">
            El módulo está listo para continuar.
          </p>
          <p className="mt-1 text-sm text-slate-500 dark:text-[#8696a0]">
            Aquí se mostrarán las funciones de {title.toLowerCase()}.
          </p>
        </div>
      </section>
    </div>
  );
}
