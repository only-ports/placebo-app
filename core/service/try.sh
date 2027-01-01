#!/bin/sh
# Tries the service with a real interface in a container: every protocol, ordinary programs, moves, a crash. It needs
# Docker and Go, nothing leaves this computer and nothing changes in it:
#
#   core/service/try.sh [name of a test]
#
# GOGC and GOMEMLIMIT are handed on to the service, to see how little memory it can live with.
#
# There are two containers in a network without a way out. The first one is the router of that network, and behind it
# are servers of all protocols, the DNS server and a site, see TestServeWorld. In the second one the service is started
# like on a computer, and what programs do there is in try_linux_test.go. It may change its network, and only its own.
# After that comes a container with systemd, where the service installs itself.
set -eu
cd "$(dirname "$0")/.."
arch=$(docker version --format '{{.Server.Arch}}')
work=$(mktemp -d)
name=placebo-try-$$
trap 'docker rm -f $name-world $name-computer $name-systemd >/dev/null 2>&1; docker network rm $name >/dev/null 2>&1; docker volume rm $name >/dev/null 2>&1; rm -rf "$work"' EXIT
trap 'exit 1' INT TERM
mkdir "$work/world"
export CGO_ENABLED=0 GOOS=linux GOARCH="$arch"
go build -trimpath -ldflags "-s -w -X main.version=try" -o "$work/placebo-service" ./service &
go test -c -o "$work/world.test" . &
go test -c -o "$work/service.test" ./service &
wait
ls "$work/placebo-service" "$work/world.test" "$work/service.test" >/dev/null
# A volume and not a folder of this computer: not every Docker sees these.
docker volume create $name >/dev/null
docker create --name $name-world --network none -v $name:/try alpine:3.23 true >/dev/null
docker cp -q "$work/." $name-world:/try
docker rm $name-world >/dev/null
docker network create --internal --subnet 198.51.100.0/24 $name >/dev/null
docker run -d --name $name-world --network $name --ip 198.51.100.2 -v $name:/try -e PLACEBO_HERE=203.0.113.50 -e PLACEBO_WORLD=/try/world \
    --cap-add NET_ADMIN alpine:3.23 sh -c "ip address add 203.0.113.50/32 dev lo && exec /try/world.test -test.run 'TestServeWorld$' -test.timeout 0" >/dev/null
own="--cap-add NET_ADMIN --device /dev/net/tun --security-opt systempaths=unconfined --security-opt apparmor=unconfined"
fail() {
    docker logs --tail 50 $name-world
    exit 1
}
docker run --name $name-computer --network $name --ip 198.51.100.3 -v $name:/try -e PLACEBO_TRY=/try -e GOGC -e GOMEMLIMIT $own \
    alpine:3.23 /try/service.test -test.v -test.count 1 -test.timeout 15m -test.run "${1:-.}" || fail
docker rm $name-computer >/dev/null
# systemd wants to have its groups of processes, and this image has no tool for routes.
docker run -d --name $name-systemd --network $name --ip 198.51.100.4 -v $name:/try $own --cap-add SYS_ADMIN --security-opt seccomp=unconfined \
    --cgroupns private --tmpfs /run --tmpfs /tmp -e container=docker --entrypoint sh almalinux/8-init \
    -c 'mount -o remount,rw /sys/fs/cgroup; exec /sbin/init' >/dev/null
docker run --rm --network container:$name-systemd --cap-add NET_ADMIN alpine:3.23 ip route replace default via 198.51.100.2
docker exec -e PLACEBO_TRY=/try -e PLACEBO_SYSTEMD=1 $name-systemd /try/service.test -test.v -test.count 1 -test.timeout 5m -test.run "${1:-TestTry}" || fail
