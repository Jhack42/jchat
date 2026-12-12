import type { ReactNode } from "react";
import { AppShell } from "../../../components/layout/AppShell";
import { requireAdminSession } from "../../../lib/auth/requireSession";

export const instant = false;

export default async function AdminSettingsLayout({
  children,
}: Readonly<{ children: ReactNode }>) {
  const user = await requireAdminSession();

  return <AppShell user={user}>{children}</AppShell>;
}
