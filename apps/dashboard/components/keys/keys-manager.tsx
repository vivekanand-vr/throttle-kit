"use client";

import { useCallback, useEffect, useState } from "react";
import type { CreatedServiceKey, ServiceKey } from "@throttlekit/contracts";
import { Select } from "@/components/ui/select";
import { ErrorNote, Status } from "@/components/ui/status";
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
    <div className="space-y-12">
      <section>
        <form
          className="flex flex-wrap items-end gap-3"
          onSubmit={(e) => {
            e.preventDefault();
            void create();
          }}
        >
          <div className="w-full sm:w-64">
            <label htmlFor="key-name" className="mb-1.5 block text-sm font-medium">Name</label>
            <input id="key-name" className="input w-full" placeholder="orders-service" value={name} onChange={(e) => setName(e.target.value)} />
          </div>
          <div className="w-full sm:w-72">
            <label htmlFor="key-scope" className="mb-1.5 block text-sm font-medium">Scope</label>
            <Select
              id="key-scope"
              className="w-full"
              value={scope}
              onChange={setScope}
              options={[
                { value: "CHECK", label: "CHECK: apps calling /v1/check" },
                { value: "ADMIN", label: "ADMIN: manage rules and keys" },
              ]}
            />
          </div>
          <button className="btn btn-primary" disabled={!name.trim()}>Create key</button>
        </form>
        {created && (
          <div className="mt-5 rounded-md bg-warn-bg p-4 text-sm">
            <p className="mb-3 font-medium text-warn">Copy this key now. It won&apos;t be shown again.</p>
            <div className="flex items-center gap-3">
              <code className="min-w-0 flex-1 font-mono text-[13px] break-all">{created.key}</code>
              <button className="btn bg-page" onClick={async () => { await navigator.clipboard.writeText(created.key); setCopied(true); }}>
                {copied ? "Copied" : "Copy"}
              </button>
            </div>
          </div>
        )}
        {error && <div className="mt-5"><ErrorNote>{error}</ErrorNote></div>}
      </section>

      <section>
        {keys === null ? (
          !error && <p className="text-sm text-muted">Loading…</p>
        ) : keys.length === 0 ? (
          <p className="border-t border-line py-10 text-sm text-muted">No keys yet.</p>
        ) : (
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>Name</th><th>Key</th><th>Scope</th><th>Created</th><th>Last used</th><th>Status</th><th><span className="sr-only">Actions</span></th></tr></thead>
              <tbody>
                {keys.map((k) => (
                  <tr key={k.id} className={k.revokedAt ? "text-muted" : ""}>
                    <td className="whitespace-nowrap font-medium">{k.name}</td>
                    <td className="font-mono text-[13px] whitespace-nowrap">{k.keyPrefix}…</td>
                    <td>{k.scope}</td>
                    <td className="whitespace-nowrap text-muted">{new Date(k.createdAt).toLocaleDateString("en-GB")}</td>
                    <td className="whitespace-nowrap text-muted">{k.lastUsedAt ? new Date(k.lastUsedAt).toLocaleString("en-GB") : "never"}</td>
                    <td><Status tone={k.revokedAt ? "off" : "good"}>{k.revokedAt ? "Revoked" : "Active"}</Status></td>
                    <td className="text-right">
                      {!k.revokedAt && (
                        <button className="text-bad underline-offset-4 hover:underline" aria-label={`Revoke ${k.name}`} onClick={() => revoke(k)}>Revoke</button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}
