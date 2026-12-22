type Props = { checked: boolean; onChange: (checked: boolean) => void; disabled?: boolean; id?: string; "aria-label"?: string };

export function Switch({ checked, onChange, disabled, id, "aria-label": ariaLabel }: Props) {
  return (
    <button
      type="button"
      id={id}
      role="switch"
      aria-checked={checked}
      aria-label={ariaLabel}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={`inline-flex h-5 w-9 shrink-0 items-center rounded-full border p-0.5 align-middle transition-colors disabled:opacity-50 ${checked ? "border-ink bg-ink" : "border-muted bg-page"}`}
    >
      <span aria-hidden="true" className={`size-3.5 rounded-full transition-transform ${checked ? "translate-x-4 bg-page" : "bg-muted"}`} />
    </button>
  );
}
