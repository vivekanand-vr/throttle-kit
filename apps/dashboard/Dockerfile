# Build context: repository root.  docker build -f apps/dashboard/Dockerfile .
FROM node:22-alpine AS build
# pnpm is downloaded here, as its own layer: cached across source changes, and retried because it is the first
# network call of the build (a single timeout used to fail the whole image). Keep in step with "packageManager".
ARG PNPM_VERSION=11.23.0
RUN set -e; corepack enable; n=0; \
    until corepack prepare pnpm@${PNPM_VERSION} --activate; do n=$((n+1)); [ $n -ge 5 ] && exit 1; sleep 5; done
WORKDIR /src
COPY . .
RUN pnpm install --frozen-lockfile --filter @throttlekit/dashboard... \
 && pnpm --filter @throttlekit/dashboard... build

FROM node:22-alpine
WORKDIR /app
ENV NODE_ENV=production HOSTNAME=0.0.0.0 PORT=3000
COPY --from=build /src/apps/dashboard/.next/standalone ./
COPY --from=build /src/apps/dashboard/.next/static ./apps/dashboard/.next/static
COPY --from=build /src/apps/dashboard/public ./apps/dashboard/public
USER node
EXPOSE 3000
CMD ["node", "apps/dashboard/server.js"]
