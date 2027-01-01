package core

import (
	"archive/zip"
	"bytes"
	"crypto/rand"
	"errors"
	"io"
	"maps"
	"path"
	"slices"
	"strings"
	"time"
	"unicode/utf8"

	"golang.org/x/crypto/argon2"
	"golang.org/x/crypto/chacha20poly1305"
)

// A pack is a zip archive of texts, so that other programs can use what is inside. With a password it is the same
// archive inside of sealMark, a salt, a nonce and XChaCha20-Poly1305, the key comes from Argon2id.

const (
	sealMark = "placebo sealed 1\n"
	saltSize = 16

	// The limits are for a file from a stranger, a real one is far below.
	largestPack   = 4 << 20
	largestInside = 16 << 20
	manyFiles     = 1000
)

func sealKey(password string, salt []byte) []byte {
	return argon2.IDKey([]byte(password), salt, 3, 64<<10, 4, chacha20poly1305.KeySize)
}

// Pack puts texts into one file, sealed when there is a password.
func Pack(files map[string]string, password string) ([]byte, error) {
	var b bytes.Buffer
	z := zip.NewWriter(&b)
	for _, name := range slices.Sorted(maps.Keys(files)) {
		w, err := z.CreateHeader(&zip.FileHeader{Name: name, Method: zip.Deflate, Modified: time.Now().UTC()})
		if err != nil {
			return nil, err
		}
		if _, err := io.WriteString(w, files[name]); err != nil {
			return nil, err
		}
	}
	if err := z.Close(); err != nil {
		return nil, err
	}
	if password == "" {
		return b.Bytes(), nil
	}
	head := make([]byte, saltSize+chacha20poly1305.NonceSizeX)
	_, _ = rand.Read(head) // never fails
	seal, err := chacha20poly1305.NewX(sealKey(password, head[:saltSize]))
	if err != nil {
		return nil, err
	}
	return seal.Seal(append([]byte(sealMark), head...), head[saltSize:], b.Bytes(), []byte(sealMark)), nil
}

// Unpack returns the texts of a file. What is not an archive comes back as one text without a name.
func Unpack(data []byte, password string) (map[string]string, error) {
	if len(data) > largestPack {
		return nil, problem("file-large")
	}
	if rest, ok := bytes.CutPrefix(data, []byte(sealMark)); ok {
		if password == "" {
			return nil, problem("password-needed")
		}
		const size = saltSize + chacha20poly1305.NonceSizeX
		if len(rest) < size {
			return nil, problem("file-broken")
		}
		seal, err := chacha20poly1305.NewX(sealKey(password, rest[:saltSize]))
		if err != nil {
			return nil, err
		}
		if data, err = seal.Open(nil, rest[saltSize:size], rest[size:], []byte(sealMark)); err != nil {
			return nil, problem("password-wrong") // or the file is broken, nobody can tell
		}
	}
	if !bytes.HasPrefix(data, []byte("PK")) {
		text, ok := textOf(data)
		if !ok {
			return nil, problem("file-unknown")
		}
		return map[string]string{"": text}, nil
	}
	z, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil && !errors.Is(err, zip.ErrInsecurePath) { // nothing is written to a disk
		return nil, problem("file-broken")
	}
	if len(z.File) > manyFiles {
		return nil, problem("file-large")
	}
	files, left := map[string]string{}, int64(largestInside)
	for _, f := range z.File {
		name := path.Base(strings.ReplaceAll(f.Name, `\`, "/"))
		if f.FileInfo().IsDir() || strings.HasPrefix(name, ".") || strings.HasPrefix(f.Name, "__MACOSX/") {
			continue
		}
		r, err := f.Open()
		if err != nil {
			return nil, problem("file-broken")
		}
		content, err := io.ReadAll(io.LimitReader(r, left+1))
		r.Close()
		if err != nil {
			return nil, problem("file-broken")
		}
		if left -= int64(len(content)); left < 0 { // the sizes in the archive may lie
			return nil, problem("file-large")
		}
		if text, ok := textOf(content); ok { // pictures and programs are of no use here
			files[name] = text
		}
	}
	return files, nil
}

func textOf(data []byte) (string, bool) {
	data = bytes.TrimPrefix(data, []byte("\xef\xbb\xbf"))
	return string(data), utf8.Valid(data) && !bytes.ContainsRune(data, 0)
}
