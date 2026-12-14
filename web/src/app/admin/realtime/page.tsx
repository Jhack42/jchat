import { AppShell } from "../../../components/layout/AppShell";
import { RealtimeConnections } from "../../../components/admin/RealtimeConnections";
import { requireAdminSession } from "../../../lib/auth/requireSession";

export const instant = false;

export default async function RealtimeConnectionsPage() {
  const user = await requireAdminSession();

  return (
    <AppShell user={user}>
      <RealtimeConnections />
    </AppShell>
  );
}
