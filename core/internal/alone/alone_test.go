// Package alone uses the core like the app does. The tests of the core import more of Xray than the core itself, so they
// can not notice that something is missing in the app.
package alone

import (
	"context"
	"net"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/only-ports/placebo-app/core"
)

// Every kind of a link has to come as far as the network.
func TestLinksDial(t *testing.T) {
	const id, key = "0e0a5a4e-6c0f-4a3b-9c55-0a7d0f3f0a11", "AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA"
	reality := "security=reality&sni=www.example.com&fp=chrome&pbk=" + key + "&sid=0123456789abcdef"
	for name, query := range map[string]string{
		"raw":         "type=tcp&security=none",
		"vision":      "type=tcp&flow=xtls-rprx-vision&" + reality,
		"xhttp":       "type=xhttp&path=%2F&mode=auto&" + reality,
		"ws":          "type=ws&path=%2F&security=tls&sni=www.example.com",
		"httpupgrade": "type=httpupgrade&path=%2F&security=tls&sni=www.example.com",
		"grpc":        "type=grpc&serviceName=a&security=tls&sni=www.example.com",
	} {
		t.Run(name, func(t *testing.T) {
			ln, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			defer ln.Close()
			ctx, enough := context.WithTimeout(t.Context(), 10*time.Second)
			defer enough()
			came := make(chan struct{})
			go func() {
				if c, err := ln.Accept(); err == nil {
					close(came)
					c.Close()
					enough()
				}
			}()
			link := url.URL{Scheme: "vless", User: url.User(id), Host: ln.Addr().String(), RawQuery: query}
			_, err = core.Check(ctx, link.String())
			select {
			case <-came:
			default:
				t.Error("nobody has come:", err)
			}
			if err == nil || strings.Contains(err.Error(), "registered") {
				t.Error(err)
			}
		})
	}
}
