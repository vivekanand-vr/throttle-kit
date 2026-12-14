"use client";

import { useCallback, useEffect, useState } from "react";
import type { CreatedServiceKey, ServiceKey } from "@throttlekit/contracts";
import { Select } from "@/components/ui/select";
import { errorMessage } from "@/lib/format";

export function KeysManager() {
  const [keys, setKeys] = useState<ServiceKey[] | null>(null);
  const [name, setName] = useState("");
  const [scope, setScope] = useState<"CHECK" | "ADMIN">("CHECK");
  const [created, setCreated] = useState<CreatedServiceKey | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);

  const load = useCallback(async () => {
    const res = await fetch("/api/keys", { cache: "no-store" });
    if (res.ok) setKeys((await res.json()) as ServiceKey[]);
    else setError(await errorMessage(res));
  }, []);

  useEffect(() => {
    // eslint-disable-next-line react-hooks/set-state-in-effect -- initial load
    void load();
  }, [load]);

  async function create() {
    setError(null);
    setCopied(false);
    const res = await fetch("/api/keys", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify({ name: name.trim(), scope }),
    });
    if (!res.ok) {
      setError(await errorMessage(res));
      return;
    }
    setCreated((await res.json()) as CreatedServiceKey);
    setName("");
    await load();
  }

  async function revoke(key: ServiceKey) {
    if (!confirm(`Revoke '${key.name}' (${key.keyPrefix}…)? Apps using it get 401 immediately.`)) return;
    const res = await fetch(`/api/keys/${key.id}/revoke`, { method: "POST" });
    if (!res.ok) setError(await errorMessage(res));
    await load();
  }

  return (
    <div className="space-y-5">
      <div className="card space-y-3">
        <div className="card-title">Create a service key</div>
        <div className="flex flex-wrap items-center gap-2">
          <input className="input w-64" placeholder="orders-service" value={name} onChange={(e) => setName(e.target.value)} />
          <Select
            className="w-72"
            aria-label="Key scope"
            value={scope}
            onChange={setScope}
            options={[
              { value: "CHECK", label: "CHECK: apps calling /v1/check" },
              { value: "ADMIN", label: "ADMIN: manage rules and keys" },
            ]}
          />
          <button className="btn btn-primary" disabled={!name.trim()} onClick={create}>Create</button>
        </div>
        {created && (
          <div className="rounded-lg border border-amber-500/40 bg-amber-500/10 p-3 text-sm">
            <p className="mb-2 text-amber-300">Copy this key now. It won&apos;t be shown again.</p>
            <div className="flex items-center gap-2">
              <code className="flex-1 break-all rounded bg-black/40 px-2 py-1 font-mono text-xs">{created.key}</code>
              <button className="btn" onClick={async () => { await navigator.clipboard.writeText(created.key); setCopied(true); }}>
                {copied ? "Copied" : "Copy"}
              </button>
            </div>
          </div>
        )}
        {error && <p className="text-sm text-red-400">{error}</p>}
      </div>

      <div className="card">
        <div className="card-title">Keys</div>
        {keys === null ? (
          <p className="text-sm text-white/50">Loading…</p>
        ) : (
          <table className="table">
            <thead><tr><th>Name</th><th>Key</th><th>Scope</th><th>Created</th><th>Last used</th><th>Status</th><th /></tr></thead>
            <tbody>
              {keys.map((k) => (
                <tr key={k.id} className={k.revokedAt ? "opacity-50" : ""}>
                  <td>{k.name}</td>
                  <td className="font-mono text-xs">{k.keyPrefix}…</td>
                  <td><span className={`pill ${k.scope === "ADMIN" ? "pill-bad" : "pill-ok"}`}>{k.scope}</span></td>
                  <td className="text-white/70">{new Date(k.createdAt).toLocaleDateString("en-GB")}</td>
                  <td className="text-white/70">{k.lastUsedAt ? new Date(k.lastUsedAt).toLocaleString("en-GB") : "never"}</td>
                  <td>{k.revokedAt ? <span className="pill pill-warn">revoked</span> : <span className="pill pill-ok">active</span>}</td>
                  <td className="text-right">{!k.revokedAt && <button className="btn btn-danger py-1 text-xs" onClick={() => revoke(k)}>Revoke</button>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  );
}
