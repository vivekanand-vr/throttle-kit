import Link from "next/link";

const links = [
  { href: "/", label: "Live" },
  { href: "/rules", label: "Rules" },
  { href: "/keys", label: "Keys" },
  { href: "/settings", label: "Settings" },
];

export function Nav() {
  return (
    <header className="border-b border-white/10">
      <nav className="mx-auto flex max-w-6xl items-center gap-6 px-6 py-4">
        <span className="font-semibold tracking-tight">ThrottleKit</span>
        <ul className="flex gap-4 text-sm text-white/70">
          {links.map((l) => (
            <li key={l.href}>
              <Link href={l.href} className="hover:text-white">
                {l.label}
              </Link>
            </li>
          ))}
        </ul>
      </nav>
    </header>
  );
}
