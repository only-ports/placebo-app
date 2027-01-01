package core

import (
	"errors"
	"strings"
	"testing"
	"time"
)

// The app for Android reads exactly this.
func TestRemote(t *testing.T) {
	r := NewRemote()
	for _, c := range []struct{ got, want string }{
		{string(r.Ask("read", []byte(`{"text":"hello"}`))), `{"problem":{"code":"link-unknown"}}`},
		{string(r.Ask("site", []byte(`{"text":"https://Example.com/"}`))), `{"site":"example.com"}`},
		{string(r.Ask("check", []byte(`{"text":"hello"}`))), `{"problem":{"code":"link-unknown"}}`},
		{string(r.Ask("list", []byte(`{"id":"a","text":"hello","phone":0}`))), `{"problem":{"code":"link-unknown"}}`},
		{string(r.Ask("set", []byte(`{"settings":{"servers":[],"chosen":"","goesOn":false,"sites":["example.com"],"only":false}}`))), `{}`},
		{string(r.Ask("set", []byte(`{"settings":{"sites":["a b"]}}`))), `{"problem":{"code":"site-wrong","values":{"site":"a b"}}}`},
		{string(r.Ask("journal", nil)), `[]`},
		{string(r.Ask("status", []byte(`{"seen":-1,"wait":3600000}`))), `{"version":0,"phase":"off","server":"","since":0,"took":0,"problem":null,"in":0,"out":0,"sites":[],"paths":[],"quic":""}`},
		{string(r.Ask("sites", []byte(`{"texts":["*.b.example","b.example","a b","10.1.2.3/8"]}`))), `{"sites":["b.example","10.0.0.0/8"],"wrong":["a b"]}`},
		{string(r.Ask("unpack", []byte(`{"data":"aGk=","password":""}`))), `{"files":{"":"hi"}}`},
		{string(r.Ask("network", []byte(`{}`))), `{"addresses":["198.18.0.1/30","fd19::1/126"],"dns":"198.18.0.2","mtu":9000}`},
		{string(r.Ask("else", nil)), `{"problem":{"code":"request-wrong","values":{"detail":"there is no such method"}}}`},
		{string(Answer(nil, errors.New("anything"))), `{"problem":{"code":"no-answer"}}`},
	} {
		if c.got != c.want {
			t.Errorf("got %s\nwant %s", c.got, c.want)
		}
	}
	start := time.Now()
	go func() {
		time.Sleep(20 * time.Millisecond)
		r.change(func(s *Status) { s.Phase = Connecting })
	}()
	if got := string(r.Ask("status", []byte(`{"seen":0,"wait":60000}`))); !strings.HasPrefix(got, `{"version":1,"phase":"connecting"`) || time.Since(start) > 10*time.Second {
		t.Error(got)
	}
	if got := string(r.Ask("status", []byte(`{"seen":1,"wait":1}`))); !strings.HasPrefix(got, `{"version":1,`) {
		t.Error(got)
	}
}
