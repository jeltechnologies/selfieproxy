package boringproxy

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"path"
	"strings"
)

// authException gives the URL paths covered by Path a gate of their own, which completely
// replaces the tunnel's. Method is always given, so that a missing password or token can never
// be mistaken for an open path.
type authException struct {
	Path        string `json:"path"`
	Method      string `json:"method"`
	SsoGroups   string `json:"sso_groups,omitempty"`
	OidcClient  string `json:"oidc_client,omitempty"`
	Username    string `json:"username,omitempty"`
	Password    string `json:"password,omitempty"`
	TokenHeader string `json:"token_header,omitempty"`
	TokenValue  string `json:"token_value,omitempty"`
}

const (
	authMethodSso   = "sso"
	authMethodBasic = "basic"
	authMethodToken = "token"
	authMethodNone  = "none"
)

// parseAuthExceptions reads Tunnel.AuthExceptions, a JSON array of authException. Anything
// that can't be enforced exactly as written is an error, since ignoring it could leave a
// path open.
func parseAuthExceptions(encoded string) ([]authException, error) {
	if encoded == "" {
		return nil, nil
	}

	var exceptions []authException
	if err := json.Unmarshal([]byte(encoded), &exceptions); err != nil {
		return nil, fmt.Errorf("invalid authentication exceptions: %w", err)
	}
	for _, e := range exceptions {
		if !strings.HasPrefix(e.Path, "/") {
			return nil, errors.New("the path of an authentication exception must start with a slash")
		}
		if e.OidcClient != "" && e.Method != authMethodSso {
			return nil, fmt.Errorf("authentication exception %s: an OIDC client requires single sign on", e.Path)
		}
		switch e.Method {
		case authMethodSso, authMethodNone:
		case authMethodBasic:
			if e.Username == "" || e.Password == "" {
				return nil, fmt.Errorf("authentication exception %s: username and password required", e.Path)
			}
		case authMethodToken:
			if e.TokenValue == "" {
				return nil, fmt.Errorf("authentication exception %s: token required", e.Path)
			}
		default:
			return nil, fmt.Errorf("authentication exception %s: unknown method", e.Path)
		}
	}

	return exceptions, nil
}

// errAmbiguousPath means that the server behind the tunnel might read the path as one with
// a different gate than the one that would be checked here.
var errAmbiguousPath = errors.New("ambiguous path")

// tunnelForPath returns the tunnel with the gate that applies to the request's path: that of
// the matching exception, or else the tunnel's own. Both the single sign on check in
// boringproxy.go's dispatch and checkTunnelAuth work on the result.
//
// A path that isn't recognised as an exception gets the tunnel's own gate, and that may well
// be none. So the decision must hold however the server behind the tunnel reads the path: if
// one of the readings in pathReadings has another gate, the request is refused.
func tunnelForPath(tunnel Tunnel, u *url.URL) (Tunnel, error) {

	exceptions, err := parseAuthExceptions(tunnel.AuthExceptions)
	if err != nil || len(exceptions) == 0 {
		return tunnel, err
	}

	readings := pathReadings(u)
	chosen := findAuthException(exceptions, readings[0])
	for _, reading := range readings[1:] {
		if !sameGate(chosen, findAuthException(exceptions, reading)) {
			return tunnel, errAmbiguousPath
		}
	}

	if chosen == nil {
		return tunnel, nil
	}

	tunnel.SsoProtected, tunnel.SsoGroups, tunnel.OidcClient = false, "", ""
	tunnel.AuthUsername, tunnel.AuthPassword = "", ""
	tunnel.AuthTokenHeader, tunnel.AuthTokenValue = "", ""
	switch chosen.Method {
	case authMethodSso:
		tunnel.SsoProtected, tunnel.SsoGroups, tunnel.OidcClient = true, chosen.SsoGroups, chosen.OidcClient
	case authMethodBasic:
		tunnel.AuthUsername, tunnel.AuthPassword = chosen.Username, chosen.Password
	case authMethodToken:
		tunnel.AuthTokenHeader, tunnel.AuthTokenValue = chosen.TokenHeader, chosen.TokenValue
	}
	tunnel.matchedException = chosen.Path
	return tunnel, nil
}

func sameGate(a, b *authException) bool {
	if a == nil || b == nil {
		return a == b
	}
	x, y := *a, *b
	x.Path, y.Path = "", ""
	return x == y
}

