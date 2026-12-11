"use client";

import { useRouter } from "next/navigation";
import { useState } from "react";

export function EnabledToggle({ name, enabled }: { name: string; enabled: boolean }) {
  const router = useRouter();
  const [busy, setBusy] = useState(false);
  return (
    <button
      className={`pill ${enabled ? "pill-ok" : "pill-warn"}`}
      disabled={busy}
      title={enabled ? "Click to disable" : "Click to enable"}
      onClick={async () => {
        setBusy(true);
        await fetch(`/api/rules/${encodeURIComponent(name)}/enabled`, {
          method: "PATCH",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ enabled: !enabled }),
        });
        setBusy(false);
        router.refresh();
      }}
    >
      {enabled ? "enabled" : "disabled"}
    </button>
  );
}
