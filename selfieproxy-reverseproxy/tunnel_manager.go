package boringproxy

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/pem"
	"errors"
	"fmt"
	"github.com/caddyserver/certmagic"
	"golang.org/x/crypto/ssh"
	"io/ioutil"
	"log"
	"os"
	"os/user"
	"strings"
	"sync"
	"time"
)

const (
	certRetryBaseInterval  = 1 * time.Hour
	certRetryMaxInterval   = 24 * time.Hour
	certRetryCheckInterval = 5 * time.Minute
)

func isManagedTlsTermination(tlsTermination string) bool {
	return tlsTermination == "server" || tlsTermination == "server-tls"
}

type TunnelManager struct {
	config          *Config
	db              *Database
	mutex           *sync.Mutex
	certConfig      *certmagic.Config
	user            *user.User
	selfSignedCerts *SelfSignedCertProvider
}

func NewTunnelManager(config *Config, db *Database, certConfig *certmagic.Config, selfSignedCerts *SelfSignedCertProvider) *TunnelManager {

	user, err := user.Current()
	if err != nil {
		log.Fatalf("Unable to get current user: %v", err)
	}

	if config.autoCerts {
		for domainName, tun := range db.GetTunnels() {
			if isManagedTlsTermination(tun.TlsTermination) {
				err = manageSync(context.Background(), certConfig, domainName)
				tun.CertPending = err != nil
				if err != nil {
					log.Println("CertMagic error at startup, will keep retrying in the background")
					log.Println(err)
				}
				db.SetTunnel(domainName, tun)
			}
		}
	}

	mutex := &sync.Mutex{}
	tunMan := &TunnelManager{config, db, mutex, certConfig, user, selfSignedCerts}

	if config.autoCerts {
		go tunMan.startCertRetryLoop()
	}

	return tunMan
}

// CertFallbackDecision is withSelfSignedFallback's predicate for the server: certFallbackSelfSigned
// for a domain with no tunnel at all, or a known tunnel still waiting on real cert issuance;
// certFallbackNone otherwise (a managed tunnel whose cert failed for some other reason, or an
// unmanaged TLS-termination mode that was never expecting a cert here in the first place).
func (m *TunnelManager) CertFallbackDecision(domain string) certFallback {
	tunnel, exists := m.db.GetTunnel(domain)
	if !exists {
		return certFallbackSelfSigned
	}
	if tunnel.CertPending && isManagedTlsTermination(tunnel.TlsTermination) {
		return certFallbackSelfSigned
	}
	return certFallbackNone
}

// startCertRetryLoop periodically retries certificate issuance for tunnels
// stuck with CertPending, e.g. after hitting a Let's Encrypt rate limit.
// Each domain backs off exponentially (capped) on repeated failure, since
// certmagic itself has no memory of Let's Encrypt's own rate-limit windows
// (which run hours to days) -- retrying too eagerly would just keep hitting
// the same limit.
func (m *TunnelManager) startCertRetryLoop() {
	backoff := map[string]time.Duration{}
	nextRetry := map[string]time.Time{}

	ticker := time.NewTicker(certRetryCheckInterval)
	defer ticker.Stop()

	for range ticker.C {
		now := time.Now()

		for domain, tun := range m.db.GetTunnels() {
			if !tun.CertPending || !isManagedTlsTermination(tun.TlsTermination) {
				delete(backoff, domain)
				delete(nextRetry, domain)
				continue
			}

			due, scheduled := nextRetry[domain]
			if !scheduled {
				// First time this loop has seen the domain pending -- it already
				// failed once (at creation or at startup), so don't retry again
				// this tick, just schedule the first background attempt.
				nextRetry[domain] = now.Add(certRetryBaseInterval)
				continue
			}

			if now.Before(due) {
				continue
			}

			err := manageSync(context.Background(), m.certConfig, domain)
			if err == nil {
				tun.CertPending = false
				m.db.SetTunnel(domain, tun)
				delete(backoff, domain)
				delete(nextRetry, domain)
				if m.selfSignedCerts != nil {
					m.selfSignedCerts.Forget(domain)
				}
				log.Printf("CertMagic: successfully obtained certificate for %s after retrying\n", domain)
				continue
			}

			next := backoff[domain] * 2
			if next == 0 {
				next = certRetryBaseInterval
			}
			if next > certRetryMaxInterval {
				next = certRetryMaxInterval
			}
			backoff[domain] = next
			nextRetry[domain] = now.Add(next)
			log.Printf("CertMagic: retry failed for %s, next attempt in %s\n", domain, next)
		}
	}
}

