# Build context: repository root.  docker build -f apps/aggregator/Dockerfile .
FROM node:22-alpine AS build
RUN corepack enable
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
