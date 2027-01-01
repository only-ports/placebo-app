package core

import (
	"reflect"
	"testing"
)

func TestCleanSite(t *testing.T) {
	for text, want := range map[string]string{
		"https://Example.com/a?b": "example.com", "*.site.example": "site.example", ".zone": "zone", "b\u00fccher.example:8080": "xn--bcher-kva.example",
		"203.0.113.9": "203.0.113.9", "http://203.0.113.9:80/x": "203.0.113.9", "203.0.113.9/24": "203.0.113.0/24", "203.0.113.9/32": "203.0.113.9",
		"2001:DB8::1": "2001:db8::1", "https://[2001:db8::1]:443/": "2001:db8::1", "2001:db8::1/32": "2001:db8::/32", "::ffff:203.0.113.9/120": "203.0.113.0/24",
		"": "", "a b": "", "203.0.113.9/40": "", "a,b": "",
	} {
		if got, err := CleanSite(text); got != want || (err == nil) != (want != "") {
			t.Errorf("%q: %q %v", text, got, err)
		}
	}
	good, wrong := CleanSites([]string{"a.example", " *.A.example ", "b,c", "::1"})
	if !reflect.DeepEqual(good, []string{"a.example", "::1"}) || !reflect.DeepEqual(wrong, []string{"b,c"}) {
		t.Error(good, wrong)
	}
}

func TestSiteSet(t *testing.T) {
	set, err := newSiteSet([]string{"zone", "site.example", "203.0.113.0/24", "2001:db8::1"})
	if err != nil {
		t.Fatal(err)
	}
	for host, want := range map[string]bool{"zone": true, "a.zone": true, "b.site.example": true, "example": false, "mysite.example": false,
		"203.0.113.200": true, "203.0.114.1": false, "2001:db8::1": true, "2001:db8::2": false, "": false} {
		if set.has(host) != want {
			t.Error(host)
		}
	}
	if (siteSet{}).has("a.b") || (siteSet{}).has("203.0.113.1") {
		t.Error("an empty set has something")
	}
}
