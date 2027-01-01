package core

import (
	"github.com/only-ports/placebo"
)

type placeboConfig struct {
	link placebo.Link
	text string
}

func parsePlacebo(text string) (config, error) {
	link, err := placebo.ParseLink(text)
	if err != nil {
		return nil, problem("link-damaged", "detail", err)
	}
	return placeboConfig{link, text}, nil
}

func (c placeboConfig) found() Found {
	return Found{Title: c.link.Title, Protocol: Placebo, Address: c.link.Addresses[0], Text: c.text}
}

func (c placeboConfig) path() Path { return Path{} }

func (c placeboConfig) secret() []byte { return c.link.Key[:] }

func (c placeboConfig) open() (way, error) {
	settings := placebo.ClientFrom(c.link)
	settings.Dial = dialOutside
	return placebo.NewClient(settings)
}

// pathsOf tells how traffic goes now, and how the network treats HTTP/3 when there is a choice.
func pathsOf(l *live) ([]Path, placebo.QUICState) {
	p, ok := l.way.(*placebo.Client)
	if !ok {
		return []Path{l.path}, placebo.QUICUnknown
	}
	s := p.Status()
	out := []Path{}
	for _, one := range []struct {
		name, over string
		placebo.Carried
	}{{"HTTP/3", "UDP", s.ByHTTP3}, {"HTTP/2", "TCP", s.ByHTTP2}} {
		if one.Connections > 0 || one.In+one.Out > 0 {
			out = append(out, Path{one.name, one.over, one.In, one.Out})
		}
	}
	return out, s.QUIC
}
