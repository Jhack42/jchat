import { AppShell } from "../../../components/layout/AppShell";
import { RegisteredUsers } from "../../../components/admin/RegisteredUsers";
import { requireAdminSession } from "../../../lib/auth/requireSession";

export const instant = false;

export default async function AdminUsersPage() {
  const user = await requireAdminSession();

  return (
    <AppShell user={user}>
      <RegisteredUsers />
    </AppShell>
  );
}