// pathReadings lists the ways a server may read the path, the usual one first: decoded and
// with . and .. resolved.
func pathReadings(u *url.URL) []string {
	readings := []string{cleanPath(u.Path)}

	// Not resolving . and .. at all.
	unresolved := u.Path
	for strings.Contains(unresolved, "//") {
		unresolved = strings.ReplaceAll(unresolved, "//", "/")
	}
	if strings.Contains(unresolved+"/", "/./") || strings.Contains(unresolved+"/", "/../") {
		readings = append(readings, unresolved)
	}

	// Taking an encoded slash as an ordinary character. NUL stands for it: no pattern can
	// contain one.
	escaped := u.EscapedPath()
	if upper := strings.ToUpper(escaped); strings.Contains(upper, "%2F") {
		marked := strings.NewReplacer("%2F", "%00", "%2f", "%00").Replace(escaped)
		if decoded, err := url.PathUnescape(marked); err == nil {
			readings = append(readings, cleanPath(decoded))
		}
	}

	// Taking a backslash as a slash (Windows).
	if strings.Contains(u.Path, `\`) {
		readings = append(readings, cleanPath(strings.ReplaceAll(u.Path, `\`, "/")))
	}

	// Leaving out ;parameters (Java servers).
	if strings.Contains(u.Path, ";") {
		segments := strings.Split(u.Path, "/")
		for i, segment := range segments {
			segments[i], _, _ = strings.Cut(segment, ";")
		}
		readings = append(readings, cleanPath(strings.Join(segments, "/")))
	}

	return readings
}

// cleanPath is path.Clean, except that it keeps a trailing slash so a literal "/docs/"
// pattern still matches. The request itself is always forwarded exactly as it arrived.
func cleanPath(urlPath string) string {
	cleaned := path.Clean("/" + urlPath)
	if strings.HasSuffix(urlPath, "/") && cleaned != "/" {
		cleaned += "/"
	}
	return cleaned
}

// findAuthException returns the most specific exception covering a path, nil without one. A
// pattern without wildcards is the most specific, then the one with the most other
// characters, then the first.
func findAuthException(exceptions []authException, urlPath string) *authException {
	var best *authException
	bestExact, bestLength := false, 0
	for i := range exceptions {
		e := &exceptions[i]
		if !e.covers(urlPath) {
			continue
		}
		stars := strings.Count(e.Path, "*")
		exact, length := stars == 0, len(e.Path)-stars
		if best == nil || exact && !bestExact || exact == bestExact && length > bestLength {
			best, bestExact, bestLength = e, exact, length
		}
	}
	return best
}

// covers reports whether the exception's pattern matches a path.
//
// A trailing "/*" means the whole folder: "/ext/*" covers "/ext", "/ext/" and
// "/ext/api/widget/123.js" alike, since that is what an admin writing it means -- and
// without "/ext" itself, the backend's usual "/ext" -> "/ext/" redirect would never get
// past the gate. A "*" anywhere else stays within one path segment, so "/login*" can't be
// widened into "/login/secret". There is deliberately no "**": it confused more than it
// helped.
//
// A protected exception matches regardless of case and of a trailing slash, since many
// servers don't care about either and would otherwise serve /Admin without the gate on
// /admin. An open one only matches exactly.
func (e *authException) covers(urlPath string) bool {
	pattern := e.Path
	if e.Method != authMethodNone {
		pattern = strings.ToLower(pattern)
		urlPath = strings.ToLower(urlPath)
		if !strings.HasSuffix(pattern, "/*") {
			pattern = strings.TrimSuffix(pattern, "/")
			urlPath = strings.TrimSuffix(urlPath, "/")
		}
	}
	if folder, ok := strings.CutSuffix(pattern, "/*"); ok {
		return folderMatch(folder, urlPath)
	}
	return globMatch(pattern, urlPath)
}

// writeTunnelForPathError answers a request for which tunnelForPath found no gate it can
// safely apply.
func writeTunnelForPathError(w http.ResponseWriter, err error) {
	if errors.Is(err, errAmbiguousPath) {
		http.Error(w, "Bad request path", http.StatusBadRequest)
		return
	}
	http.Error(w, "Invalid authentication exceptions", http.StatusInternalServerError)
}
