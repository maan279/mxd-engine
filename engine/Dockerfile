# The engine's system: the official Docker image plus what lets it run on a phone's kernel.
# Docker, containerd, runc, Buildx and Compose are the unmodified official builds.
ARG DOCKER_IMAGE=docker:29-dind
FROM tonistiigi/binfmt:latest AS binfmt

FROM ${DOCKER_IMAGE}
# The optional secret is an extra certificate authority for building behind a proxy; it is not kept.
ARG ALPINE_MIRROR=
RUN --mount=type=secret,id=ca \
    if [ -s /run/secrets/ca ]; then export SSL_CERT_FILE=/run/secrets/ca; fi; \
    cp /etc/apk/repositories /tmp/repos; \
    if [ -n "$ALPINE_MIRROR" ]; then sed -i "s#https*://[^/]*#$ALPINE_MIRROR#" /tmp/repos; fi; \
    apk add --no-cache --repositories-file /tmp/repos bash bash-completion ca-certificates curl \
      e2fsprogs e2fsprogs-extra iproute2 jq nano ncurses-terminfo-base openssh-client slirp4netns tar zsh zsh-autosuggestions zsh-syntax-highlighting && rm /tmp/repos
COPY --from=binfmt /usr/bin/qemu-x86_64 /usr/bin/qemu-i386 /usr/bin/qemu-arm /usr/lib/mxd/emulators/
COPY rootfs/ /
ARG MXD_VERSION=dev
COPY build/mxd-agent build/libsysvshm.so /usr/lib/mxd/
RUN echo "$MXD_VERSION" > /etc/mxd-version && chmod 755 /usr/lib/mxd/* /usr/lib/mxd/bin/iptables && mkdir -p /data /lower /run /root \
 && rm -rf /var/lib/docker && ln -s /data/docker /var/lib/docker \
 && rm -rf /var/run && ln -s /run /var/run
