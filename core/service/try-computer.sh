#!/bin/sh
# Tries the service with a real interface on THIS computer: macOS or Windows, where a container can not help. It changes
# the network of the whole system and takes it down in between, so it is only for a machine that is thrown away
# afterwards, see .github/workflows/tunnel.yml. The folder has the programs that the workflow builds:
#
#   core/service/try-computer.sh FOLDER TESTS
set -eu
[ "${CI:-}" = true ] || { echo "only for a machine that nobody needs afterwards" >&2; exit 1; }
cd "$1"
rm -rf world
mkdir world
# The sockets of the service are tied to the real interface. From there macOS lets UDP to 127.0.0.1 through, but not to an
# address of its own, and Windows the other way round.
case $(uname -s) in
    Darwin) as=sudo here=$PWD address=127.0.0.1 ;;
    *)
        as= here=$(cygpath -w "$PWD")
        address=$(powershell -NoProfile -Command "(Get-NetRoute 0.0.0.0/0 | Sort-Object RouteMetric | Select-Object -First 1 | Get-NetIPAddress -AddressFamily IPv4).IPAddress" | tr -d '\r')
        ;;
esac
PLACEBO_HERE=$address PLACEBO_SERVE=world ./servers.test* -test.run 'TestServeComputer$' -test.timeout 0 >servers.log 2>&1 &
servers=$!
trap 'kill $servers' EXIT
$as env PLACEBO_TRY="$here" ./service.test* -test.v -test.count 1 -test.timeout 10m -test.run "$2" || {
    tail -20 servers.log
    exit 1
}
