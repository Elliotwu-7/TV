FROM node:24-alpine

WORKDIR /app

COPY package.json server.mjs ./
COPY public ./public

ENV PORT=8787 \
    HOST=0.0.0.0 \
    DATA_DIR=/data

VOLUME ["/data"]
EXPOSE 8787

HEALTHCHECK --interval=30s --timeout=5s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8787/healthz || exit 1

CMD ["node", "server.mjs"]
