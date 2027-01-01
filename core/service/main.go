// The service runs the core on a computer as a tunnel for the whole system. It has no window: whoever draws one talks
// to it over a socket, see channel.go, and may close while the tunnel goes on.
package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/signal"
	"runtime/debug"
	"syscall"

	_ "golang.org/x/crypto/x509roots/fallback" // used when the certificates of the system can not be read

	"github.com/only-ports/placebo-app/core"
)

// version is set by the build: -ldflags "-X main.version=1.2". A window compares it with the one that runs.
var version = "dev"

const usage = `Usage:
  placebo-service run [--socket PATH] [--helper]
  placebo-service install
  placebo-service uninstall
  placebo-service version

run           waits for a window at the socket
  --socket    another place for it than the usual one
  --helper    without rights and without a tunnel, only for the user who has started it, until its input is closed
install       copies the program to a place of its own and starts it now and together with the system
uninstall     stops it, puts everything back and removes it
`

func main() {
	log.SetFlags(0)
	if err := command(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, "placebo-service:", err)
		os.Exit(1)
	}
}

var errUsage = errors.New("wrong arguments, see placebo-service help")

func command(args []string) error {
	if len(args) == 0 {
		return errUsage
	}
	if args[0] != "run" && len(args) > 1 {
		return errUsage
	}
	switch args[0] {
	case "run":
		f := flag.NewFlagSet("run", flag.ContinueOnError)
		f.SetOutput(io.Discard)
		socket := f.String("socket", "", "")
		isHelper := f.Bool("helper", false, "")
		if err := f.Parse(args[1:]); err != nil || f.NArg() > 0 || *isHelper && *socket == "" {
			return errUsage
		}
		if *socket == "" {
			*socket = usualSocket()
		}
		return start(*socket, *isHelper)
	case "install":
		return install()
	case "uninstall":
		return uninstall()
	case "version":
		fmt.Println(version)
		return nil
	case "help", "-h", "--help":
		fmt.Print(usage)
		return nil
	}
	return errUsage
}

// runHere serves until the system asks to stop, or the window that has started this helper is gone.
func runHere(socket string, isHelper bool) error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if isHelper {
		go func() {
			_, _ = io.Copy(io.Discard, os.Stdin)
			stop()
		}()
	}
	return serve(ctx, socket, isHelper)
}

// memory is a wish and not a limit. AmneziaWG has buffers of 64 KB, and without it hundreds of megabytes of them wait for
// the garbage collector after one large download.
const memory = 128 << 20

func serve(ctx context.Context, socket string, isHelper bool) error {
	if os.Getenv("GOMEMLIMIT") == "" {
		debug.SetMemoryLimit(memory)
	}
	core.SetOutside(nil)
	computer := newComputer()
	t := newTunnel(core.NewRemote(), computer, !isHelper && computer.mayTunnel())
	ln, err := listen(socket, t.may)
	if err != nil {
		return err
	}
	defer ln.Close()
	if t.may { // a service that was killed has left something behind
		if err := computer.putBack(); err != nil {
			log.Println("putting back what was left over:", err)
		}
	}
	log.Println("placebo-service", version, "waits at", socket)
	go (&channel{tunnel: t}).serve(ln)
	<-ctx.Done()
	return t.stop()
}
