import type { Metadata } from "next";
import { Nav } from "@/components/nav";
import { authEnabled } from "@/lib/session";
import "./globals.css";

export const metadata: Metadata = {
  title: "ThrottleKit",
  description: "Distributed rate limiting dashboard",
};

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="en">
      <body className="min-h-screen antialiased">
        <Nav authEnabled={authEnabled()} />
        <main className="mx-auto max-w-7xl px-6 py-8">{children}</main>
      </body>
    </html>
  );
}
