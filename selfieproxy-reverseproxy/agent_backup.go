package boringproxy

import (
	"archive/zip"
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"filippo.io/age"
)

// Automatic configuration copies, agent side: once a day, at a set time (UTC), the agent downloads a full
// configuration export of the server into its /backups folder (a bind mount next to the
// homelab's docker-compose.yaml), so the configuration survives the server becoming
// unreachable. Every stored password and token in the export is encrypted to this agent's own
// age key, kept in the same folder -- see config_copies.go for the server side and RESTORE.md
// for how a copy is used.

const (
	backupKeyFileName  = "selfieproxy-agent.key"
	backupTmpFileName  = ".backup-configuration.tmp"
	backupCheckEvery   = time.Hour
	backupDownloadTime = 30 * time.Minute
	backupTimeLayout   = "2006-01-02-150405"
	// Older copy names, still read, never written.
	backupOldTimeLayout       = "2006-01-02_150405"
	backupOldMinuteTimeLayout = "2006-01-02_1504"
	// How long the status stays key-replaced after a new key was made while copies made with
	// an older key were still in the folder -- long enough to be noticed, short enough not to
	// leave a permanent warning on the portal.
	backupKeyReplacedWarning = 7 * 24 * time.Hour
)

var backupFilePattern = regexp.MustCompile(`^backup-configuration-(.+)-(\d{4}-\d{2}-\d{2}-\d{6})\.zip$`)
var backupOldFilePattern = regexp.MustCompile(`^selfieproxy-config-export-(.+)-(\d{4}-\d{2}-\d{2}_\d{4}(?:\d{2})?)-(k[0-9a-f]{6})\.zip$`)

type BackupConfig struct {
	Dir string
	// At is the time of day the copy is made, as an offset from midnight UTC.
	At          time.Duration
	KeepDaily   int
	KeepWeekly  int
	KeepMonthly int
}

type backupFile struct {
	name  string
	time  time.Time
	keyId string
	size  int64
}

type backupStatus struct {
	status string
	detail string
	newest *backupFile
	keyId  string
}

type configBackup struct {
	config BackupConfig
	agent  *Agent
	// lastCopyError is why the last copy attempt failed, reported until the next attempt.
	lastCopyError string
}

// backupHttpClient verifies the server's certificate, unlike the agent's own httpClient: a copy
// carries the users' password hashes and the whole configuration, so it must only ever come
// from the real server.
var backupHttpClient = &http.Client{
	CheckRedirect: func(req *http.Request, via []*http.Request) error {
		return http.ErrUseLastResponse
	},
}

func (b *configBackup) run(ctx context.Context) {
	log.Printf("Configuration copies: saving a copy in %s every day at %s UTC", b.config.Dir, formatBackupTime(b.config.At))
	next := nextBackupTime(time.Now().UTC(), b.config.At)
	for {
		// Only at the copy time itself: a copy time missed while the agent was down is skipped.
		copyNow := !time.Now().UTC().Before(next)
		if copyNow {
			next = nextBackupTime(time.Now().UTC(), b.config.At)
		}
		status := b.runOnce(ctx, copyNow)
		if ctx.Err() != nil {
			return
		}
		b.report(ctx, status)

		// Wake hourly to report status, and exactly at the copy time.
		wait := backupCheckEvery
		if untilNext := next.Sub(time.Now().UTC()); untilNext < wait {
			wait = untilNext
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(wait):
		}
	}
}

// nextBackupTime is the first copy time strictly after now.
func nextBackupTime(now time.Time, at time.Duration) time.Time {
	now = now.UTC()
	next := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, time.UTC).Add(at)
	if !next.After(now) {
		next = next.AddDate(0, 0, 1)
	}
	return next
}

// ParseBackupTime reads a 24-hour HH:MM time of day (UTC), eg. 03:00 or 23:30.
func ParseBackupTime(value string) (time.Duration, error) {
	t, err := time.Parse("15:04", strings.TrimSpace(value))
	if err != nil {
		return 0, fmt.Errorf("%q is not a 24-hour time like 03:00", value)
	}
	return time.Duration(t.Hour())*time.Hour + time.Duration(t.Minute())*time.Minute, nil
}

func formatBackupTime(at time.Duration) string {
	return fmt.Sprintf("%02d:%02d", int(at.Hours()), int(at.Minutes())%60)
}

