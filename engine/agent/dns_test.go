package main

import (
	"slices"
	"testing"
	"time"
)

const connectivity = `Active default network: 115
  NetworkAgentInfo{network{112}  handle{1}  ni{MOBILE[LTE] CONNECTED extra: ims} lp{{InterfaceName: ccmni0 DnsAddresses: [ /10.0.0.9 ] }}  nc{[ Transports: CELLULAR Capabilities: IMS&NOT_VPN]}
  NetworkAgentInfo{network{115}  handle{2}  ni{MOBILE[LTE] CONNECTED extra: x} lp{{InterfaceName: ccmni3 DnsAddresses: [ /2001:db8::1,/192.0.2.48,/192.0.2.146 ] }}  nc{[ Transports: CELLULAR Capabilities: INTERNET&NOT_VPN]}
  NetworkAgentInfo{network{125}  handle{3}  ni{WIFI CONNECTED extra: } lp{{InterfaceName: wlan0 DnsAddresses: [ /192.168.1.1 ] }}  nc{[ Transports: WIFI Capabilities: INTERNET&NOT_VPN]}
`

func TestParseConnectivity(t *testing.T) {
	if got := parseConnectivity(connectivity); !slices.Equal(got, []string{"2001:db8::1", "192.0.2.48", "192.0.2.146"}) {
		t.Error(got)
	}
	vpn := connectivity + "  NetworkAgentInfo{network{130}  handle{4}  ni{VPN CONNECTED extra: } lp{{InterfaceName: tun0 DnsAddresses: [ /10.8.0.1 ] }}  nc{[ Transports: CELLULAR|VPN Capabilities: INTERNET]}\n"
	if got := parseConnectivity(vpn); got[0] != "10.8.0.1" || len(got) != 4 {
		t.Error(got)
	}
	if got := parseConnectivity("nothing useful"); len(got) != 0 {
		t.Error(got)
	}
}

func TestDNSCandidates(t *testing.T) {
	got := dnsCandidates([]string{"2001:db8::1", "192.0.2.48"}, []string{"192.168.0.1", "192.0.2.48", "junk"})
	if !slices.Equal(got, []string{"192.0.2.48", "192.168.0.1", lastResort}) {
		t.Error(got)
	}
}

func TestFollowsTheNetwork(t *testing.T) {
	state, servers, up := "wifi", []string{"old"}, map[string]bool{"old": true}
	used, asked := []string{}, 0
	f := &dnsFollower{
		state:      func() string { return state },
		candidates: func() []string { return servers },
		answers:    func(s string) bool { asked++; return up[s] },
		use:        func(s string) { used = append(used, s) },
	}
	now := time.Unix(1000, 0)
	tick := func(d time.Duration) { now = now.Add(d); f.step(now) }
	tick(0)
	tick(5 * time.Second)
	before := asked
	for range 10 {
		tick(2 * time.Second)
	}
	if asked != before {
		t.Error("asks all the time")
	}
	// Mobile data: the new servers only start answering a little later.
	state, servers, up = "mobile", []string{"new1", "new2"}, map[string]bool{}
	tick(2 * time.Second)
	up["new2"] = true
	tick(5 * time.Second)
	if !slices.Equal(used, []string{"old", "new2"}) {
		t.Fatal(used)
	}
	// A server that dies without a change of network is replaced too.
	up = map[string]bool{"new1": true}
	tick(31 * time.Second)
	if !slices.Equal(used, []string{"old", "new2", "new1"}) {
		t.Fatal(used)
	}
}
