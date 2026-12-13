package main

import (
	"context"
	"crypto/tls"
	"flag"
	"fmt"
	"io"
	"net"
	"os"
	"sync"

	"github.com/boringproxy/boringproxy"
)

const usage = `Usage: %s [command] [flags]

Commands:
    version      Prints version information.
    server       Start a new server.
    agent        Connect to a server.
    tuntls       Tunnel a raw TLS connection.

Use "%[1]s command -h" for a list of flags for the command.
`

var Version string

// agentCertDir is the fixed path the agent role stores its own certmagic state under -- not
// configurable via flag, since every deployment (the colocated selfieproxy-localsites-agent and
// every external homelab agent, see root/portal CLAUDE.md) just needs a volume mounted here, not
// a choice of path.
const agentCertDir = "/certs"

// agentBackupDir is where the agent keeps its configuration copies and its agent key --
// fixed for the same reason as agentCertDir: the connect snippet mounts ./selfieproxy-backups here.
const agentBackupDir = "/backups"

func fail(msg string) {
	fmt.Fprintln(os.Stderr, msg)
	os.Exit(1)
}
func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, os.Args[0]+": Need a command")
		fmt.Printf(usage, os.Args[0])
		os.Exit(1)
	}

	command := os.Args[1]

	switch command {
	case "version":
		fmt.Println(Version)
	case "help", "-h", "--help", "-help":
		fmt.Printf(usage, os.Args[0])
	case "tuntls":
		// This command is a direct port of https://github.com/anderspitman/tuntls
		flagSet := flag.NewFlagSet(os.Args[0], flag.ExitOnError)
		server := flagSet.String("server", "", "boringproxy server")
		port := flagSet.Int("port", 0, "Local port to bind to")
		err := flagSet.Parse(os.Args[2:])
		if err != nil {
			fmt.Fprintf(os.Stderr, "%s: parsing flags: %s\n", os.Args[0], err)
			os.Exit(1)
		}

		if *server == "" {
			fmt.Fprintf(os.Stderr, "server argument is required\n")
			os.Exit(1)
		}

		if *port == 0 {
			// one-time tunnel over stdin/stdout
			doTlsTunnel(*server, os.Stdin, os.Stdout)
		} else {
			// listen on a port and create tunnels for each connection
			fmt.Fprintf(os.Stderr, "Listening on port %d\n", *port)
			listener, err := net.Listen("tcp", fmt.Sprintf(":%d", *port))
			if err != nil {
				fmt.Fprintf(os.Stderr, err.Error())
				os.Exit(1)
			}

			for {
				conn, err := listener.Accept()
				if err != nil {
					fmt.Fprintf(os.Stderr, err.Error())
					os.Exit(1)
				}

				go doTlsTunnel(*server, conn, conn)
			}
		}
	case "server":
		boringproxy.Listen()
	case "agent":
		flagSet := flag.NewFlagSet(os.Args[0], flag.ExitOnError)
		server := flagSet.String("server", "", "boringproxy server")
		secret := flagSet.String("secret", "", "Agent secret")
		name := flagSet.String("agent-name", "", "Agent name")
		user := flagSet.String("user", "", "user")
		flagSet.String("acme-email", "", "Ignored, kept so existing command lines still parse")
		acmeUseStaging := flagSet.Bool("acme-use-staging", false, "Use ACME (ie Let's Encrypt) staging servers")
		acmeCa := flagSet.String("acme-certificate-authority", "", "URI for ACME Certificate Authority")
		dnsServer := flagSet.String("dns-server", "", "Custom DNS server")
		pollInterval := flagSet.Int("poll-interval-ms", 2000, "Interval in milliseconds to poll for tunnel changes")
		dailyBackupTime := flagSet.String("daily-backup-time", "", "Save a copy of the server's configuration in "+agentBackupDir+" every day at this time (24-hour HH:MM, UTC); off when not set")
		flagSet.Bool("no-config-copies", false, "Ignored: configuration copies are off unless -daily-backup-time is set")
		keepDaily := flagSet.Int("backup-keep-daily", 7, "Days to keep the newest configuration copy of each day")
		keepWeekly := flagSet.Int("backup-keep-weekly", 26, "Weeks after that to keep the newest copy of each week")
		keepMonthly := flagSet.Int("backup-keep-monthly", 6, "Months after that to keep the newest copy of each month")
		backupLocalWebsites := flagSet.Bool("backup-local-websites", false, "Include the files of local websites in configuration copies")

		err := flagSet.Parse(os.Args[2:])
		if err != nil {
			fmt.Fprintf(os.Stderr, "%s: parsing flags: %s\n", os.Args[0], err)
		}

		if *server == "" {
			fail("-server is required")
		}

		if *secret == "" {
			fail("-secret is required")
		}

		minPollInterval := 100
		if *pollInterval != 0 && *pollInterval < minPollInterval {
			fail(fmt.Sprintf("-poll-interval-ms must be at least %d, or 0 to disable polling", minPollInterval))
		}

		if *keepDaily < 1 || *keepWeekly < 0 || *keepMonthly < 0 {
			fail("-backup-keep-daily must be at least 1, -backup-keep-weekly and -backup-keep-monthly at least 0")
		}
		var backup *boringproxy.BackupConfig
		if *dailyBackupTime != "" {
			at, err := boringproxy.ParseBackupTime(*dailyBackupTime)
			if err != nil {
				fail("-daily-backup-time: " + err.Error())
			}
			backup = &boringproxy.BackupConfig{Dir: agentBackupDir, At: at, KeepDaily: *keepDaily, KeepWeekly: *keepWeekly, KeepMonthly: *keepMonthly, LocalWebsites: *backupLocalWebsites}
		}

		config := &boringproxy.AgentConfig{
			ServerAddr:     *server,
			Secret:         *secret,
			AgentName:      *name,
			User:           *user,
			CertDir:        agentCertDir,
			AcmeUseStaging: *acmeUseStaging,
			AcmeCa:         *acmeCa,
			DnsServer:      *dnsServer,
			PollInterval:   *pollInterval,
			Backup:         backup,
		}

		ctx := context.Background()

		agent, err := boringproxy.NewAgent(config)
		if err != nil {
			fmt.Fprintf(os.Stderr, err.Error())
			os.Exit(1)
		}

		err = agent.Run(ctx)
		if err != nil {
			fmt.Fprintf(os.Stderr, err.Error())
			os.Exit(1)
		}

	default:
		fail(os.Args[0] + ": Invalid command " + command)
	}
}

func doTlsTunnel(server string, in io.Reader, out io.Writer) {
	fmt.Fprintf(os.Stderr, "tuntls connecting to server: %s\n", server)

	conn, err := tls.Dial("tcp", fmt.Sprintf("%s:443", server), &tls.Config{
		//RootCAs: roots,
	})
	if err != nil {
		fmt.Fprintf(os.Stderr, "Failed to connect: "+err.Error())
		os.Exit(1)
	}

	var wg sync.WaitGroup
	wg.Add(2)

	go func() {
		io.Copy(conn, in)
		wg.Done()
	}()

	go func() {
		io.Copy(out, conn)
		wg.Done()
	}()

	wg.Wait()

	conn.Close()
}