func (b *configBackup) runOnce(ctx context.Context, copyNow bool) backupStatus {
	dir := b.config.Dir
	info, err := os.Stat(dir)
	if err != nil || !info.IsDir() {
		log.Printf("WARNING: Configuration copies are off: no %s folder. Add the selfieproxy-backups volume to this agent (see How to connect on the homelab's page in Selfie Proxy)", dir)
		return backupStatus{status: "no-volume"}
	}
	if err := checkWritable(dir); err != nil {
		hint := fmt.Sprintf("Run: sudo chown %d:%d selfieproxy-backups", os.Getuid(), os.Getgid())
		log.Printf("WARNING: Configuration copies are off: %s is not writable (%v). %s", dir, err, hint)
		return backupStatus{status: "not-writable", detail: hint}
	}
	os.Remove(filepath.Join(dir, backupTmpFileName))

	files, err := listBackupFiles(dir)
	if err != nil {
		return backupStatus{status: "error", detail: err.Error()}
	}

	identity, created, err := loadOrCreateBackupKey(dir, len(files) > 0)
	if err != nil {
		log.Printf("Configuration copies: %v", err)
		return backupStatus{status: "error", detail: err.Error(), newest: newestBackup(files)}
	}
	recipient := identity.Recipient().String()
	keyId := backupKeyId(recipient)

	if newest := newestBackup(files); copyNow {
		saved, err := b.download(ctx, dir, recipient, keyId)
		if err != nil {
			if ctx.Err() != nil {
				return backupStatus{}
			}
			b.lastCopyError = err.Error()
			log.Printf("Configuration copies: could not save a copy, next try at %s UTC tomorrow: %v", formatBackupTime(b.config.At), err)
			return backupStatus{status: "error", detail: err.Error(), newest: newest, keyId: keyId}
		}
		b.lastCopyError = ""
		log.Printf("Configuration copies: saved %s (%d bytes)", saved.name, saved.size)
		files = append(files, *saved)
	}

	files = applyBackupRetention(dir, files, time.Now().UTC(), b.config)

	status := backupStatus{status: "ok", newest: newestBackup(files), keyId: keyId}
	if b.lastCopyError != "" {
		status.status = "error"
		status.detail = b.lastCopyError
		return status
	}
	if time.Since(created) < backupKeyReplacedWarning {
		for _, f := range files {
			if f.keyId == "" {
				f.keyId = copyKeyId(filepath.Join(dir, f.name))
			}
			if f.keyId != "" && f.keyId != keyId {
				status.status = "key-replaced"
				status.detail = fmt.Sprintf("A new agent key was made on %s, because %s was missing.",
					created.Format("2006-01-02"), backupKeyFileName)
				break
			}
		}
	}
	return status
}

func checkWritable(dir string) error {
	f, err := os.CreateTemp(dir, ".write-test-*")
	if err != nil {
		return err
	}
	name := f.Name()
	f.Close()
	return os.Remove(name)
}

func listBackupFiles(dir string) ([]backupFile, error) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	var files []backupFile
	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		layout := backupTimeLayout
		fileKeyId := ""
		match := backupFilePattern.FindStringSubmatch(entry.Name())
		if match == nil {
			match = backupOldFilePattern.FindStringSubmatch(entry.Name())
			if match == nil {
				continue
			}
			layout = backupOldTimeLayout
			if len(match[2]) == len(backupOldMinuteTimeLayout) {
				layout = backupOldMinuteTimeLayout
			}
			fileKeyId = match[3]
		}
		t, err := time.ParseInLocation(layout, match[2], time.UTC)
		if err != nil {
			continue
		}
		var size int64
		if info, err := entry.Info(); err == nil {
			size = info.Size()
		}
		files = append(files, backupFile{name: entry.Name(), time: t, keyId: fileKeyId, size: size})
	}
	return files, nil
}

func newestBackup(files []backupFile) *backupFile {
	var newest *backupFile
	for i := range files {
		if newest == nil || files[i].time.After(newest.time) {
			newest = &files[i]
		}
	}
	return newest
}

// backupKeyId must match selfieproxy-portal's AgentKeyCrypto.keyId: "k" plus the first 6 hex
// digits of the sha256 of the age1... public key.
func backupKeyId(recipient string) string {
	sum := sha256.Sum256([]byte(recipient))
	return "k" + hex.EncodeToString(sum[:])[:6]
}

