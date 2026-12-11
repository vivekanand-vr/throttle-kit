import { LiveDashboard } from "@/components/live/live-dashboard";
import { requireSession } from "@/lib/session";

export const dynamic = "force-dynamic";

export default async function LivePage() {
  await requireSession();
  return <LiveDashboard />;
}
