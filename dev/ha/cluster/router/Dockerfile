FROM haproxy:3.2-alpine
USER root
RUN apk add --no-cache keepalived curl iproute2
COPY start.sh /usr/local/bin/start-ha-router
RUN chmod 755 /usr/local/bin/start-ha-router
ENTRYPOINT ["/usr/local/bin/start-ha-router"]
