# Build context: repository root.  docker build -f apps/aggregator/Dockerfile .
FROM node:22-alpine AS build
# pnpm is downloaded here, as its own layer: cached across source changes, and retried because it is the first
# network call of the build (a single timeout used to fail the whole image). Keep in step with "packageManager".
ARG PNPM_VERSION=11.23.0
RUN set -e; corepack enable; n=0; \
    until corepack prepare pnpm@${PNPM_VERSION} --activate; do n=$((n+1)); [ $n -ge 5 ] && exit 1; sleep 5; done
WORKDIR /src
COPY . .
RUN pnpm install --frozen-lockfile --filter @throttlekit/aggregator... \
 && pnpm --filter @throttlekit/aggregator build \
 && pnpm --filter @throttlekit/aggregator deploy --prod --legacy /out

FROM node:22-alpine
WORKDIR /app
ENV NODE_ENV=production
COPY --from=build /out .
USER node
EXPOSE 8090
CMD ["node", "dist/index.js"]
