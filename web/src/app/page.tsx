import { ChatHome } from "../components/chat/ChatHome";
import { getSetupStatus } from "../lib/auth/setupStatus";
import { requireSession } from "../lib/auth/requireSession";
import { redirect } from "next/navigation";

export const dynamic = "force-dynamic";

export default async function HomePage() {
  const setupResult = await getSetupStatus();
  if (!setupResult.ok) {
    redirect("/login?setup=unavailable");
  }
  if (setupResult.status.registrationOpen) {
    redirect("/register");
  }

  const user = await requireSession();

  return <ChatHome user={user} />;
}
