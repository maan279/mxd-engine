package main

import (
	"encoding/binary"
	"log"
	"math/rand/v2"
	"net"
	"os"
	"regexp"
	"slices"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// The engine follows the phone's network by itself. The app can't be relied on for this: some
// phones freeze it in the background, and then the engine would keep asking a name server that
// belongs to a Wi-Fi the phone has left.

const lastResort = "1.1.1.1"

type dnsFollower struct {
	state      func() string   // changes when the phone's network does
	candidates func() []string // best first
	answers    func(server string) bool
	use        func(server string)

	current, seen string
	next          time.Time
}

// step looks once. It is called every second or two, and mostly does nothing.
func (f *dnsFollower) step(now time.Time) {
	state := f.state()
	changed := state != f.seen
	if !changed && now.Before(f.next) {
		return
	}
	f.seen = state
	if !changed && f.current != "" && f.answers(f.current) {
		f.next = now.Add(30 * time.Second)
		return
	}
	// Android settles a new network in several steps, so look again soon.
	f.next = now.Add(4 * time.Second)
	if s := firstAnswering(f.candidates(), f.answers); s != "" && s != f.current {
		f.current = s
		f.use(s)
	}
}

// firstAnswering asks all servers at once and returns the best one that answered.
func firstAnswering(servers []string, answers func(string) bool) string {
	ok := make([]chan bool, len(servers))
	for i, s := range servers {
		ok[i] = make(chan bool, 1)
		go func() { ok[i] <- answers(s) }()
	}
	for i, s := range servers {
		if <-ok[i] {
			return s
		}
	}
	return ""
}

func followDNS(configFile, dnsFile string) {
	f := &dnsFollower{
		state: func() string {
			c, _ := loadConfig(configFile)
			return routingRules() + strings.Join(c.DNS, " ")
		},
		candidates: func() []string {
			c, _ := loadConfig(configFile)
			return dnsCandidates(androidDNS(), c.DNS)
		},
		answers: dnsAnswers,
		use: func(s string) {
			// In place: the file is mounted over the network helper's own. The address stays out of the log.
			if err := os.WriteFile(dnsFile, []byte(resolvConf([]string{s})), 0o644); err != nil {
				log.Printf("cannot pass on the phone's name server: %v", err)
				return
			}
			log.Print("using the name server of the phone's current network")
		},
	}
	for ; ; time.Sleep(2 * time.Second) {
		f.step(time.Now())
	}
}

func dnsCandidates(android, app []string) []string {
	var out []string
	for _, s := range slices.Concat(android, app, []string{lastResort}) {
		if ip := net.ParseIP(s); ip != nil && ip.To4() != nil && !slices.Contains(out, s) {
			out = append(out, s)
		}
	}
	return out
}

// routingRules is what Android rewrites on every change of network. Reading it costs one system call.
func routingRules() string {
	b, _ := syscall.NetlinkRIB(unix.RTM_GETRULE, unix.AF_INET)
	msgs, _ := syscall.ParseNetlinkMessage(b)
	var out strings.Builder
	for _, m := range msgs {
		out.Write(m.Data) // without the headers, which hold a new number each time
	}
	return out.String()
}

func androidDNS() []string {
	if _, err := os.Stat("/system/bin/dumpsys"); err != nil {
		return nil
	}
	out, err := android("dumpsys", "connectivity")
	if err != nil {
		return nil
	}
	return parseConnectivity(out)
}

var (
	activeNetwork = regexp.MustCompile(`(?m)^\s*Active default network: (\d+)`)
	agentNetwork  = regexp.MustCompile(`NetworkAgentInfo ?\{ ?network\{(\d+)\}`)
	agentDNS      = regexp.MustCompile(`DnsAddresses: \[([^\]]*)\]`)
	agentVPN      = regexp.MustCompile(`Transports: [A-Z|&_]*\bVPN\b`)
)

// parseConnectivity lists the name servers of a connected VPN first, then those of the default network.
func parseConnectivity(s string) []string {
	active := activeNetwork.FindStringSubmatch(s)
	var vpn, main []string
	for _, l := range strings.Split(s, "\n") {
		id, dns := agentNetwork.FindStringSubmatch(l), agentDNS.FindStringSubmatch(l)
		if id == nil || dns == nil || !strings.Contains(l, " CONNECTED ") {
			continue
		}
		var servers []string
		for _, a := range strings.FieldsFunc(dns[1], func(r rune) bool { return r == ',' || r == ' ' }) {
			if i := strings.LastIndexByte(a, '/'); i >= 0 {
				a = a[i+1:]
			}
			servers = append(servers, a)
		}
		if agentVPN.MatchString(l) {
			vpn = append(vpn, servers...)
		} else if active != nil && id[1] == active[1] {
			main = append(main, servers...)
		}
	}
	return append(vpn, main...)
}

// dnsAnswers sends one question the way the network helper will, from the phone's own network.
func dnsAnswers(server string) bool {
	c, err := net.DialTimeout("udp4", net.JoinHostPort(server, "53"), 2*time.Second)
	if err != nil {
		return false
	}
	defer c.Close()
	id := uint16(rand.Uint32())
	q := binary.BigEndian.AppendUint16(nil, id)
	q = append(q, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0) // one question, please look it up
	q = append(q, "\x07example\x03com\x00\x00\x01\x00\x01"...)
	b := make([]byte, 1500)
	for range 2 {
		if _, err := c.Write(q); err != nil {
			return false
		}
		c.SetReadDeadline(time.Now().Add(1200 * time.Millisecond))
		n, err := c.Read(b)
		if err == nil && n >= 12 && binary.BigEndian.Uint16(b) == id && b[2]&0x80 != 0 && b[3]&0x0f == 0 {
			return true
		}
	}
	return false
}
