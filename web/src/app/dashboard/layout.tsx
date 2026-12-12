import type { ReactNode } from "react";
import { AppShell } from "../../components/layout/AppShell";
import { requireSession } from "../../lib/auth/requireSession";

export const instant = false;

export default async function DashboardLayout({
  children,
}: Readonly<{ children: ReactNode }>) {
  const user = await requireSession();

  return <AppShell user={user}>{children}</AppShell>;
}
