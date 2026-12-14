"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";

const links = [
  { href: "/", label: "Live" },
  { href: "/rules", label: "Rules" },
  { href: "/keys", label: "Keys" },
  { href: "/settings", label: "Settings" },
];

export function Nav({ authEnabled }: { authEnabled: boolean }) {
  const path = usePathname();
  if (path === "/login") return null;
  return (
    <header className="sticky top-0 z-20 border-b border-[#39ff14]/15 bg-[#020403]/75 backdrop-blur-xl">
      {!authEnabled && (
        <div className="bg-amber-500/15 px-6 py-1.5 text-center text-xs text-amber-300">
          No login: DASHBOARD_PASSWORD isn&apos;t set. Fine for local development, never for a shared environment.
        </div>
      )}
      <nav className="mx-auto flex max-w-7xl items-center gap-8 px-6 py-3">
        <Link href="/" className="flex items-center gap-2.5 font-semibold tracking-tight">
          <span className="grid h-7 w-7 place-items-center rounded-lg bg-gradient-to-br from-lime-300 to-emerald-500 shadow-[0_0_14px_rgba(57,255,20,0.55)]">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="#021208" aria-hidden="true"><path d="M13 2 4 14h7l-1 8 9-12h-7z" /></svg>
          </span>
          ThrottleKit
        </Link>
        <ul className="flex gap-1 text-sm">
          {links.map((l) => {
            const active = l.href === "/" ? path === "/" : path.startsWith(l.href);
            return (
              <li key={l.href}>
                <Link href={l.href} className={`rounded-lg px-3 py-1.5 transition ${active ? "bg-[#39ff14]/10 text-[#39ff14] shadow-[inset_0_0_0_1px_rgba(57,255,20,0.25)]" : "text-white/55 hover:bg-[#39ff14]/5 hover:text-white"}`}>
                  {l.label}
                </Link>
              </li>
            );
          })}
        </ul>
        <span className="flex-1" />
        {authEnabled && (
          <form action="/api/logout" method="post">
            <button className="text-sm text-white/60 hover:text-white">Sign out</button>
          </form>
        )}
      </nav>
    </header>
  );
}
