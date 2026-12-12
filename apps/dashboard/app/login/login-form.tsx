"use client";

import { useActionState } from "react";
import { login } from "./actions";

export function LoginForm() {
  const [state, action, pending] = useActionState(login, undefined);
  return (
    <form action={action} className="space-y-4">
      <input
        type="password"
        name="password"
        autoFocus
        required
        placeholder="Dashboard password"
        className="input w-full"
      />
      {state?.error && <p className="text-sm text-red-400">{state.error}</p>}
      <button className="btn btn-primary w-full" disabled={pending}>
        {pending ? "Signing in…" : "Sign in"}
      </button>
    </form>
  );
}
