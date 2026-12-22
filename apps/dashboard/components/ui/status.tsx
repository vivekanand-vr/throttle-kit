const TONES = { good: "bg-good", warn: "bg-warn", bad: "bg-bad", off: "bg-control" };

/** A state as a dot plus words, so it never depends on colour alone. */
export function Status({ tone, children }: { tone: keyof typeof TONES; children: React.ReactNode }) {
  return (
    <span className="inline-flex items-center gap-2 align-bottom whitespace-nowrap">
      <span aria-hidden="true" className={`size-1.5 shrink-0 rounded-full ${TONES[tone]}`} />
      {children}
    </span>
  );
}

export function ErrorNote({ children }: { children: React.ReactNode }) {
  return <p role="alert" className="rounded-md bg-bad-bg px-3 py-2.5 text-sm text-bad">{children}</p>;
}
