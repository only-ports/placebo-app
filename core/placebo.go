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

func (c placeboConfig) secret() []byte { return c.link.Key[:] }

func (c placeboConfig) open() (way, error) { return placebo.NewClient(placebo.ClientFrom(c.link)) }
