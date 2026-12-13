package boringproxy

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"

	"github.com/caddyserver/certmagic"
)

const certificatesPrefix = "certificates/"

// CertificateFiles maps a certmagic storage key (certificates/<issuer>/<domain>/<domain>.crt|.key|.json)
// to the file's bytes, base64 in JSON.
type CertificateFiles map[string][]byte

// exportCertificates returns every certificate, private key and metadata file in storage.
// ACME accounts are left out on purpose: certmagic uses the most recently written account, so
// importing one would switch the target server's account (see cert_events.go).
func exportCertificates(ctx context.Context, storage certmagic.Storage) (CertificateFiles, error) {
	files := CertificateFiles{}
	keys, err := storage.List(ctx, strings.TrimSuffix(certificatesPrefix, "/"), true)
	if err != nil {
		if strings.Contains(err.Error(), "no such file") {
			return files, nil
		}
		return nil, err
	}
	for _, key := range keys {
		if !isCertificateKey(key) {
			continue
		}
		info, err := storage.Stat(ctx, key)
		if err != nil || !info.IsTerminal {
			continue
		}
		data, err := storage.Load(ctx, key)
		if err != nil {
			return nil, err
		}
		files[key] = data
	}
	return files, nil
}

// importCertificates stores every file that isn't there yet and returns how many it stored.
// An existing certificate is never overwritten: it's either the same one or newer.
func importCertificates(ctx context.Context, storage certmagic.Storage, files CertificateFiles) (int, error) {
	imported := 0
	for key, data := range files {
		if !isCertificateKey(key) || storage.Exists(ctx, key) {
			continue
		}
		if err := storage.Store(ctx, key, data); err != nil {
			return imported, err
		}
		imported++
	}
	return imported, nil
}

func isCertificateKey(key string) bool {
	if !strings.HasPrefix(key, certificatesPrefix) || strings.Contains(key, "\\") {
		return false
	}
	parts := strings.Split(key, "/")
	if len(parts) != 4 {
		return false
	}
	for _, part := range parts {
		if part == "" || part == "." || part == ".." {
			return false
		}
	}
	return strings.HasSuffix(key, ".crt") || strings.HasSuffix(key, ".key") || strings.HasSuffix(key, ".json")
}

// handleCertificates exports (GET) or imports (POST) certificate storage, so the portal can put
// certificates in a homelab's configuration copy and restore them on a new server without
// asking the CA again. Admin-only, so the portal's internal token works.
func (a *RestApi) handleCertificates(w http.ResponseWriter, r *http.Request) {

	tokenData, ok := a.authenticate(w, r)
	if !ok {
		return
	}

	user, _ := a.db.GetUser(tokenData.Owner)
	if tokenData.Agent != "" || !user.IsAdmin {
		writeJSONError(w, 403, "Not authorized")
		return
	}

	switch r.Method {
	case "GET":
		files, err := exportCertificates(r.Context(), certmagic.Default.Storage)
		if err != nil {
			writeJSONError(w, 500, err.Error())
			return
		}
		writeJSON(w, 200, files)
	case "POST":
		var files CertificateFiles
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 64<<20)).Decode(&files); err != nil {
			writeJSONError(w, 400, "Invalid certificates: "+err.Error())
			return
		}
		imported, err := importCertificates(r.Context(), certmagic.Default.Storage, files)
		if err != nil {
			writeJSONError(w, 500, err.Error())
			return
		}
		writeJSON(w, 200, struct {
			Imported int `json:"imported"`
		}{imported})
	default:
		writeJSONError(w, 405, "Invalid method for /certificates")
	}
}
