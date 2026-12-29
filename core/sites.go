package core

import (
	"net/netip"
	"strings"

	"golang.org/x/net/idna"
)

// siteSet holds domains. A domain includes everything below it, so "example" is the whole zone.
type siteSet map[string]bool

// CleanSite accepts what people paste: links, "*.site.com", names in any alphabet.
func CleanSite(text string) (string, error) {
	s := strings.ToLower(strings.TrimSpace(text))
	if _, after, ok := strings.Cut(s, "://"); ok {
		s = after
	}
	s, _, _ = strings.Cut(s, "/")
	s, _, _ = strings.Cut(s, ":")
	s = strings.Trim(strings.TrimPrefix(s, "*."), ".")
	out, err := idna.Lookup.ToASCII(s)
	if _, number := netip.ParseAddr(out); err != nil || out == "" || number == nil || strings.ContainsAny(out, " ,;") {
		return "", problem("site-wrong", "site", strings.TrimSpace(text))
	}
	return out, nil
}

func newSiteSet(list []string) (siteSet, error) {
	set := siteSet{}
	for _, s := range list {
		name, err := CleanSite(s)
		if err != nil {
			return nil, err
		}
		set[name] = true
	}
	return set, nil
}

func (s siteSet) has(name string) bool {
	for {
		if s[name] {
			return true
		}
		_, parent, ok := strings.Cut(name, ".")
		if !ok {
			return false
		}
		name = parent
	}
}
