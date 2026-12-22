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
      <body className="min-h-screen antialiased md:flex">
        <Nav authEnabled={authEnabled()} />
        <main className="min-w-0 flex-1 px-5 py-8 md:px-12 md:py-10">
          <div className="mx-auto max-w-5xl">{children}</div>
        </main>
      </body>
    </html>
  );
}