// loadOrCreateBackupKey reads the agent's key, or makes one if there is none. An existing key
// file is never overwritten: O_EXCL makes creation fail rather than replace one that appeared
// in the meantime.
func loadOrCreateBackupKey(dir string, copiesExist bool) (*age.X25519Identity, time.Time, error) {
	path := filepath.Join(dir, backupKeyFileName)
	data, err := os.ReadFile(path)
	if err == nil {
		identity, err := parseBackupKey(string(data))
		if err != nil {
			return nil, time.Time{}, fmt.Errorf("%s is not a valid agent key (%v). Move it away to make a new one", path, err)
		}
		return identity, backupKeyCreated(string(data), path), nil
	}
	if !errors.Is(err, os.ErrNotExist) {
		return nil, time.Time{}, fmt.Errorf("could not read %s: %v", path, err)
	}

	identity, err := age.GenerateX25519Identity()
	if err != nil {
		return nil, time.Time{}, err
	}
	created := time.Now().UTC()
	content := fmt.Sprintf("# Selfie Proxy agent key. Unlocks the passwords and tokens in the configuration copies in this folder.\n"+
		"# created: %s\n# public key: %s\n%s\n", created.Format(time.RFC3339), identity.Recipient().String(), identity.String())

	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return nil, time.Time{}, fmt.Errorf("could not create %s: %v", path, err)
	}
	if _, err := f.WriteString(content); err != nil {
		f.Close()
		os.Remove(path)
		return nil, time.Time{}, fmt.Errorf("could not write %s: %v", path, err)
	}
	if err := f.Close(); err != nil {
		os.Remove(path)
		return nil, time.Time{}, fmt.Errorf("could not write %s: %v", path, err)
	}

	if copiesExist {
		log.Printf("WARNING: ****************************************************************")
		log.Printf("WARNING: %s was missing, so a NEW agent key was made.", path)
		log.Printf("WARNING: Configuration copies made before now can only restore passwords and tokens with the OLD key.")
		log.Printf("WARNING: ****************************************************************")
	} else {
		log.Printf("Configuration copies: made a new agent key in %s", path)
	}
	return identity, created, nil
}

func parseBackupKey(text string) (*age.X25519Identity, error) {
	identities, err := age.ParseIdentities(strings.NewReader(text))
	if err != nil {
		return nil, err
	}
	for _, identity := range identities {
		if x, ok := identity.(*age.X25519Identity); ok {
			return x, nil
		}
	}
	return nil, errors.New("no AGE-SECRET-KEY-1 line")
}

func backupKeyCreated(text, path string) time.Time {
	scanner := bufio.NewScanner(strings.NewReader(text))
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		if value, ok := strings.CutPrefix(line, "# created:"); ok {
			if t, err := time.Parse(time.RFC3339, strings.TrimSpace(value)); err == nil {
				return t
			}
		}
	}
	if info, err := os.Stat(path); err == nil {
		return info.ModTime()
	}
	return time.Time{}
}

var unsafeFileNameChars = regexp.MustCompile(`[^a-z0-9.-]`)

func (b *configBackup) download(ctx context.Context, dir, recipient, keyId string) (*backupFile, error) {
	ctx, cancel := context.WithTimeout(ctx, backupDownloadTime)
	defer cancel()

	query := url.Values{}
	query.Set("recipient", recipient)
	reqUrl := fmt.Sprintf("https://%s/api/configuration-export?%s", b.agent.server, query.Encode())
	req, err := http.NewRequestWithContext(ctx, "GET", reqUrl, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Add("Authorization", "bearer "+b.agent.secret)

	resp, err := backupHttpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode == 404 {
		return nil, errors.New("the server does not offer configuration copies (update Selfie Proxy on the server)")
	}
	if resp.StatusCode != 200 {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 300))
		return nil, fmt.Errorf("server answered %d: %s", resp.StatusCode, strings.TrimSpace(string(body)))
	}
	if serverKeyId := resp.Header.Get("X-Selfieproxy-Key-Id"); serverKeyId != "" && serverKeyId != keyId {
		return nil, fmt.Errorf("server encrypted the copy for key %s, expected %s", serverKeyId, keyId)
	}

	domain := unsafeFileNameChars.ReplaceAllString(strings.ToLower(resp.Header.Get("X-Selfieproxy-Primary-Domain")), "")
	if domain == "" {
		domain = unsafeFileNameChars.ReplaceAllString(strings.ToLower(b.agent.server), "")
	}

	tmpPath := filepath.Join(dir, backupTmpFileName)
	tmp, err := os.OpenFile(tmpPath, os.O_WRONLY|os.O_CREATE|os.O_TRUNC, 0644)
	if err != nil {
		return nil, err
	}
	size, copyErr := io.Copy(tmp, resp.Body)
	closeErr := tmp.Close()
	if copyErr != nil || closeErr != nil {
		os.Remove(tmpPath)
		return nil, fmt.Errorf("download interrupted: %v", errors.Join(copyErr, closeErr))
	}
	if err := checkBackupZip(tmpPath); err != nil {
		os.Remove(tmpPath)
		return nil, err
	}

	now := time.Now().UTC()
	name := fmt.Sprintf("backup-configuration-%s-%s.zip", domain, now.Format(backupTimeLayout))
	finalPath := filepath.Join(dir, name)
	if _, err := os.Stat(finalPath); err == nil {
		os.Remove(tmpPath)
		return nil, fmt.Errorf("%s already exists", name)
	}
	if err := os.Rename(tmpPath, finalPath); err != nil {
		os.Remove(tmpPath)
		return nil, err
	}
	os.Chmod(finalPath, 0644)
	savedAt, _ := time.ParseInLocation(backupTimeLayout, now.Format(backupTimeLayout), time.UTC)
	return &backupFile{name: name, time: savedAt, keyId: keyId, size: size}, nil
}

