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
    <header className="border-b border-white/10">
      {!authEnabled && (
        <div className="bg-amber-500/15 px-6 py-1.5 text-center text-xs text-amber-300">
          No login: DASHBOARD_PASSWORD isn&apos;t set. Fine for local development, never for a shared environment.
        </div>
      )}
      <nav className="mx-auto flex max-w-7xl items-center gap-7 px-6 py-4">
        <Link href="/" className="font-semibold tracking-tight">ThrottleKit</Link>
        <ul className="flex gap-5 text-sm">
          {links.map((l) => {
            const active = l.href === "/" ? path === "/" : path.startsWith(l.href);
            return (
              <li key={l.href}>
                <Link href={l.href} className={active ? "border-b-2 border-blue-500 pb-1 text-white" : "text-white/60 hover:text-white"}>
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
