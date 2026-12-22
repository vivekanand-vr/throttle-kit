import { KeysManager } from "@/components/keys/keys-manager";
import { PageHeader } from "@/components/ui/page-header";
import { requireSession } from "@/lib/session";

export const dynamic = "force-dynamic";

export default async function KeysPage() {
  await requireSession();
  return (
    <>
      <PageHeader title="Service keys">Apps authenticate to the limiter with these.</PageHeader>
      <KeysManager />
    </>
  );
}
