"use client";

import { useRouter } from "next/navigation";
import { useState } from "react";
import { Switch } from "@/components/ui/switch";
import { errorMessage } from "@/lib/format";

export function EnabledToggle({ name, enabled }: { name: string; enabled: boolean }) {
  const router = useRouter();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function toggle(next: boolean) {
    setBusy(true);
    setError(null);
    try {
      const res = await fetch(`/api/rules/${encodeURIComponent(name)}/enabled`, {
        method: "PATCH",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ enabled: next }),
      });
      if (!res.ok) setError(await errorMessage(res));
    } catch {
      setError("Could not reach the dashboard server");
    }
    setBusy(false);
    router.refresh();
  }

  return (
    <>
      <Switch checked={enabled} disabled={busy} onChange={toggle} aria-label={`Enable ${name}`} />
      {error && <p role="alert" className="mt-1 text-xs text-bad">{error}</p>}
    </>
  );
}
