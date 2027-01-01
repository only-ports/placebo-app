package core

import (
	"archive/zip"
	"bytes"
	"encoding/base64"
	"maps"
	"strings"
	"testing"
)

func TestPack(t *testing.T) {
	files := map[string]string{"settings.json": `{"a":1}`, "servers.txt": "vless://x#\U0001F600"}
	for _, password := range []string{"", "a password"} {
		data, err := Pack(files, password)
		if err != nil {
			t.Fatal(err)
		}
		if bytes.HasPrefix(data, []byte("PK")) != (password == "") {
			t.Error("other programs read an open file, and nobody a sealed one")
		}
		got, err := Unpack(data, password)
		if err != nil || !maps.Equal(got, files) {
			t.Error(got, err)
		}
		if password == "" {
			continue
		}
		if _, err := Unpack(data, ""); CodeOf(err) != "password-needed" {
			t.Error(err)
		}
		if _, err := Unpack(data, "another"); CodeOf(err) != "password-wrong" {
			t.Error(err)
		}
		if _, err := Unpack(data[:30], password); CodeOf(err) != "file-broken" {
			t.Error(err)
		}
	}
}

func TestUnpackStrange(t *testing.T) {
	archive := func(add func(z *zip.Writer)) []byte {
		var b bytes.Buffer
		z := zip.NewWriter(&b)
		add(z)
		z.Close()
		return b.Bytes()
	}
	put := func(z *zip.Writer, name, text string) {
		w, err := z.Create(name)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = w.Write([]byte(text))
	}
	got, err := Unpack(archive(func(z *zip.Writer) {
		put(z, "../../home.conf", "a")
		put(z, "folder/", "")
		put(z, `folder\phone.conf`, "\xef\xbb\xbfb")
		put(z, "__MACOSX/home.conf", "c")
		put(z, ".hidden", "d")
		put(z, "picture.png", "\x89PNG\x00")
	}), "")
	if err != nil || !maps.Equal(got, map[string]string{"home.conf": "a", "phone.conf": "b"}) {
		t.Errorf("%q %v", got, err)
	}
	for name, c := range map[string]struct {
		data []byte
		want string
	}{
		"a bomb": {archive(func(z *zip.Writer) { put(z, "a", strings.Repeat("x", largestInside+1)) }), "file-large"},
		"many files": {archive(func(z *zip.Writer) {
			for range manyFiles + 1 {
				put(z, "a", "")
			}
		}), "file-large"},
		"a large file":    {make([]byte, largestPack+1), "file-large"},
		"half an archive": {[]byte("PK\x03\x04 and nothing"), "file-broken"},
		"a picture":       {[]byte("\x89PNG\x00"), "file-unknown"},
	} {
		if _, err := Unpack(c.data, ""); CodeOf(err) != c.want {
			t.Error(name, err)
		}
	}
	if got, err := Unpack([]byte("hello"), "not needed"); err != nil || got[""] != "hello" {
		t.Error(got, err)
	}
}

func TestReadWrapped(t *testing.T) {
	link := placeboServer(t)
	found, err := Read(base64.URLEncoding.EncodeToString([]byte(link + "\n" + link)))
	if err != nil || len(found) != 1 || found[0].Text != link {
		t.Error(found, err)
	}
	if _, err := Read(base64.StdEncoding.EncodeToString([]byte("https://a b"))); CodeOf(err) != "link-unknown" {
		t.Error(err)
	}
}
