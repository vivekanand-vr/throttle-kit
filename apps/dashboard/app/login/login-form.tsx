"use client";

import { useActionState } from "react";
import { ErrorNote } from "@/components/ui/status";
import { login } from "./actions";

export function LoginForm() {
  const [state, action, pending] = useActionState(login, undefined);
  return (
    <form action={action} className="space-y-4">
      <div>
        <label htmlFor="password" className="mb-1.5 block text-sm font-medium">Password</label>
        <input id="password" type="password" name="password" autoComplete="current-password" autoFocus required className="input w-full" />
      </div>
      {state?.error && <ErrorNote>{state.error}</ErrorNote>}
      <button className="btn btn-primary w-full" disabled={pending}>
        {pending ? "Signing in…" : "Sign in"}
      </button>
    </form>
  );
}