func copyKeyId(path string) string {
	r, err := zip.OpenReader(path)
	if err != nil {
		return ""
	}
	defer r.Close()
	for _, f := range r.File {
		if f.Name != "manifest.json" {
			continue
		}
		rc, err := f.Open()
		if err != nil {
			return ""
		}
		defer rc.Close()
		var manifest struct {
			CredentialsKeyId string `json:"credentialsKeyId"`
		}
		if json.NewDecoder(io.LimitReader(rc, 64<<20)).Decode(&manifest) != nil {
			return ""
		}
		return manifest.CredentialsKeyId
	}
	return ""
}

func checkBackupZip(path string) error {
	r, err := zip.OpenReader(path)
	if err != nil {
		return fmt.Errorf("the server sent an invalid ZIP file: %v", err)
	}
	defer r.Close()
	for _, f := range r.File {
		if f.Name == "manifest.json" {
			return nil
		}
	}
	return errors.New("the server sent a ZIP file without manifest.json")
}

// applyBackupRetention keeps the newest copy per day for KeepDaily days, then the newest per ISO
// week for KeepWeekly weeks, then the newest per calendar month for KeepMonthly months after
// that, and deletes the rest. The newest copy is always kept. Only files matching the copy name
// pattern are ever touched. Returns the files kept.
func applyBackupRetention(dir string, files []backupFile, now time.Time, config BackupConfig) []backupFile {
	sorted := append([]backupFile(nil), files...)
	sort.Slice(sorted, func(i, j int) bool { return sorted[i].time.After(sorted[j].time) })

	dailyCutoff := now.AddDate(0, 0, -config.KeepDaily)
	weeklyCutoff := now.AddDate(0, 0, -7*config.KeepWeekly)
	monthlyCutoff := weeklyCutoff.AddDate(0, -config.KeepMonthly, 0)

	seen := map[string]bool{}
	var kept []backupFile
	for i, f := range sorted {
		var bucket string
		switch {
		case !f.time.Before(dailyCutoff):
			bucket = "d" + f.time.Format("2006-01-02")
		case !f.time.Before(weeklyCutoff):
			year, week := f.time.ISOWeek()
			bucket = "w" + strconv.Itoa(year) + "-" + strconv.Itoa(week)
		case !f.time.Before(monthlyCutoff):
			bucket = "m" + f.time.Format("2006-01")
		}
		if i == 0 || (bucket != "" && !seen[bucket]) {
			seen[bucket] = true
			kept = append(kept, f)
			continue
		}
		if err := os.Remove(filepath.Join(dir, f.name)); err != nil && !errors.Is(err, os.ErrNotExist) {
			log.Printf("Configuration copies: could not delete old copy %s: %v", f.name, err)
			kept = append(kept, f)
		}
	}
	return kept
}

func (b *configBackup) report(ctx context.Context, status backupStatus) {
	if status.status == "" {
		return
	}
	form := url.Values{}
	form.Set("status", status.status)
	form.Set("detail", status.detail)
	form.Set("key_id", status.keyId)
	if status.newest != nil {
		form.Set("saved_at", status.newest.time.Format(time.RFC3339))
		form.Set("size_bytes", strconv.FormatInt(status.newest.size, 10))
	}

	ctx, cancel := context.WithTimeout(ctx, controlPlaneRequestTimeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, "POST", fmt.Sprintf("https://%s/api/configuration-export/status", b.agent.server),
		strings.NewReader(form.Encode()))
	if err != nil {
		return
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Add("Authorization", "bearer "+b.agent.secret)
	resp, err := backupHttpClient.Do(req)
	if err != nil {
		return
	}
	resp.Body.Close()
}
