import { RuleEditor } from "@/components/rules/rule-editor";
import { PageHeader } from "@/components/ui/page-header";
import { requireSession } from "@/lib/session";

export const dynamic = "force-dynamic";

export default async function NewRulePage() {
  await requireSession();
  return (
    <>
      <PageHeader title="New rule" />
      <RuleEditor />
    </>
  );
}