// retryFixedDomainCerts is startCertRetryLoop's counterpart for boringproxy's own
// fixed-purpose domains (admin, portal, sso, console) -- these are never Tunnel DB
// records, so they never appear in db.GetTunnels() and startCertRetryLoop above never
// sees them. A free function rather than a TunnelManager method since it has nothing
// to do with tunnels; called once at startup with whichever fixed domains failed their
// initial ManageSync (see boringproxy.go's main). Reuses the same backoff constants.
// Exits once every domain has obtained a real certificate.
func retryFixedDomainCerts(certConfig *certmagic.Config, domains []string) {
	backoff := map[string]time.Duration{}
	nextRetry := map[string]time.Time{}
	pending := map[string]bool{}
	for _, domain := range domains {
		pending[domain] = true
		nextRetry[domain] = time.Now().Add(certRetryBaseInterval)
	}

	ticker := time.NewTicker(certRetryCheckInterval)
	defer ticker.Stop()

	for range ticker.C {
		now := time.Now()

		for domain := range pending {
			if now.Before(nextRetry[domain]) {
				continue
			}

			err := manageSync(context.Background(), certConfig, domain)
			if err == nil {
				log.Printf("CertMagic: successfully obtained certificate for fixed domain %s after retrying\n", domain)
				delete(pending, domain)
				continue
			}

			next := backoff[domain] * 2
			if next == 0 {
				next = certRetryBaseInterval
			}
			if next > certRetryMaxInterval {
				next = certRetryMaxInterval
			}
			backoff[domain] = next
			nextRetry[domain] = now.Add(next)
			log.Printf("CertMagic: retry failed for fixed domain %s, next attempt in %s\n", domain, next)
		}

		if len(pending) == 0 {
			return
		}
	}
}

func (m *TunnelManager) GetTunnels() map[string]Tunnel {
	return m.db.GetTunnels()
}

// RequestCreateTunnel waits for the tunnel's certificate unless certInBackground is set: then the
// tunnel is created at once as CertPending (self-signed fallback meanwhile) and the certificate
// is obtained in a goroutine -- used by a configuration restore, which creates many tunnels.
func (m *TunnelManager) RequestCreateTunnel(tunReq Tunnel, certInBackground bool) (Tunnel, error) {

	if tunReq.Domain == "" {
		return Tunnel{}, errors.New("Domain required")
	}

	if tunReq.Owner == "" {
		return Tunnel{}, errors.New("Owner required")
	}

	backgroundCert := false
	if isManagedTlsTermination(tunReq.TlsTermination) {
		if m.config.autoCerts && certInBackground {
			tunReq.CertPending = true
			backgroundCert = true
		} else if m.config.autoCerts {
			err := manageSync(context.Background(), m.certConfig, tunReq.Domain)
			tunReq.CertPending = err != nil
			if err != nil {
				log.Printf("CertMagic error creating tunnel for %s, will keep retrying in the background\n", tunReq.Domain)
				log.Println(err)
			}
		}
	}

	m.mutex.Lock()
	defer m.mutex.Unlock()

	if tunReq.TunnelPort == 0 {
		var err error
		tunReq.TunnelPort, err = randomOpenPort()
		if err != nil {
			return Tunnel{}, err
		}
	}

	for _, tun := range m.db.GetTunnels() {
		if tunReq.Domain == tun.Domain {
			return Tunnel{}, errors.New("Tunnel domain already in use")
		}

		if tunReq.TunnelPort == tun.TunnelPort {
			return Tunnel{}, errors.New("Tunnel port already in use")
		}
	}

	privKey, err := m.addToAuthorizedKeys(tunReq.Domain, tunReq.TunnelPort, tunReq.AllowExternalTcp)
	if err != nil {
		return Tunnel{}, err
	}

	tunReq.ServerPublicKey = ""
	tunReq.Username = m.user.Username
	tunReq.TunnelPrivateKey = privKey

	m.db.SetTunnel(tunReq.Domain, tunReq)

	if backgroundCert {
		go m.obtainCertInBackground(tunReq.Domain)
	}

	return tunReq, nil
}

// backgroundCertSlots caps how many background certificate requests run at once, so a restore
// of many tunnels doesn't send them all to the CA in the same second.
var backgroundCertSlots = make(chan struct{}, 4)

