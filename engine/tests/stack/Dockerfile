FROM redis:8-alpine AS base
FROM busybox:stable
ARG WHO
COPY --from=base /usr/local/bin/redis-server /tmp/copied
RUN mkdir -p /www && echo "built for $WHO" > /www/index.html && rm /tmp/copied
CMD ["httpd", "-f", "-v", "-p", "80", "-h", "/www"]
