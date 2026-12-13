package boringproxy

import (
	"context"
	"testing"

	"github.com/caddyserver/certmagic"
)

func TestCertificatesExportImportRoundTrip(t *testing.T) {
	ctx := context.Background()
	source := &certmagic.FileStorage{Path: t.TempDir()}
	prefix := "certificates/" + testIssuerKey + "/www.example.com/www.example.com"
	for _, ext := range []string{".crt", ".key", ".json"} {
		if err := source.Store(ctx, prefix+ext, []byte(ext)); err != nil {
			t.Fatal(err)
		}
	}
	if err := source.Store(ctx, "acme/"+testIssuerKey+"/users/default/default.key", []byte("account")); err != nil {
		t.Fatal(err)
	}

	files, err := exportCertificates(ctx, source)
	if err != nil {
		t.Fatal(err)
	}
	if len(files) != 3 {
		t.Fatalf("expected the 3 certificate files and no ACME account, got %v", files)
	}

	target := &certmagic.FileStorage{Path: t.TempDir()}
	if err := target.Store(ctx, prefix+".crt", []byte("newer")); err != nil {
		t.Fatal(err)
	}
	files["certificates/../../etc/passwd"] = []byte("x")
	files["acme/"+testIssuerKey+"/users/default/default.key"] = []byte("x")

	imported, err := importCertificates(ctx, target, files)
	if err != nil {
		t.Fatal(err)
	}
	if imported != 2 {
		t.Fatalf("expected 2 imported (existing .crt kept, unsafe keys skipped), got %d", imported)
	}
	if data, _ := target.Load(ctx, prefix+".crt"); string(data) != "newer" {
		t.Fatalf("existing certificate was overwritten: %s", data)
	}
	if target.Exists(ctx, "acme/"+testIssuerKey+"/users/default/default.key") {
		t.Fatal("ACME account must not be imported")
	}
}

func TestExportCertificatesEmptyStorage(t *testing.T) {
	files, err := exportCertificates(context.Background(), &certmagic.FileStorage{Path: t.TempDir()})
	if err != nil || len(files) != 0 {
		t.Fatalf("expected no files and no error, got %v %v", files, err)
	}
}
