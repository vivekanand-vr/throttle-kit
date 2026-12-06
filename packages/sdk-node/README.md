# @yourscope/throttlekit-node

Node.js client and Express middleware for [ThrottleKit](../../docs/PRODUCT.md).

> Status: skeleton. The middleware currently lets every request through, and the real check arrives in Phase 5.

```ts
import express from "express";
import { throttle } from "@yourscope/throttlekit-node";

const app = express();
app.use(
  throttle({
    baseUrl: "http://localhost:8080",
    apiKey: process.env.THROTTLEKIT_KEY!,
    ruleId: "public-api-default",
    identify: (req) => req.header("x-api-key") ?? req.ip,
    onError: "fail-open",
  }),
);
```

See docs/PRODUCT.md §12.2 for every option.

> Rename the `@yourscope` scope to your npm username or org before publishing.
