"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";

const links = [
  { href: "/", label: "Live" },
  { href: "/rules", label: "Rules" },
  { href: "/keys", label: "Keys" },
  { href: "/settings", label: "Settings" },
];

/** Sidebar on desktop, a compact two-row header on small screens. */
export function Nav({ authEnabled }: { authEnabled: boolean }) {
  const path = usePathname();
  if (path === "/login") return null;
  return (
    <header className="flex flex-wrap items-center gap-x-4 gap-y-3 border-b border-line px-5 py-3 md:sticky md:top-0 md:h-screen md:w-52 md:shrink-0 md:flex-col md:flex-nowrap md:items-stretch md:gap-8 md:border-r md:border-b-0 md:px-4 md:py-10">
      <Link href="/" className="font-semibold md:px-3">ThrottleKit</Link>
      <nav aria-label="Main" className="order-last w-full md:order-none">
        <ul className="-mx-3 flex gap-1 text-sm md:mx-0 md:flex-col">
          {links.map((l) => {
            const active = l.href === "/" ? path === "/" : path.startsWith(l.href);
            return (
              <li key={l.href}>
                <Link
                  href={l.href}
                  aria-current={active ? "page" : undefined}
                  className={`block rounded-md px-3 py-1.5 transition-colors ${active ? "bg-subtle font-medium" : "text-muted hover:text-ink"}`}
                >
                  {l.label}
                </Link>
              </li>
            );
          })}
        </ul>
      </nav>
      <div className="ml-auto md:mt-auto md:ml-0">
        {authEnabled ? (
          <form action="/api/logout" method="post">
            <button className="rounded-md text-sm text-muted transition-colors hover:text-ink md:px-3">Sign out</button>
          </form>
        ) : (
          <p className="rounded-md bg-warn-bg px-3 py-1.5 text-xs text-warn md:py-2.5 md:leading-relaxed">
            <strong className="font-semibold">Login is off.</strong>
            <span className="hidden md:inline"> Anyone who can reach this page is an admin. Set DASHBOARD_PASSWORD before sharing it.</span>
          </p>
        )}
      </div>
    </header>
  );
}
