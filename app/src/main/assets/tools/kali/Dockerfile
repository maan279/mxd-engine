FROM kalilinux/kali-rolling
RUN apt-get -o Acquire::Retries=8 update && apt-get -o Acquire::Retries=8 install -y --no-install-recommends \
      tmux nmap curl git python3 netcat-traditional iputils-ping dnsutils nano ca-certificates && rm -rf /var/lib/apt/lists/*
ENV LANG=C.UTF-8 COLORTERM=truecolor MXD_NAME=kali
COPY tmux.conf /etc/tmux.conf
COPY shell.sh /etc/mxd-shell.sh
RUN echo ". /etc/mxd-shell.sh" >> /etc/bash.bashrc
CMD ["sh", "-c", "tmux new-session -d -s main; exec sleep infinity"]
