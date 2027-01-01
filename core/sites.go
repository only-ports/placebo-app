package core

import (
	"net/netip"
	"slices"
	"strconv"
	"strings"

	"golang.org/x/net/idna"
)

// siteSet holds domains and addresses. A domain includes everything below it, so "example" is the whole zone.
type siteSet struct {
	names map[string]bool
	nets  []netip.Prefix
}

// CleanSite accepts what people paste: links, "*.site.com", names in any alphabet, addresses and networks.
func CleanSite(text string) (string, error) {
	s := strings.ToLower(strings.TrimSpace(text))
	if _, after, ok := strings.Cut(s, "://"); ok {
		s = after
	} else if net, err := netip.ParsePrefix(s); err == nil {
		return shortNet(net), nil
	} else if ip, err := netip.ParseAddr(s); err == nil {
		return ip.WithZone("").Unmap().String(), nil
	}
	s, rest, _ := strings.Cut(s, "/")
	if to, err := netip.ParseAddrPort(s); err == nil {
		return to.Addr().WithZone("").Unmap().String(), nil
	}
	if ip, err := netip.ParseAddr(strings.Trim(s, "[]")); err == nil {
		if _, err := strconv.Atoi(rest); err == nil { // a network with a mistake, and not one address
			return "", problem("site-wrong", "site", strings.TrimSpace(text))
		}
		return ip.WithZone("").Unmap().String(), nil
	}
	s, _, _ = strings.Cut(s, ":")
	s = strings.Trim(strings.TrimPrefix(s, "*."), ".")
	out, err := idna.Lookup.ToASCII(s)
	if err != nil || out == "" || strings.ContainsAny(out, " ,;/") {
		return "", problem("site-wrong", "site", strings.TrimSpace(text))
	}
	return out, nil
}

func shortNet(net netip.Prefix) string {
	if ip := net.Addr(); ip.Is4In6() && net.Bits() >= 96 {
		net = netip.PrefixFrom(ip.Unmap(), net.Bits()-96)
	}
	if net.IsSingleIP() {
		return net.Addr().String()
	}
	return net.Masked().String()
}

// CleanSites cleans a whole list. It leaves out what it does not understand and returns that too.
func CleanSites(list []string) (good, wrong []string) {
	good, wrong = []string{}, []string{}
	seen := map[string]bool{}
	for _, text := range list {
		site, err := CleanSite(text)
		switch {
		case err != nil:
			wrong = append(wrong, strings.TrimSpace(text))
		case !seen[site]:
			seen[site] = true
			good = append(good, site)
		}
	}
	return good, wrong
}

func newSiteSet(list []string) (siteSet, error) {
	set := siteSet{names: map[string]bool{}}
	for _, s := range list {
		name, err := CleanSite(s)
		if err != nil {
			return siteSet{}, err
		}
		if net, err := netip.ParsePrefix(name); err == nil {
			set.nets = append(set.nets, net)
		} else if ip, err := netip.ParseAddr(name); err == nil {
			set.nets = append(set.nets, netip.PrefixFrom(ip, ip.BitLen()))
		} else {
			set.names[name] = true
		}
	}
	return set, nil
}

// has takes a name or an address, whatever an application has asked for. The address of a name is not looked up.
func (s siteSet) has(host string) bool {
	if ip, err := netip.ParseAddr(host); err == nil {
		return slices.ContainsFunc(s.nets, func(net netip.Prefix) bool { return net.Contains(ip.Unmap()) })
	}
	for {
		if s.names[host] {
			return true
		}
		_, parent, ok := strings.Cut(host, ".")
		if !ok {
			return false
		}
		host = parent
	}
}
