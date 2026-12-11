import { RuleEditor } from "@/components/rules/rule-editor";
import { requireSession } from "@/lib/session";

export const dynamic = "force-dynamic";

export default async function NewRulePage() {
  await requireSession();
  return (
    <div className="space-y-5">
      <h1 className="text-2xl font-semibold">New rule</h1>
      <RuleEditor />
    </div>
  );
}
