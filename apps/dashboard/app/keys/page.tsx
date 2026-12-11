import { KeysManager } from "@/components/keys/keys-manager";
import { requireSession } from "@/lib/session";

export const dynamic = "force-dynamic";

export default async function KeysPage() {
  await requireSession();
  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-semibold">Service keys</h1>
      <KeysManager />
    </div>
  );
}
