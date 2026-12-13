package boringproxy

import (
	"archive/zip"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"testing"
	"time"
)

func TestBackupKeyIdMatchesPortal(t *testing.T) {
	// Same key pair and id as selfieproxy-portal's BackupServiceTest.
	got := backupKeyId("age1swukkug4jqu4ptclw2a0qh4aw89j7srcqlyfspldf3m3l9tep4xszfsnh6")
	if got != "ka47310" {
		t.Fatalf("key id %s, want ka47310", got)
	}
}

func TestLoadOrCreateBackupKeyNeverOverwrites(t *testing.T) {
	dir := t.TempDir()
	first, _, err := loadOrCreateBackupKey(dir, false)
	if err != nil {
		t.Fatal(err)
	}
	info, _ := os.Stat(filepath.Join(dir, backupKeyFileName))
	if info.Mode().Perm() != 0600 {
		t.Fatalf("key file mode %v, want 0600", info.Mode().Perm())
	}
	second, created, err := loadOrCreateBackupKey(dir, true)
	if err != nil {
		t.Fatal(err)
	}
	if first.String() != second.String() {
		t.Fatal("existing key was replaced")
	}
	if time.Since(created) > time.Minute {
		t.Fatalf("created date not read back: %v", created)
	}

	os.WriteFile(filepath.Join(dir, backupKeyFileName), []byte("garbage"), 0600)
	if _, _, err := loadOrCreateBackupKey(dir, true); err == nil {
		t.Fatal("invalid key file accepted")
	}
	data, _ := os.ReadFile(filepath.Join(dir, backupKeyFileName))
	if string(data) != "garbage" {
		t.Fatal("invalid key file was overwritten")
	}
}

func TestBackupRetention(t *testing.T) {
	dir := t.TempDir()
	now := time.Date(2026, 12, 12, 12, 0, 0, 0, time.UTC)
	var files []backupFile
	// Two copies a day for 400 days, plus one unrelated file.
	for d := 0; d < 400; d++ {
		for _, h := range []int{3, 9} {
			ts := now.AddDate(0, 0, -d).Add(time.Duration(h-12) * time.Hour)
			name := fmt.Sprintf("backup-configuration-example.com-%s.zip", ts.Format(backupTimeLayout))
			if d == 399 {
				name = fmt.Sprintf("selfieproxy-config-export-example.com-%s-kabcdef.zip", ts.Format(backupOldTimeLayout))
			}
			os.WriteFile(filepath.Join(dir, name), nil, 0644)
			files = append(files, backupFile{name: name, time: ts})
		}
	}
	os.WriteFile(filepath.Join(dir, "notes.txt"), nil, 0644)

	listed, _ := listBackupFiles(dir)
	if len(listed) != len(files) {
		t.Fatalf("listed %d copies, want %d", len(listed), len(files))
	}

	kept := applyBackupRetention(dir, listed, now, BackupConfig{KeepDaily: 7, KeepWeekly: 26, KeepMonthly: 6})
	sort.Slice(kept, func(i, j int) bool { return kept[i].time.After(kept[j].time) })

	remaining, _ := listBackupFiles(dir)
	if len(remaining) != len(kept) {
		t.Fatalf("%d files on disk, %d reported kept", len(remaining), len(kept))
	}
	if _, err := os.Stat(filepath.Join(dir, "notes.txt")); err != nil {
		t.Fatal("unrelated file deleted")
	}
	if !kept[0].time.Equal(newestBackup(files).time) {
		t.Fatal("newest copy not kept")
	}
	oldest := kept[len(kept)-1].time
	if now.Sub(oldest) > 366*24*time.Hour {
		t.Fatalf("copy older than a year kept: %v", oldest)
	}
	// ~8 daily + ~26 weekly + ~6 monthly
	if len(kept) < 36 || len(kept) > 44 {
		t.Fatalf("kept %d copies", len(kept))
	}
	for _, f := range kept {
		if !strings.HasSuffix(f.name, ".zip") {
			t.Fatal(f.name)
		}
	}
}

func TestBackupNoVolume(t *testing.T) {
	b := &configBackup{config: BackupConfig{Dir: filepath.Join(t.TempDir(), "missing"), KeepDaily: 7}}
	if s := b.runOnce(t.Context(), true); s.status != "no-volume" {
		t.Fatalf("status %q", s.status)
	}
}

func TestBackupSchedule(t *testing.T) {
	at := 3 * time.Hour
	day := func(h, m int) time.Time { return time.Date(2026, 12, 12, h, m, 0, 0, time.UTC) }
	if got := nextBackupTime(day(2, 0), at); !got.Equal(day(3, 0)) {
		t.Fatalf("next copy %v", got)
	}
	if got := nextBackupTime(day(3, 0), at); !got.Equal(day(3, 0).AddDate(0, 0, 1)) {
		t.Fatalf("next copy %v", got)
	}
	if got := nextBackupTime(day(14, 0), at); !got.Equal(day(3, 0).AddDate(0, 0, 1)) {
		t.Fatalf("a missed copy time is skipped, next copy %v", got)
	}
}

func TestParseBackupTime(t *testing.T) {
	for in, want := range map[string]time.Duration{"03:00": 3 * time.Hour, "23:30": 23*time.Hour + 30*time.Minute, "00:00": 0} {
		got, err := ParseBackupTime(in)
		if err != nil || got != want {
			t.Fatalf("%s: %v %v", in, got, err)
		}
		if formatBackupTime(got) != in {
			t.Fatalf("format %s", formatBackupTime(got))
		}
	}
	for _, in := range []string{"24:00", "3pm", "03:60", ""} {
		if _, err := ParseBackupTime(in); err == nil {
			t.Fatalf("%q accepted", in)
		}
	}
}

func TestBackupFileNamesOldAndNew(t *testing.T) {
	dir := t.TempDir()
	os.WriteFile(filepath.Join(dir, "selfieproxy-config-export-example.com-2026-12-11_0300-kabcdef.zip"), nil, 0644)
	os.WriteFile(filepath.Join(dir, "selfieproxy-config-export-example.com-2026-12-12_030012-kabcdef.zip"), nil, 0644)
	files, _ := listBackupFiles(dir)
	if len(files) != 2 {
		t.Fatalf("listed %d", len(files))
	}
	if want := time.Date(2026, 12, 12, 3, 0, 12, 0, time.UTC); !newestBackup(files).time.Equal(want) {
		t.Fatalf("newest %v", newestBackup(files).time)
	}
}

func TestCopyKeyIdReadsManifest(t *testing.T) {
	path := filepath.Join(t.TempDir(), "backup-configuration-example.com-2026-12-13-161520.zip")
	f, _ := os.Create(path)
	w := zip.NewWriter(f)
	m, _ := w.Create("manifest.json")
	m.Write([]byte(`{"version":5,"credentialsKeyId":"k53abbd"}`))
	w.Close()
	f.Close()
	if got := copyKeyId(path); got != "k53abbd" {
		t.Fatalf("copyKeyId = %q", got)
	}
}
