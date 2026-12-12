import { AppShell } from "../../components/layout/AppShell";
import { DashboardHome } from "../../components/dashboard/DashboardHome";
import { requireAdminSession } from "../../lib/auth/requireSession";

export const instant = false;

export default async function AdminPage() {
  const user = await requireAdminSession();

  return (
    <AppShell user={user}>
      <DashboardHome />
    </AppShell>
  );
}
