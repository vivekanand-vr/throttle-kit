export function Placeholder({ title, phase, children }: { title: string; phase: string; children?: React.ReactNode }) {
  return (
    <section className="space-y-3">
      <h1 className="text-2xl font-semibold">{title}</h1>
      <p className="text-sm text-white/60">Coming in {phase}. See docs/PRODUCT.md §13.</p>
      {children}
    </section>
  );
}
