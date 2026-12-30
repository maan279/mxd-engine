# Runs on the virtual phone. Prints whatever the engine left behind; nothing is the right answer.
ps | grep -E 'mxd-agent|dockerd|containerd|slirp4netns|postgres' | grep -v grep
ls -d /sys/fs/cgroup/mxd 2>/dev/null
ls /proc/sys/fs/binfmt_misc 2>/dev/null | grep mxd-
for l in /sys/block/loop*/loop/backing_file; do [ -e "$l" ] && cat "$l"; done
grep mxd /proc/mounts
ip -o link | grep -vE ' (lo|eth0|sit0|ip6tnl0|tunl0|gre0|gretap0|erspan0|ip_vti0|ip6_vti0|ip6gre0|dummy0|ifb[01]|bond0)[:@]'
netstat -ltn | grep -E ':(23750|8088) '
echo "left-over check done"
