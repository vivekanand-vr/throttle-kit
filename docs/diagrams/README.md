# Diagrams

The PNGs in this folder are used by [PRODUCT.md](../PRODUCT.md) and the root [README](../../README.md).
**Edit the sources in [src/](src), not the PNGs**, then regenerate.

| Source type | Rendered with | Files |
|---|---|---|
| `src/*.mmd` | [Mermaid CLI](https://github.com/mermaid-js/mermaid-cli) + [mermaid.config.json](mermaid.config.json) (shared theme) | architecture, request lifecycle, sequences, flows, roadmap |
| `src/*.html` | Headless Chrome screenshot (size from `<meta name="size">`) | algorithm visuals, testing pyramid, dashboard mockups |

```bash
pnpm docs:diagrams            # re-render everything
pnpm docs:diagrams roadmap    # only sources whose name contains "roadmap"
```

Needs Chrome or Edge installed. Set `CHROME_PATH` if it isn't auto-detected. The first run downloads
`@mermaid-js/mermaid-cli` through `npx`, without its bundled Chromium.

**Palette** (keep new diagrams consistent):

| Role | Fill | Border |
|---|---|---|
| Entry point / caller | `#e0e7ff` | `#475569` |
| Step / service | `#dbeafe` | `#475569` |
| Durable store / success | `#dcfce7` | `#16a34a` |
| Hot path / danger | `#fee2e2` | `#dc2626` |
| Decision / UI | `#fef3c7` | `#475569` |
| Note | `#fff7ed` | `#c2410c` |
| Container | `#f8fafc` | `#2563eb` |