// obtainCertInBackground loads the certificate from storage (eg. restored from a configuration
// copy) or obtains it from the CA, then clears CertPending. On failure the tunnel stays
// CertPending and startCertRetryLoop keeps retrying.
func (m *TunnelManager) obtainCertInBackground(domain string) {
	backgroundCertSlots <- struct{}{}
	defer func() { <-backgroundCertSlots }()

	if _, exists := m.db.GetTunnel(domain); !exists {
		return
	}

	err := manageSync(context.Background(), m.certConfig, domain)
	if err != nil {
		log.Printf("CertMagic error obtaining certificate for %s in the background, will keep retrying\n", domain)
		log.Println(err)
		return
	}

	m.mutex.Lock()
	tun, exists := m.db.GetTunnel(domain)
	if exists && tun.CertPending {
		tun.CertPending = false
		m.db.SetTunnel(domain, tun)
	}
	m.mutex.Unlock()

	if m.selfSignedCerts != nil {
		m.selfSignedCerts.Forget(domain)
	}
}

func (m *TunnelManager) DeleteTunnel(domain string) error {
	m.mutex.Lock()
	defer m.mutex.Unlock()

	tunnel, exists := m.db.GetTunnel(domain)
	if !exists {
		return errors.New("Tunnel doesn't exist")
	}

	m.db.DeleteTunnel(domain)

	authKeysPath := fmt.Sprintf("%s/.ssh/authorized_keys", m.user.HomeDir)

	akBytes, err := ioutil.ReadFile(authKeysPath)
	if err != nil {
		return err
	}

	akStr := string(akBytes)

	lines := strings.Split(akStr, "\n")

	tunnelId := fmt.Sprintf("boringproxy-%s-%d", domain, tunnel.TunnelPort)

	outLines := []string{}

	for _, line := range lines {
		if strings.Contains(line, tunnelId) {
			continue
		}

		outLines = append(outLines, line)
	}

	outStr := strings.Join(outLines, "\n")

	err = ioutil.WriteFile(authKeysPath, []byte(outStr), 0600)
	if err != nil {
		return err
	}

	return nil
}

func (m *TunnelManager) GetPort(domain string) (int, error) {
	tunnel, exists := m.db.GetTunnel(domain)

	if !exists {
		return 0, errors.New("Doesn't exist")
	}

	return tunnel.TunnelPort, nil
}

func (m *TunnelManager) addToAuthorizedKeys(domain string, port int, allowExternalTcp bool) (string, error) {

	authKeysPath := fmt.Sprintf("%s/.ssh/authorized_keys", m.user.HomeDir)

	akFile, err := os.OpenFile(authKeysPath, os.O_RDWR|os.O_CREATE, 0600)
	if err != nil {
		return "", err
	}
	defer akFile.Close()

	akBytes, err := ioutil.ReadAll(akFile)
	if err != nil {
		return "", err
	}

	akStr := string(akBytes)

	var privKey string
	var pubKey string

	pubKey, privKey, err = MakeSSHKeyPair()
	if err != nil {
		return "", err
	}

	pubKey = strings.TrimSpace(pubKey)

	bindAddr := "127.0.0.1"
	if allowExternalTcp {
		bindAddr = "0.0.0.0"
	}

	options := fmt.Sprintf(`command="echo This key permits tunnels only",permitopen="fakehost:1",permitlisten="%s:%d"`, bindAddr, port)

	tunnelId := fmt.Sprintf("boringproxy-%s-%d", domain, port)

	newAk := fmt.Sprintf("%s%s %s %s\n", akStr, options, pubKey, tunnelId)

	// Clear the file
	err = akFile.Truncate(0)
	if err != nil {
		return "", err
	}
	_, err = akFile.Seek(0, 0)
	if err != nil {
		return "", err
	}

	_, err = akFile.Write([]byte(newAk))
	if err != nil {
		return "", err
	}

	return privKey, nil
}

// MakeSSHKeyPair make a pair of public and private keys for SSH access.
// Public key is encoded in the format for inclusion in an OpenSSH authorized_keys file.
// Private Key generated is PEM encoded
func MakeSSHKeyPair() (string, string, error) {
	pubKey, privKey, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return "", "", err
	}

	// generate and write public key
	pub, err := ssh.NewPublicKey(pubKey)
	if err != nil {
		return "", "", err
	}

	pubKeyStr := strings.TrimSuffix(string(ssh.MarshalAuthorizedKey(pub)), "\n")

	// generate and write private key as PEM
	privKeyPEM, err := ssh.MarshalPrivateKey(privKey, "")
	if err != nil {
		return "", "", err
	}

	return pubKeyStr, string(pem.EncodeToMemory(privKeyPEM)), nil
}
