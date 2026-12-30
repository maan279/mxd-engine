#!/bin/sh
# Runs inside the engine. Prints PASS or FAIL per feature; exits non-zero if any fail.
cd "$(dirname "$0")/stack" || exit 2
bad=0
t() { n=$1; shift; if out=$("$@" 2>&1); then echo "PASS $n"; else echo "FAIL $n: $(echo "$out" | tail -4)"; bad=$((bad+1)); fi; }
has() { want=$1; shift; "$@" 2>&1 | grep -q -- "$want"; }
dc="docker compose"
t "config is valid" $dc config -q
t "up with build, health checks and ordering" $dc up -d --build --quiet-pull
t "build args and multi-stage" has "built for berth" $dc exec -T web cat /www/index.html
t "service DNS between containers" has PONG $dc exec -T db redis-cli -h db ping
t "completed_successfully dependency ran" has "hello from compose" $dc exec -T db redis-cli get greeting
t "published TCP port" has "built for berth" wget -qO- http://127.0.0.1:8088/
t "configs" has "config ok" wget -qO- http://127.0.0.1:8088/config.txt
t "secrets" has s3cret $dc exec -T web cat /run/secrets/key
t "environment substitution" has MODE=test $dc exec -T web env
t "memory limit" has 67108864 $dc exec -T web cat /sys/fs/cgroup/memory.max
t "cpu limit" has "50000 100000" $dc exec -T web cat /sys/fs/cgroup/cpu.max
t "process limit" has "^50$" $dc exec -T web cat /sys/fs/cgroup/pids.max
t "internal network has no internet route" sh -c "! $dc exec -T db ip route | grep -q default"
t "logs" has "Ready to accept" $dc logs db
t "profiles" has "profile ran" $dc --profile extra run --rm extra
t "scale" $dc up -d --no-recreate --scale db=2 db
t "stats" has berthtest docker stats --no-stream
t "recreate after a kill" sh -c "$dc exec -T web kill -9 1; $dc kill web; $dc up -d web; $dc ps web | grep -q Up"
t "down keeps the volume" sh -c "$dc down && docker volume inspect berthtest_dbdata"
t "data survives down and up" sh -c "$dc up -d db && sleep 6 && $dc exec -T db redis-cli get greeting | grep -q hello"
t "down removes the volume" sh -c "$dc down -v && ! docker volume inspect berthtest_dbdata"
t "bind mount" has root docker run --rm -v /etc:/h:ro busybox:stable cat /h/passwd
t "privileged" docker run --rm --privileged busybox:stable mount -t tmpfs x /tmp
t "restart policy restarts a crashed container" sh -c "docker run -d --name crash --restart always busybox:stable sh -c 'sleep 1; exit 1' && sleep 12; n=\$(docker inspect -f '{{.RestartCount}}' crash); docker rm -f crash; [ \$n -gt 0 ]"
t "host network" has eth0 docker run --rm --network host busybox:stable ip addr
t "PC (amd64) image through emulation" has x86_64 docker run --rm --platform linux/amd64 alpine:3 uname -m
echo "failures: $bad"
exit $bad
