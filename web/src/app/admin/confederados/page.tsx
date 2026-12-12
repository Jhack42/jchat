import { FederatedServers } from "../../../components/admin/FederatedServers";
import { AppShell } from "../../../components/layout/AppShell";
import { requireAdminSession } from "../../../lib/auth/requireSession";

export const instant = false;

export default async function FederatedServersPage() {
  const user = await requireAdminSession();

  return (
    <AppShell user={user}>
      <FederatedServers />
    </AppShell>
  );
}