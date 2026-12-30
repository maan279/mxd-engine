#!/bin/sh
# Runs inside the engine. Prints PASS or FAIL per feature; exits non-zero if any fail.
cd "$(dirname "$0")/stack" || exit 2
bad=0
t() { n=$1; shift; if out=$("$@" 2>&1); then echo "PASS $n"; else echo "FAIL $n: $(echo "$out" | tail -4)"; bad=$((bad+1)); fi; }
has() { want=$1; shift; "$@" 2>&1 | grep -q -- "$want"; }
# Android keeps some control groups for itself, and then the limit can't exist. Not a failure.
if_has() { c=$1; shift; if grep -qw "$c" /sys/fs/cgroup/cgroup.controllers; then t "$@"; else echo "SKIP $1: the phone keeps the $c controller"; fi; }
dc="docker compose"
t "config is valid" $dc config -q
t "up with build, health checks and ordering" $dc up -d --build --quiet-pull
t "build args and multi-stage" has "built for mxd" $dc exec -T web cat /www/index.html
t "service DNS between containers" has PONG $dc exec -T db redis-cli -h db ping
t "completed_successfully dependency ran" has "hello from compose" $dc exec -T db redis-cli get greeting
t "published TCP port" has "built for mxd" wget -qO- http://127.0.0.1:8088/
t "configs" has "config ok" wget -qO- http://127.0.0.1:8088/config.txt
t "secrets" has s3cret $dc exec -T web cat /run/secrets/key
t "environment substitution" has MODE=test $dc exec -T web env
if_has memory "memory limit" has 67108864 $dc exec -T web cat /sys/fs/cgroup/memory.max
if_has cpu "cpu limit" has "50000 100000" $dc exec -T web cat /sys/fs/cgroup/cpu.max
if_has pids "process limit" has "^50$" $dc exec -T web cat /sys/fs/cgroup/pids.max
t "internal network has no internet route" sh -c "! $dc exec -T db ip route | grep -q default"
t "logs" has "Ready to accept" $dc logs db
t "profiles" has "profile ran" $dc --profile extra run --rm extra
t "scale" $dc up -d --no-recreate --scale db=2 db
t "stats" has mxdtest docker stats --no-stream
t "recreate after a kill" sh -c "$dc exec -T web kill -9 1; $dc kill web; $dc up -d web; $dc ps web | grep -q Up"
t "down keeps the volume" sh -c "$dc down && docker volume inspect mxdtest_dbdata"
t "data survives down and up" sh -c "$dc up -d db && sleep 6 && $dc exec -T db redis-cli get greeting | grep -q hello"
t "down removes the volume" sh -c "$dc down -v && ! docker volume inspect mxdtest_dbdata"
t "bind mount" has root docker run --rm -v /etc:/h:ro busybox:stable cat /h/passwd
t "privileged" docker run --rm --privileged busybox:stable mount -t tmpfs x /tmp
t "restart policy restarts a crashed container" sh -c "docker run -d --name crash --restart always busybox:stable sh -c 'sleep 1; exit 1' && sleep 12; n=\$(docker inspect -f '{{.RestartCount}}' crash); docker rm -f crash; [ \$n -gt 0 ]"
t "host network" has tap0 docker run --rm --network host busybox:stable ip addr
t "PC (amd64) image through emulation" has x86_64 docker run --rm --platform linux/amd64 alpine:3 uname -m

# Android drops the traffic of users from 10000 up. 65534 is an exception, so it proves nothing.
for u in 1000 65532; do
  t "user $u: incoming and outgoing connections" sh -c "docker rm -f usr >/dev/null 2>&1; docker run -d --name usr -u $u busybox:stable sh -c 'echo served > /tmp/i; httpd -f -p 8000 -h /tmp' && sleep 1 &&
    ip=\$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' usr) && wget -T 5 -qO- http://\$ip:8000/i | grep -q served &&
    docker exec usr sh -c 'nc -w 5 \$(ip route | sed -n \"s/default via \\([0-9.]*\\).*/\\1/p\") 2375 </dev/null'; r=\$?; docker rm -f usr; exit \$r"
done

# Things that need the masking layer when the kernel lacks PID or IPC namespaces.
t "container can't signal every process" sh -c "docker run --rm --user 0 busybox:stable sh -c 'kill -0 -1' 2>&1 | grep -qi 'not permitted'"
t "container can't see other processes" sh -c "[ \$(docker run --rm busybox:stable sh -c 'ls -d /proc/[0-9]* | wc -l') -lt 8 ]"
t "container can't end another container's process" sh -c "docker run -d --name vic busybox:stable sleep 300 && p=\$(docker inspect -f '{{.State.Pid}}' vic) &&
  docker run --rm busybox:stable sh -c \"! kill -9 \$p && ! kill -9 1 && { sleep 99 & kill \\\$!; }\" && docker run --rm --privileged busybox:stable sh -c \"! kill -9 \$p && ! kill -0 -1\" &&
  docker inspect -f '{{.State.Status}}' vic | grep -q running; r=\$?; docker rm -f vic; exit \$r"
t "s6-overlay image (needs to be process 1)" sh -c "docker rm -f s6 >/dev/null 2>&1; docker run -d --name s6 linuxserver/nginx:latest; for i in \$(seq 90); do docker exec s6 curl -fsS http://127.0.0.1/ 2>/dev/null | grep -qi welcome && docker stop s6 && docker rm s6 && exit 0; sleep 2; done; docker logs --tail 5 s6; docker rm -f s6; exit 1"
t "stopping a container ends all its processes" sh -c "docker run -d --name kids busybox:stable sh -c 'sleep 4242 & sleep 4242' && docker rm -f kids && sleep 1 && for f in /proc/[0-9]*/cmdline; do [ \"\$(tr '\\0' ' ' < \$f 2>/dev/null)\" != 'sleep 4242 ' ] || exit 1; done"
for tag in 18-alpine 18; do
  t "PostgreSQL $tag" sh -c "docker rm -f pg >/dev/null 2>&1; docker run -d --name pg -e POSTGRES_PASSWORD=x postgres:$tag >/dev/null; for i in \$(seq 60); do docker exec pg psql -h 127.0.0.1 -U postgres -Atc 'select 41+1' 2>/dev/null | grep -q 42 && docker rm -fv pg && exit 0; sleep 2; done; docker logs --tail 5 pg; exit 1"
done
echo "failures: $bad"
exit $bad
